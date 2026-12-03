package pl.prplus.archive.catalog

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime

internal data class SyncState(
    val namespace: ArchiveNamespace,
    val generation: Long = 0,
    val mode: RefreshMode? = null,
    val revision: String? = null,
    val cursor: String? = null,
    val pages: Long = 0,
    val completeRevision: String? = null,
    val completeAt: Instant? = null,
    val failure: SourceFailure? = null,
    val retryAt: Instant? = null,
    val checkpointScope: String? = null,
    val skippedListings: Long = 0,
    val lastObservedAt: Instant? = null,
) {
    val syncKey: String get() = namespace.syncKey(checkpointScope)
}

// An ArchiveNamespace cannot contain unit separators, so scoped bookkeeping can
// share the table without colliding with data-source names or global progress.
private fun ArchiveNamespace.syncKey(scope: String?): String =
    if (scope == null) value else "$value\u001f$scope"

internal class InvalidPage(val failure: SourceFailure) : Exception()

internal class ArchiveDatabase(context: Context, name: String?) :
    SQLiteOpenHelper(context.applicationContext, name, null, 9) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE archive_entry (
                row_id INTEGER PRIMARY KEY,
                source TEXT NOT NULL,
                kind TEXT NOT NULL,
                source_id TEXT NOT NULL,
                parent_kind TEXT,
                parent_id TEXT,
                title TEXT NOT NULL,
                presenters TEXT NOT NULL,
                broadcast_wall_time TEXT,
                broadcast_offset_time TEXT,
                duration_seconds INTEGER,
                part_group TEXT,
                part_number INTEGER,
                media_reference TEXT,
                unavailable_reason TEXT,
                catalogue_ref TEXT,
                artwork_ref TEXT,
                description TEXT,
                search_terms TEXT NOT NULL,
                broadcast_terms TEXT NOT NULL,
                generation INTEGER NOT NULL,
                UNIQUE(source, kind, source_id),
                FOREIGN KEY(source, parent_kind, parent_id)
                    REFERENCES archive_entry(source, kind, source_id)
                    ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX archive_entry_parent ON archive_entry(source, parent_kind, parent_id)")
        db.execSQL("CREATE INDEX archive_entry_generation ON archive_entry(source, generation, kind)")
        createBrowseIndexes(db)
        db.execSQL("CREATE VIRTUAL TABLE archive_fts USING fts4(search_terms, broadcast_terms, content=archive_entry, tokenize=unicode61)")
        // With external content FTS4 needs old terms before the backing row changes.
        // Deletions caused by the parent foreign key also fire these triggers.
        db.execSQL(
            """
            CREATE TRIGGER archive_fts_before_delete BEFORE DELETE ON archive_entry
            WHEN OLD.kind != 'STATION' BEGIN
                DELETE FROM archive_fts WHERE docid=OLD.row_id;
            END
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TRIGGER archive_fts_before_update BEFORE UPDATE OF search_terms, broadcast_terms ON archive_entry
            WHEN OLD.kind != 'STATION' BEGIN
                DELETE FROM archive_fts WHERE docid=OLD.row_id;
            END
            """.trimIndent(),
        )
        for (event in listOf("INSERT", "UPDATE OF search_terms, broadcast_terms")) {
            val operation = event.substringBefore(' ').lowercase()
            db.execSQL(
                """
                CREATE TRIGGER archive_fts_after_$operation AFTER $event ON archive_entry
                WHEN NEW.kind != 'STATION' BEGIN
                    INSERT INTO archive_fts(docid, search_terms, broadcast_terms)
                    VALUES (NEW.row_id, NEW.search_terms, NEW.broadcast_terms);
                END
                """.trimIndent(),
            )
        }
        db.execSQL(
            """
            CREATE TABLE archive_sync (
                source TEXT PRIMARY KEY, generation INTEGER NOT NULL,
                mode TEXT, revision TEXT, cursor TEXT, pages INTEGER NOT NULL,
                complete_revision TEXT, complete_at INTEGER, failure TEXT, retry_at INTEGER,
                skipped_listings INTEGER NOT NULL DEFAULT 0,
                last_observed_at INTEGER
            )
            """.trimIndent(),
        )
        createProgrammeImports(db)
        PublicLedger.create(db)
        db.execSQL("CREATE TABLE archive_cursor (source TEXT, cursor TEXT, PRIMARY KEY(source, cursor))")
        db.execSQL(
            """
            CREATE TABLE archive_pending_removal (
                source TEXT, kind TEXT, source_id TEXT, PRIMARY KEY(source, kind, source_id)
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..8 && newVersion == 9)
        // Nullable metadata only. No index rebuild, invalidation of completed tickets,
        // or automatic source requests; existing rows gain descriptions on normal observations.
        val hasDescription = db.rawQuery("PRAGMA table_info(archive_entry)", null).use { rows ->
            val name = rows.getColumnIndexOrThrow("name")
            generateSequence { if (rows.moveToNext()) rows.getString(name) else null }.any { it == "description" }
        }
        if (!hasDescription) db.execSQL("ALTER TABLE archive_entry ADD COLUMN description TEXT")
        if (oldVersion == 1) {
            db.execSQL("ALTER TABLE archive_sync ADD COLUMN skipped_listings INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE archive_sync ADD COLUMN last_observed_at INTEGER")
        }
        if (oldVersion < 3) createProgrammeImports(db)
        if (oldVersion < 4) createBrowseIndexes(db)
        PublicLedger.create(db)
        if (oldVersion == 4) PublicLedger.migrateDirectImports(db)
        // Pre-review v5 kept totals but no article spans, so a completed or partial range
        // cannot prove its boundary composition. Preserve entries, refresh tickets on consent.
        if (oldVersion == 5) db.execSQL("UPDATE public_page SET outcome=NULL WHERE category!=0 AND outcome='OK'")
        // Older public indices did not observe programme artwork. Re-observe
        // only already-successful first pages once, after the next directory splash.
        // Never clear episode records, deeper receipts or personal history.
        if (oldVersion in 6..7) db.execSQL("""UPDATE public_page SET outcome=NULL
            WHERE category!=0 AND page=1 AND outcome='OK' AND EXISTS (
                SELECT 1 FROM archive_entry e WHERE e.source=? AND e.kind='PROGRAMME'
                AND e.source_id=public_page.station||':'||public_page.category
                AND (e.artwork_ref IS NULL OR e.artwork_ref NOT LIKE 'pr-art:%')
            )""", arrayOf(PublicRadioArchive.NAMESPACE.value))
    }

    private fun createBrowseIndexes(db: SQLiteDatabase) {
        // Avoid sorting the entire local archive to show eight shelf cards.
        // Partial indexes cover the two ordered entry types without indexing
        // unrelated rows; the scoped variants also keep parent paging bounded.
        val titleOrder = "title COLLATE NOCASE, source_id"
        for ((kind, prefix, order) in listOf(
            Triple(EntryKind.PROGRAMME, "programmes", titleOrder),
            Triple(EntryKind.EPISODE, "episodes", "broadcast_wall_time DESC, $titleOrder"),
        )) {
            db.execSQL("CREATE INDEX archive_browse_$prefix ON archive_entry(source, $order) WHERE kind='${kind.name}'")
            db.execSQL(
                "CREATE INDEX archive_browse_parent_$prefix ON archive_entry(source, parent_kind, parent_id, $order) WHERE kind='${kind.name}'",
            )
        }
    }

    private fun createProgrammeImports(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE archive_programme_import (
                source TEXT NOT NULL,
                programme_id TEXT NOT NULL,
                confirmed_path TEXT NOT NULL,
                PRIMARY KEY(source, programme_id)
            )
            """.trimIndent(),
        )
    }

    private fun SQLiteDatabase.rememberProgrammeImport(programme: ArchiveId, confirmedPath: String) {
        val fields = arrayOf(programme.namespace.value, programme.sourceKey)
        val prior = query(
            "archive_programme_import", arrayOf("confirmed_path"), "source=? AND programme_id=?",
            fields, null, null, null,
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        if (prior != confirmedPath) {
            replaceOrThrow("archive_programme_import", null, ContentValues().apply {
                put("source", programme.namespace.value)
                put("programme_id", programme.sourceKey)
                put("confirmed_path", confirmedPath)
            })
        }
    }

    fun programmeImportPath(programme: ArchiveId): String? = readableDatabase.query(
        "archive_programme_import", arrayOf("confirmed_path"), "source=? AND programme_id=?",
        arrayOf(programme.namespace.value, programme.sourceKey), null, null, null,
    ).use { if (it.moveToFirst()) it.getString(0) else null }

    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val value = block(db)
            db.setTransactionSuccessful()
            return value
        } finally {
            db.endTransaction()
        }
    }

    fun begin(
        namespace: ArchiveNamespace,
        mode: RefreshMode,
        restart: Boolean,
        now: Instant,
        checkpointScope: String?,
    ): SyncState =
        transaction { db ->
            val state = db.syncState(namespace, checkpointScope)
            // A persisted quota/transport cooldown gates every mode, including an explicit restart.
            if (state.retryAt?.isAfter(now) == true) return@transaction state
            if (mode == RefreshMode.OBSERVATIONAL) {
                db.observationGate(namespace, now)?.let { (failure, retry) ->
                    return@transaction state.copy(failure = failure, retryAt = retry)
                }
            }
            if (state.mode != null && !restart) {
                require(state.mode == mode) { "Resume the same refresh mode or explicitly restart" }
                return@transaction state
            }
            require(!restart || state.mode == null ||
                mode == RefreshMode.FULL || mode == RefreshMode.OBSERVATIONAL && state.mode == mode
            ) { "Restart an interrupted generation with a fresh traversal" }
            require(mode != RefreshMode.INCREMENTAL || state.completeRevision != null) {
                "Incremental refresh requires a completed full index"
            }
            db.clearPending(state.syncKey)
            state.copy(
                generation = state.generation + 1,
                mode = mode,
                revision = null,
                cursor = null,
                // This traversal cannot certify completeness even if an earlier adapter did.
                completeRevision = state.completeRevision.takeUnless { mode == RefreshMode.OBSERVATIONAL },
                completeAt = state.completeAt.takeUnless { mode == RefreshMode.OBSERVATIONAL },
                pages = 0,
                skippedListings = 0,
                failure = null,
                retryAt = null,
            ).also { db.writeState(it) }
        }

    fun reject(expected: SyncState, failure: SourceFailure, retryAt: Instant? = null, deferred: PublicPageReceipt? = null, now: Instant? = null) {
        transaction { db ->
            if (db.syncState(expected.namespace, expected.checkpointScope) == expected) {
                db.writeState(expected.copy(failure = failure, retryAt = retryAt))
                if (deferred != null && now != null) PublicLedger.commit(db, deferred, now)
            }
        }
    }

    /** Null means a concurrent sync changed the checkpoint; a losing request may not mutate it. */
    fun apply(
        expected: SyncState,
        page: ArchiveReply.Page,
        now: Instant,
        programmeRoute: ProgrammeRouteAdmission?,
        publicReceipt: PublicPageReceipt?,
        checkActive: () -> Unit,
    ): SyncState? =
        try {
            transaction { db ->
                val source = expected.namespace
                if (db.syncState(source, expected.checkpointScope) != expected) return@transaction null
                if (expected.revision != null && expected.revision != page.revision) {
                    throw InvalidPage(SourceFailure.REVISION_CHANGED)
                }

                if (page.nextCursor != null && db.insertWithOnConflict(
                        "archive_cursor",
                        null,
                        ContentValues().apply {
                            put("source", expected.syncKey)
                            put("cursor", page.nextCursor)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE,
                    ) == -1L
                ) throw InvalidPage(SourceFailure.CURSOR_CYCLE)

                val byKey = page.entries.groupBy { it.key }
                if (byKey.any { (_, entries) -> entries.any { it != entries.first() } }) {
                    throw InvalidPage(SourceFailure.INVALID_METADATA)
                }
                var scopedRowsChanged = false
                for (entry in byKey.values.map { it.first() }.sortedBy { it.key.kind }) {
                    checkActive()
                    if (entry.key in page.removals ||
                        expected.mode != RefreshMode.OBSERVATIONAL && db.hasPendingRemoval(entry.key)
                    ) {
                        throw InvalidPage(SourceFailure.INVALID_METADATA)
                    }
                    val prior = db.versionedEntry(entry.key)
                    if (expected.mode == RefreshMode.OBSERVATIONAL) {
                        // Scoped and directory passes may observe the same IDs. The
                        // authoritative generation column is never used as a snapshot here.
                        val observed = when (entry) {
                            is Programme -> {
                                val old = prior?.second as? Programme
                                val provenance = entry.provenance
                                val artwork = old?.provenance?.artworkRef
                                entry.copy(
                                    description = entry.description ?: old?.description,
                                    presenters = entry.presenters.ifEmpty { old?.presenters.orEmpty() },
                                    provenance = if (entry.id.namespace == PublicRadioArchive.NAMESPACE &&
                                        provenance != null && provenance.artworkRef == null &&
                                        PublicArtwork.url(artwork) != null
                                    ) provenance.copy(artworkRef = artwork) else provenance,
                                )
                            }
                            is Episode -> {
                                val old = prior?.second as? Episode
                                // A listing can omit a locator supplied by the exact verified article
                                // detail. Only preserve it for that same admitted detail path; a
                                // changed detail URL or explicit withdrawal always wins; an inconclusive listing
                                // never supersedes the exact publisher detail it still designates.
                                val priorPath = old?.provenance?.catalogueRef
                                val exactDetailId = priorPath?.let { EPISODE_LINK.matchEntire(it)?.groupValues?.get(2) }
                                val ref = old?.media as? ArchiveMedia.Reference
                                val incoming = entry.provenance?.catalogueRef
                                val sameArticle = incoming == priorPath || incoming == "article:${entry.id.sourceKey.substringAfterLast(':')}"
                                val keepDetail = publicReceipt != null && exactDetailId != null && sameArticle &&
                                    ref?.locator == "mp3:$exactDetailId" && entry.programme == old?.programme &&
                                    (entry.media == ArchiveMedia.Unknown || (incoming == priorPath &&
                                        entry.media == ArchiveMedia.Unavailable(Unavailability.UNSUPPORTED_LOCATOR)))
                                val provenance = if (keepDetail) old?.provenance else entry.provenance
                                val artwork = entry.provenance?.artworkRef ?: old?.provenance?.artworkRef
                                entry.copy(
                                    description = entry.description ?: old?.description,
                                    durationSeconds = entry.durationSeconds ?: old?.durationSeconds,
                                    media = if (keepDetail) checkNotNull(ref) else entry.media,
                                    provenance = if (entry.id.namespace == PublicRadioArchive.NAMESPACE && PublicArtwork.url(artwork) != null)
                                        provenance?.copy(artworkRef = artwork) else provenance,
                                )
                            }
                            else -> entry
                        }
                        if (prior?.second != observed) {
                            db.upsert(observed, 0)
                            scopedRowsChanged = scopedRowsChanged || expected.checkpointScope != null
                        }
                    } else {
                        if (prior?.first == expected.generation && prior.second != entry) {
                            throw InvalidPage(SourceFailure.INVALID_METADATA)
                        }
                        if (prior?.first != expected.generation) db.upsert(entry, expected.generation)
                    }
                }
                if (scopedRowsChanged) db.invalidateSharedAuthority(source)
                for (key in page.removals) {
                    checkActive()
                    if (db.versionedEntry(key)?.first == expected.generation) {
                        throw InvalidPage(SourceFailure.INVALID_METADATA)
                    }
                    db.insertWithOnConflict(
                        "archive_pending_removal", null, ContentValues().apply {
                            put("source", source.value)
                            put("kind", key.kind.name)
                            put("source_id", key.id.sourceKey)
                        }, SQLiteDatabase.CONFLICT_IGNORE,
                    )
                }

                val next = if (page.nextCursor == null && expected.mode == RefreshMode.OBSERVATIONAL) {
                    db.clearPending(expected.syncKey)
                    expected.copy(
                        mode = null, revision = null, cursor = null, pages = expected.pages + 1,
                        failure = null, retryAt = null,
                    )
                } else if (page.nextCursor == null) {
                    val observedCounts = db.counts(source, expected.generation)
                    if (expected.mode == RefreshMode.FULL) {
                        db.delete(
                            "archive_entry", "source=? AND generation!=?",
                            arrayOf(source.value, expected.generation.toString()),
                        )
                    } else {
                        // Every child's own tombstone is required. Applying this
                        // to each staged parent also covers deeper descendants.
                        if (db.hasImplicitRemoval(source)) throw InvalidPage(SourceFailure.INVALID_METADATA)
                        db.execSQL(
                            """
                            DELETE FROM archive_entry WHERE source=? AND EXISTS (
                                SELECT 1 FROM archive_pending_removal p
                                WHERE p.source=archive_entry.source AND p.kind=archive_entry.kind
                                  AND p.source_id=archive_entry.source_id
                            )
                            """.trimIndent(),
                            arrayOf(source.value),
                        )
                    }
                    // A cascade or incomplete source must not silently drop newly observed content.
                    if (db.counts(source) != page.finalTotals ||
                        db.counts(source, expected.generation) != observedCounts
                    ) throw InvalidPage(SourceFailure.COVERAGE_MISMATCH)
                    db.clearPending(expected.syncKey)
                    expected.copy(
                        mode = null, revision = null, cursor = null, pages = expected.pages + 1,
                        completeRevision = page.revision, completeAt = now, failure = null, retryAt = null,
                    )
                } else {
                    expected.copy(
                        revision = page.revision, cursor = page.nextCursor, pages = expected.pages + 1,
                        failure = null, retryAt = null,
                    )
                }
                val progressed = next.copy(
                    skippedListings = next.skippedListings + if (page.skippedListing) 1 else 0,
                    lastObservedAt = if (expected.mode == RefreshMode.OBSERVATIONAL && !page.skippedListing) {
                        maxOf(next.lastObservedAt ?: now, now)
                    } else next.lastObservedAt,
                )
                if (programmeRoute != null && expected.mode == RefreshMode.OBSERVATIONAL &&
                    programmeRoute.programme.namespace == source && !page.skippedListing &&
                    page.entries.any {
                        if (expected.cursor == null) it is Programme && it.id == programmeRoute.programme
                        else it is Episode && it.programme == programmeRoute.programme
                    }
                ) {
                    // Replace the accepted resume path only with a safely
                    // committed page, not a candidate link that failed or was
                    // cancelled before a single valid page arrived.
                    db.rememberProgrammeImport(programmeRoute.programme, programmeRoute.confirmedPath)
                }
                publicReceipt?.let { PublicLedger.commit(db, it, now) }
                db.writeState(progressed)
                checkActive()
                progressed
            }
        } catch (_: SQLiteConstraintException) {
            throw InvalidPage(SourceFailure.INVALID_METADATA)
        }

    internal fun choosePublicWork(
        directories: List<PublicStationDirectory>, selected: PublicCatalogueLink?, restart: Boolean,
        partition: PublicWorkPartition = PublicWorkPartition.ALL,
    ): PublicTicket? = transaction { PublicLedger.choose(it, directories, selected, restart, partition) }

    internal fun prepareDirectories(directories: List<PublicStationDirectory>, gapsOnly: Boolean) =
        transaction { PublicLedger.prepareDirectories(it, directories, gapsOnly) }

    internal fun directoryObservation(directoryCount: Int, now: Instant): DirectoryObservation =
        transaction { db -> PublicLedger.directoryObservation(db, publicStatus(null, now), directoryCount) }

    internal fun prepareEpisodeGaps() = transaction(PublicLedger::prepareEpisodeGaps)

    internal fun hasEpisodeWork(): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM public_page WHERE category!=0 AND (outcome IS NULL OR outcome='LEGACY') LIMIT 1", null,
    ).use { it.moveToFirst() }

    internal fun publicProgrammePath(id: ArchiveId): String? {
        if (id.namespace != PublicRadioArchive.NAMESPACE) return null
        val parts = id.sourceKey.split(':',limit=2)
        val category = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it>0 } ?: return null
        return readableDatabase.rawQuery("SELECT path FROM public_lane WHERE station=? AND category=?",
            arrayOf(parts.first(),category.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    }

    internal fun publicStatus(selected: PublicCatalogueLink?, now: Instant): IndexStatus =
        transaction { db ->
            val base = status(PublicRadioArchive.NAMESPACE)
            val status = PublicLedger.status(db, base, selected)
            val planner = db.syncState(base.namespace, PublicRadioArchive.PLANNER_SCOPE)
            val gate = db.observationGate(base.namespace, now)
            when {
                gate != null -> status.copy(failure=gate.first,retryNotBefore=gate.second)
                planner.failure in setOf(SourceFailure.OFFLINE,SourceFailure.NOT_AUTHORIZED) -> status.copy(failure=planner.failure)
                else -> status
            }
        }

    fun status(namespace: ArchiveNamespace, checkpointScope: String? = null): IndexStatus {
        val db = readableDatabase
        // A read transaction keeps coverage and counts from different commits from mixing.
        db.beginTransactionNonExclusive()
        try {
            val state = db.syncState(namespace, checkpointScope)
            val counts = db.counts(namespace)
            val coverage = when {
                state.mode == null && state.completeRevision != null -> IndexCoverage.COMPLETE
                state.pages > 0 || !counts.isEmpty || state.completeRevision != null -> IndexCoverage.PARTIAL
                else -> IndexCoverage.UNINDEXED
            }
            val mostRecent = if (checkpointScope == null) db.latestObservationField(namespace, "last_observed_at") else state.lastObservedAt
            db.setTransactionSuccessful()
            return IndexStatus(
                namespace, coverage, counts, state.pages, state.cursor,
                state.completeRevision, state.completeAt, state.failure, state.retryAt, state.skippedListings, mostRecent,
            )
        } finally {
            db.endTransaction()
        }
    }

    fun search(match: String, limit: Int): List<ArchiveEntry> = readableDatabase.rawQuery(
        """
        SELECT e.* FROM archive_fts JOIN archive_entry e ON e.row_id=archive_fts.docid
        WHERE archive_fts MATCH ?
        ORDER BY e.title COLLATE NOCASE, e.source, e.kind, e.source_id LIMIT ?
        """.trimIndent(), arrayOf(match, limit.toString()),
    ).use(::readEntries)

    /** Scope before LIMIT so episode-heavy results cannot hide programme matches. */
    fun searchProgrammes(match: String, namespace: ArchiveNamespace, limit: Int): List<ArchiveEntry> =
        readableDatabase.rawQuery(
            """
            SELECT e.* FROM archive_fts JOIN archive_entry e ON e.row_id=archive_fts.docid
            WHERE archive_fts MATCH ? AND e.source=? AND e.kind='PROGRAMME'
            ORDER BY e.title COLLATE NOCASE, e.source_id LIMIT ?
            """.trimIndent(), arrayOf(match, namespace.value, limit.toString()),
        ).use(::readEntries)

    fun programmeEpisodeCount(programme: ArchiveId): Long = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM archive_entry WHERE source=? AND kind='EPISODE' AND parent_kind='PROGRAMME' AND parent_id=?",
        arrayOf(programme.namespace.value, programme.sourceKey),
    ).use { rows -> if (rows.moveToFirst()) rows.getLong(0) else 0L }

    internal fun sharedProgrammeArtwork(namespace: ArchiveNamespace, identities: Set<String>): Set<String> {
        if (identities.isEmpty()) return emptySet()
        // Prefix length of pr-art: is fixed. Only the last numeric rendition
        // is ignored; source paths and distinct programme rows stay exact.
        val query = """
            SELECT asset FROM (
                SELECT CASE WHEN instr(substr(artwork_ref, 8), ':') = 0 THEN artwork_ref
                    ELSE substr(artwork_ref, 1, 6 + instr(substr(artwork_ref, 8), ':')) END AS asset
                FROM archive_entry WHERE source=? AND kind='PROGRAMME' AND artwork_ref IS NOT NULL
            ) WHERE asset IN (${identities.joinToString(",") { "?" }}) GROUP BY asset HAVING COUNT(*) > 1
        """.trimIndent()
        return readableDatabase.rawQuery(query, (listOf(namespace.value) + identities).toTypedArray()).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    fun entry(key: EntryKey): ArchiveEntry? = readableDatabase.versionedEntry(key)?.second

    fun entries(
        namespace: ArchiveNamespace,
        kind: EntryKind,
        parent: EntryKey?,
        limit: Int,
        offset: Int,
    ): List<ArchiveEntry> {
        val (sql, args) = browseStatement(namespace, kind, parent, limit, offset)
        return readableDatabase.rawQuery(sql, args).use(::readEntries)
    }

    private fun SQLiteDatabase.syncState(namespace: ArchiveNamespace, scope: String?): SyncState = query(
        "archive_sync", null, "source=?", arrayOf(namespace.syncKey(scope)), null, null, null,
    ).use { rows ->
        if (!rows.moveToFirst()) SyncState(namespace, checkpointScope = scope) else SyncState(
            namespace = namespace,
            generation = rows.number("generation")!!,
            mode = rows.text("mode")?.let(RefreshMode::valueOf),
            revision = rows.text("revision"),
            cursor = rows.text("cursor"),
            pages = rows.number("pages")!!,
            completeRevision = rows.text("complete_revision"),
            completeAt = rows.number("complete_at")?.let(Instant::ofEpochMilli),
            failure = rows.text("failure")?.let(SourceFailure::valueOf),
            retryAt = rows.number("retry_at")?.let(Instant::ofEpochMilli),
            checkpointScope = scope,
            skippedListings = rows.number("skipped_listings")!!,
            lastObservedAt = rows.number("last_observed_at")?.let(Instant::ofEpochMilli),
        )
    }

    private fun SQLiteDatabase.writeState(state: SyncState) {
        replaceOrThrow("archive_sync", null, ContentValues().apply {
            put("source", state.syncKey)
            put("generation", state.generation)
            put("mode", state.mode?.name)
            put("revision", state.revision)
            put("cursor", state.cursor)
            put("pages", state.pages)
            put("complete_revision", state.completeRevision)
            put("complete_at", state.completeAt?.toEpochMilli())
            put("failure", state.failure?.name)
            put("retry_at", state.retryAt?.toEpochMilli())
            put("skipped_listings", state.skippedListings)
            put("last_observed_at", state.lastObservedAt?.toEpochMilli())
        })
    }

    private fun SQLiteDatabase.invalidateSharedAuthority(namespace: ArchiveNamespace) {
        val root = syncState(namespace, null)
        if (root.mode == RefreshMode.OBSERVATIONAL) return
        if (root.mode == null && root.completeRevision == null) return
        // Preserve indexed rows, but an authoritative traversal/snapshot of
        // this same data can no longer certify them. A concurrent fetch will
        // fail its transaction's expected-state check.
        clearPending(root.syncKey)
        writeState(root.copy(
            mode = null, revision = null, cursor = null,
            completeRevision = null, completeAt = null, failure = SourceFailure.REVISION_CHANGED,
        ))
    }

    private fun SQLiteDatabase.observationGate(namespace: ArchiveNamespace, now: Instant): Pair<SourceFailure, Instant>? {
        val prefix = "${namespace.value}\u001f"
        return rawQuery("""SELECT failure,retry_at FROM archive_sync WHERE
            (source=? OR substr(source,1,length(?))=?) AND retry_at>? AND
            failure IN ('RATE_LIMITED','TEMPORARILY_UNAVAILABLE','TIMEOUT')
            ORDER BY retry_at DESC LIMIT 1""", arrayOf(namespace.value,prefix,prefix,now.toEpochMilli().toString())).use {
            if (it.moveToFirst()) SourceFailure.valueOf(it.getString(0)) to Instant.ofEpochMilli(it.getLong(1)) else null
        }
    }

    private fun SQLiteDatabase.latestObservationField(namespace: ArchiveNamespace, expression: String): Instant? {
        val prefix = "${namespace.value}\u001f"
        return rawQuery(
            "SELECT MAX($expression) FROM archive_sync WHERE source=? OR substr(source, 1, length(?)) = ?",
            arrayOf(namespace.value, prefix, prefix),
        ).use { rows ->
            if (rows.moveToFirst() && !rows.isNull(0)) Instant.ofEpochMilli(rows.getLong(0)) else null
        }
    }

    private fun SQLiteDatabase.clearPending(syncKey: String) {
        for (table in listOf("archive_cursor", "archive_pending_removal")) {
            delete(table, "source=?", arrayOf(syncKey))
        }
    }

    private fun SQLiteDatabase.hasImplicitRemoval(source: ArchiveNamespace): Boolean = rawQuery(
        """
        SELECT 1
        FROM archive_pending_removal parent_removal
        JOIN archive_entry child
          ON child.source=parent_removal.source
          AND child.parent_kind=parent_removal.kind
          AND child.parent_id=parent_removal.source_id
        WHERE parent_removal.source=? AND NOT EXISTS (
          SELECT 1 FROM archive_pending_removal child_removal
          WHERE child_removal.source=child.source
            AND child_removal.kind=child.kind
            AND child_removal.source_id=child.source_id
        )
        LIMIT 1
        """.trimIndent(),
        arrayOf(source.value),
    ).use { it.moveToFirst() }

    private fun SQLiteDatabase.hasPendingRemoval(key: EntryKey): Boolean = query(
        "archive_pending_removal", arrayOf("source_id"), "source=? AND kind=? AND source_id=?",
        key.args(), null, null, null,
    ).use { it.moveToFirst() }

    private fun SQLiteDatabase.versionedEntry(key: EntryKey): Pair<Long, ArchiveEntry>? = query(
        "archive_entry", null, "source=? AND kind=? AND source_id=?", key.args(), null, null, null,
    ).use { if (it.moveToFirst()) it.number("generation")!! to it.entry() else null }

    private fun SQLiteDatabase.counts(namespace: ArchiveNamespace, generation: Long? = null): ArchiveCounts {
        val sql = if (generation == null) "source=?" else "source=? AND generation=?"
        val params = listOfNotNull(namespace.value, generation?.toString()).toTypedArray()
        val counts = mutableMapOf<EntryKind, Long>()
        rawQuery("SELECT kind, COUNT(*) FROM archive_entry WHERE $sql GROUP BY kind", params).use { rows ->
            while (rows.moveToNext()) counts[EntryKind.valueOf(rows.getString(0))] = rows.getLong(1)
        }
        return ArchiveCounts(
            counts[EntryKind.STATION] ?: 0, counts[EntryKind.PROGRAMME] ?: 0, counts[EntryKind.EPISODE] ?: 0,
        )
    }

    private fun SQLiteDatabase.upsert(entry: ArchiveEntry, generation: Long) {
        val parent = when (entry) {
            is Station -> null
            is Programme -> EntryKey(EntryKind.STATION, entry.station)
            is Episode -> EntryKey(EntryKind.PROGRAMME, entry.programme)
        }
        val episode = entry as? Episode
        val presenters = when (entry) {
            is Station -> emptyList()
            is Programme -> entry.presenters
            is Episode -> entry.presenters
        }
        val day = episode?.broadcastTime?.local?.toLocalDate()
        val values = ContentValues().apply {
            put("source", entry.id.namespace.value)
            put("kind", entry.key.kind.name)
            put("source_id", entry.id.sourceKey)
            put("parent_kind", parent?.kind?.name)
            put("parent_id", parent?.id?.sourceKey)
            put("title", entry.title)
            put("description", (entry as? Programme)?.description ?: episode?.description)
            put("presenters", JSONArray(presenters).toString())
            put("broadcast_wall_time", episode?.broadcastTime?.local?.toString())
            put("broadcast_offset_time", (episode?.broadcastTime as? BroadcastTime.WithOffset)?.time?.toString())
            put("duration_seconds", episode?.durationSeconds)
            put("part_group", episode?.part?.group?.sourceKey)
            put("part_number", episode?.part?.number)
            put("media_reference", (episode?.media as? ArchiveMedia.Reference)?.locator)
            put("unavailable_reason", (episode?.media as? ArchiveMedia.Unavailable)?.reason?.name)
            put("catalogue_ref", entry.provenance?.catalogueRef)
            put("artwork_ref", entry.provenance?.artworkRef)
            put("generation", generation)
            put("search_terms", PolishSearch.document(entry.title, presenters.joinToString(" "), day?.toString().orEmpty()))
            put("broadcast_terms", day?.let(PolishSearch::broadcastTerms).orEmpty())
        }
        if (update("archive_entry", values, "source=? AND kind=? AND source_id=?", entry.key.args()) == 0) {
            insertOrThrow("archive_entry", null, values)
        }
    }

    private fun EntryKey.args() = arrayOf(id.namespace.value, kind.name, id.sourceKey)

    private fun Cursor.text(name: String): String? = getString(getColumnIndexOrThrow(name))

    private fun Cursor.number(name: String): Long? = getColumnIndexOrThrow(name).let { index ->
        if (isNull(index)) null else getLong(index)
    }

    private fun readEntries(rows: Cursor): List<ArchiveEntry> = buildList {
        while (rows.moveToNext()) add(rows.entry())
    }

    private fun Cursor.entry(): ArchiveEntry {
        val source = ArchiveNamespace(text("source")!!)
        val id = ArchiveId(source, text("source_id")!!)
        val title = text("title")!!
        val catalogue = text("catalogue_ref")
        val artwork = text("artwork_ref")
        val provenance = if (catalogue == null && artwork == null) null else ArchiveProvenance(catalogue, artwork)
        val kind = EntryKind.valueOf(text("kind")!!)
        if (kind == EntryKind.STATION) return Station(id, title, provenance)
        val names = JSONArray(text("presenters")!!).let { list -> List(list.length()) { list.getString(it) } }
        val parent = ArchiveId(source, text("parent_id")!!)
        if (kind == EntryKind.PROGRAMME) return Programme(id, parent, title, names, provenance, text("description"))
        val timing = text("broadcast_offset_time")?.let { BroadcastTime.WithOffset(OffsetDateTime.parse(it)) }
            ?: text("broadcast_wall_time")?.let { BroadcastTime.Local(LocalDateTime.parse(it)) }
        val part = text("part_group")?.let { BroadcastPart(ArchiveId(source, it), number("part_number")!!.toInt()) }
        val media = text("media_reference")?.let { ArchiveMedia.Reference(it) }
            ?: text("unavailable_reason")?.let { ArchiveMedia.Unavailable(Unavailability.valueOf(it)) }
            ?: ArchiveMedia.Unknown
        return Episode(id, parent, title, names, timing, number("duration_seconds"), part, media, provenance, text("description"))
    }
}

/** SQL and argument pair for the real shelf and catalogue paging statements. */
internal fun browseStatement(
    namespace: ArchiveNamespace,
    kind: EntryKind,
    parent: EntryKey?,
    limit: Int,
    offset: Int,
): Pair<String, Array<String>> {
    val args = mutableListOf(namespace.value)
    val parentWhere = if (parent == null) "" else {
        args.addAll(listOf(parent.kind.name, parent.id.sourceKey))
        " AND parent_kind=? AND parent_id=?"
    }
    args.addAll(listOf(limit.toString(), offset.toString()))
    val sort = if (kind == EntryKind.EPISODE) "broadcast_wall_time DESC, title COLLATE NOCASE, source_id"
        else "title COLLATE NOCASE, source_id"
    // The literal is a closed enum (never caller-supplied SQL) so SQLite can
    // prove the partial-index predicate before choosing an ordered plan.
    val sql = "SELECT * FROM archive_entry WHERE source=? AND kind='${kind.name}'$parentWhere ORDER BY $sort LIMIT ? OFFSET ?"
    return sql to args.toTypedArray()
}
