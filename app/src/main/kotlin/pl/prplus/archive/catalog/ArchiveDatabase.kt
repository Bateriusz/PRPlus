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
    SQLiteOpenHelper(context.applicationContext, name, null, 5) {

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
        createArtworkTables(db)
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
        check(oldVersion in 1..4 && newVersion == 5)
        if (oldVersion == 1) {
            db.execSQL("ALTER TABLE archive_sync ADD COLUMN skipped_listings INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE archive_sync ADD COLUMN last_observed_at INTEGER")
        }
        if (oldVersion < 3) createProgrammeImports(db)
        if (oldVersion < 4) createBrowseIndexes(db)
        createArtworkTables(db)
    }

    private fun createArtworkTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE archive_programme_artwork (
                source TEXT NOT NULL,
                programme_id TEXT NOT NULL,
                kind TEXT NOT NULL DEFAULT 'PROGRAMME' CHECK(kind='PROGRAMME'),
                programme_path TEXT NOT NULL,
                finding TEXT NOT NULL,
                publisher_image_id TEXT,
                credit TEXT,
                observed_at INTEGER NOT NULL,
                PRIMARY KEY(source, programme_id),
                FOREIGN KEY(source, kind, programme_id)
                    REFERENCES archive_entry(source, kind, source_id) ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE archive_artwork_scan (
                source TEXT PRIMARY KEY,
                after_id TEXT, upper_id TEXT,
                checked INTEGER NOT NULL, located INTEGER NOT NULL,
                missing INTEGER NOT NULL, rejected INTEGER NOT NULL,
                complete INTEGER NOT NULL, failure TEXT, retry_at INTEGER
            )
            """.trimIndent(),
        )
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

    fun programmeArtwork(programme: ArchiveId): ProgrammeArtwork? = readableDatabase.artwork(programme)

    private fun SQLiteDatabase.artwork(programme: ArchiveId): ProgrammeArtwork? = query(
        "archive_programme_artwork", arrayOf("programme_path", "finding", "publisher_image_id", "credit"),
        "source=? AND programme_id=?", arrayOf(programme.namespace.value, programme.sourceKey), null, null, null,
    ).use {
        if (!it.moveToFirst()) null else runCatching {
            ProgrammeArtwork(programme, it.getString(0), ArtworkFinding.valueOf(it.getString(1)), it.getString(2), it.getString(3))
        }.getOrNull()
    }

    private fun SQLiteDatabase.saveArtwork(art: ProgrammeArtwork, observedAt: Instant) {
        // A malformed/ambiguous observation is not proof that the legitimate
        // previous picture disappeared. A complete recognised missing header is.
        if (art.finding == ArtworkFinding.REJECTED && artwork(art.programme)?.finding == ArtworkFinding.LOCATED) return
        replaceOrThrow("archive_programme_artwork", null, ContentValues().apply {
            put("source", art.programme.namespace.value)
            put("programme_id", art.programme.sourceKey)
            put("programme_path", art.programmePath)
            put("finding", art.finding.name)
            put("publisher_image_id", art.publisherImageId)
            put("credit", art.credit)
            put("observed_at", observedAt.toEpochMilli())
        })
    }

    fun artworkScan(source: ArchiveNamespace): ArtworkBackfill = readableDatabase.artworkScan(source)

    fun beginArtworkScan(source: ArchiveNamespace, restart: Boolean, now: Instant): ArtworkBackfill = transaction { db ->
        val old = db.artworkScan(source)
        if (old.retryNotBefore?.isAfter(now) == true ||
            !restart && (old.upper != null || old.complete)) return@transaction old
        val upper = db.rawQuery(
            "SELECT MAX(source_id) FROM archive_entry WHERE source=? AND kind='PROGRAMME'",
            arrayOf(source.value),
        ).use { if (it.moveToFirst()) it.getString(0) else null }
        ArtworkBackfill(source, upper = upper, complete = upper == null).also { db.writeArtworkScan(it) }
    }

    fun nextArtworkTarget(scan: ArtworkBackfill): ArtworkTarget? {
        val upper = scan.upper ?: return null
        return readableDatabase.rawQuery(
            """
            SELECT e.source_id, COALESCE(i.confirmed_path,e.catalogue_ref)
            FROM archive_entry e
            LEFT JOIN archive_programme_import i ON i.source=e.source AND i.programme_id=e.source_id
            WHERE e.source=? AND e.kind='PROGRAMME' AND e.source_id>? AND e.source_id<=?
            ORDER BY e.source_id LIMIT 1
            """.trimIndent(),
            arrayOf(scan.source.value, scan.after.orEmpty(), upper),
        ).use {
            if (it.moveToFirst()) ArtworkTarget(ArchiveId(scan.source, it.getString(0)), it.getString(1)) else null
        }
    }

    fun updateArtworkScan(
        expected: ArtworkBackfill, next: ArtworkBackfill, artwork: ProgrammeArtwork?, now: Instant, checkActive: () -> Unit,
    ): ArtworkBackfill = transaction { db ->
        val current = db.artworkScan(expected.source)
        if (current != expected) return@transaction current
        checkActive()
        if (artwork != null && db.versionedEntry(EntryKey(EntryKind.PROGRAMME, artwork.programme)) != null) {
            db.saveArtwork(artwork, now)
        }
        checkActive()
        db.writeArtworkScan(next)
        next
    }

    private fun SQLiteDatabase.artworkScan(source: ArchiveNamespace): ArtworkBackfill = query(
        "archive_artwork_scan", null, "source=?", arrayOf(source.value), null, null, null,
    ).use { r ->
        if (!r.moveToFirst()) ArtworkBackfill(source) else ArtworkBackfill(
            source, r.text("after_id"), r.text("upper_id"), r.number("checked")!!.toInt(),
            r.number("located")!!.toInt(), r.number("missing")!!.toInt(), r.number("rejected")!!.toInt(),
            r.number("complete") == 1L, r.text("failure")?.let(SourceFailure::valueOf), r.number("retry_at")?.let(Instant::ofEpochMilli),
        )
    }

    private fun SQLiteDatabase.writeArtworkScan(state: ArtworkBackfill) {
        replaceOrThrow("archive_artwork_scan", null, ContentValues().apply {
            put("source", state.source.value)
            put("after_id", state.after)
            put("upper_id", state.upper)
            put("checked", state.checked)
            put("located", state.located)
            put("missing", state.missing)
            put("rejected", state.rejected)
            put("complete", state.complete)
            put("failure", state.failure?.name)
            put("retry_at", state.retryNotBefore?.toEpochMilli())
        })
    }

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
                db.latestObservationField(namespace, "CASE WHEN failure='RATE_LIMITED' THEN retry_at END")
                    ?.takeIf { it.isAfter(now) }
                    ?.let { return@transaction state.copy(failure = SourceFailure.RATE_LIMITED, retryAt = it) }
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

    fun reject(expected: SyncState, failure: SourceFailure, retryAt: Instant? = null) {
        transaction { db ->
            if (db.syncState(expected.namespace, expected.checkpointScope) == expected) {
                db.writeState(expected.copy(failure = failure, retryAt = retryAt))
            }
        }
    }

    /** Null means a concurrent sync changed the checkpoint; a losing request may not mutate it. */
    fun apply(
        expected: SyncState,
        page: ArchiveReply.Page,
        now: Instant,
        programmeRoute: ProgrammeRouteAdmission?,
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
                            is Programme -> entry.copy(
                                presenters = entry.presenters.ifEmpty { (prior?.second as? Programme)?.presenters.orEmpty() },
                            )
                            is Episode -> entry.copy(
                                durationSeconds = entry.durationSeconds ?: (prior?.second as? Episode)?.durationSeconds,
                            )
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
                page.artwork?.takeIf {
                    it.programme.namespace == source && expected.mode == RefreshMode.OBSERVATIONAL &&
                        db.versionedEntry(EntryKey(EntryKind.PROGRAMME, it.programme)) != null
                }?.let { art ->
                    checkActive()
                    db.saveArtwork(art, now)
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
                db.writeState(progressed)
                checkActive()
                progressed
            }
        } catch (_: SQLiteConstraintException) {
            throw InvalidPage(SourceFailure.INVALID_METADATA)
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

    fun programmeEpisodeCount(programme: ArchiveId): Long = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM archive_entry WHERE source=? AND kind='EPISODE' AND parent_kind='PROGRAMME' AND parent_id=?",
        arrayOf(programme.namespace.value, programme.sourceKey),
    ).use { rows -> if (rows.moveToFirst()) rows.getLong(0) else 0L }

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
        if (kind == EntryKind.PROGRAMME) return Programme(id, parent, title, names, provenance)
        val timing = text("broadcast_offset_time")?.let { BroadcastTime.WithOffset(OffsetDateTime.parse(it)) }
            ?: text("broadcast_wall_time")?.let { BroadcastTime.Local(LocalDateTime.parse(it)) }
        val part = text("part_group")?.let { BroadcastPart(ArchiveId(source, it), number("part_number")!!.toInt()) }
        val media = text("media_reference")?.let { ArchiveMedia.Reference(it) }
            ?: text("unavailable_reason")?.let { ArchiveMedia.Unavailable(Unavailability.valueOf(it)) }
            ?: ArchiveMedia.Unknown
        return Episode(id, parent, title, names, timing, number("duration_seconds"), part, media, provenance)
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
