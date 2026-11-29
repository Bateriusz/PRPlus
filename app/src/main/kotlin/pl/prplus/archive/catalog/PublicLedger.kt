package pl.prplus.archive.catalog

import android.database.sqlite.SQLiteDatabase
import java.time.Instant

/** One unit is exactly one public HTML document. Category zero is reserved for a station directory. */
internal data class PublicTicket(val station: PublicStationDirectory, val category: Int, val path: String, val page: Int) {
    val document: String get() = path + if (page == 1) "" else "?page=$page"
}

internal data class PublicPageReceipt(
    val ticket: PublicTicket, val programmes: List<PublicProgrammeLink> = emptyList(),
    val reported: Int? = null, val gap: SourceFailure? = null, val articles: List<String> = emptyList(),
)

internal interface PlannedObservation : ScopedObservation { val ticket: PublicTicket; val receipt: PublicPageReceipt? }

internal enum class PublicWorkPartition { ALL, DIRECTORIES, EPISODES }

internal data class DirectoryObservation(
    val index: IndexStatus,
    val remaining: Int,
    val refreshedStations: Int,
    val refreshedProgrammes: Int,
    val supplementalPending: Int,
    val directoryGaps: Int,
)

/**
 * SQLite is the queue: no directory array indexes, in-memory checkpoints, or cursor chains.
 * Missing public_page rows have never been admitted; a NULL outcome is pending, OK is observed,
 * and every other value is a retryable *named* gap. Nothing here certifies decoder success.
 */
internal object PublicLedger {
    private const val MAX_REPAIRS = 2
    fun create(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS public_lane(
            station TEXT NOT NULL, category INTEGER NOT NULL, path TEXT NOT NULL,
            reported INTEGER, PRIMARY KEY(station,category))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS public_page(
            station TEXT NOT NULL, category INTEGER NOT NULL, page INTEGER NOT NULL,
            outcome TEXT, observed_at INTEGER, PRIMARY KEY(station,category,page),
            FOREIGN KEY(station,category) REFERENCES public_lane(station,category))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS public_seen(station TEXT, category INTEGER, page INTEGER,
            article TEXT NOT NULL, PRIMARY KEY(station,category,page,article),
            FOREIGN KEY(station,category,page) REFERENCES public_page(station,category,page) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS public_article_page ON public_seen(station,category,article,page)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS public_repair(station TEXT,category INTEGER,attempts INTEGER NOT NULL,
            PRIMARY KEY(station,category), FOREIGN KEY(station,category) REFERENCES public_lane(station,category))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS public_directory_listing(
            station TEXT NOT NULL, category INTEGER NOT NULL, supplemental INTEGER NOT NULL,
            PRIMARY KEY(station,category))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS public_queue ON public_page(outcome,(category!=0),page,station,category)")
        db.execSQL("CREATE INDEX IF NOT EXISTS public_selected ON public_page(station,category,outcome,page)")
    }

    /** v4 direct programme checkpoints contain an exact admitted path, next page and reported
     * total. Import this unambiguous part of the old traversal. The old global directory-index
     * cursor cannot safely identify a programme in a mutable station and is not replayed.
     * Never derive URLs from stored names or use an unvalidated path in a request.
     */
    fun migrateDirectImports(db: SQLiteDatabase) {
        val namespace = PublicRadioArchive.NAMESPACE
        db.rawQuery("SELECT programme_id,confirmed_path FROM archive_programme_import WHERE source=?",arrayOf(namespace.value)).use { rows ->
            while (rows.moveToNext()) {
                val path = rows.getString(1)
                val link = PublicCatalogueLink.parse("https://www.polskieradio.pl$path", PUBLIC_DIRECTORIES) ?: continue
                if (link.episodePath != null || link.programme.programmeId(link.station).sourceKey != rows.getString(0)) continue
                val station = link.station.id
                val category = link.programme.category
                admit(db,station,category,path)
                val scope = "${namespace.value}\u001f${link.checkpointScope}"
                db.rawQuery("SELECT cursor,pages,last_observed_at FROM archive_sync WHERE source=? AND mode='OBSERVATIONAL'",arrayOf(scope)).use { old ->
                    if (!old.moveToFirst() || old.isNull(0)) return@use
                    val coordinates = old.getString(0).split(':').map { it.toIntOrNull() }
                    val next = coordinates.getOrNull(0) ?: return@use
                    val total = coordinates.getOrNull(1) ?: return@use
                    if (coordinates.size != 2 || total !in 1..MAX_REPORTED_EPISODES ||
                        next !in 2..((total+EPISODES_PER_PAGE-1)/EPISODES_PER_PAGE) || old.getLong(1) != (next-1).toLong()) return@use
                    val now = Instant.ofEpochMilli(old.getLong(2))
                    commit(db,PublicPageReceipt(PublicTicket(link.station,category,path,1),reported=total),now)
                    db.execSQL("UPDATE public_page SET outcome='LEGACY',observed_at=? WHERE station=? AND category=? AND page<?",
                        arrayOf<Any>(now.toEpochMilli(),station,category,next))
                }
            }
        }
    }

    private fun admit(db: SQLiteDatabase, station: String, category: Int, path: String) {
        db.execSQL("INSERT OR IGNORE INTO public_lane(station,category,path) VALUES(?,?,?)", arrayOf<Any>(station,category,path))
        db.execSQL("INSERT OR IGNORE INTO public_page(station,category,page) VALUES(?,?,1)", arrayOf<Any>(station,category))
    }

    private fun changedRoute(db: SQLiteDatabase, key: Array<String>) {
        // An alias for the same category can describe an entirely different order, even
        // with the same count and no article overlap. Reobserve *every* offset.
        db.execSQL("UPDATE public_lane SET reported=NULL WHERE station=? AND category=?",key)
        db.execSQL("DELETE FROM public_page WHERE station=? AND category=? AND page>1",key)
        db.execSQL("UPDATE public_page SET outcome=NULL WHERE station=? AND category=? AND page=1",key)
        db.execSQL("DELETE FROM public_seen WHERE station=? AND category=?",key)
        db.execSQL("DELETE FROM public_repair WHERE station=? AND category=?",key)
    }

    /** Recheck only failures on retry, or revisit successful observations on a fresh explicit pass. */
    private fun reset(db: SQLiteDatabase, where: String, args: Array<String>) {
        db.execSQL("DELETE FROM public_repair WHERE $where",args)
        val hasGaps = db.rawQuery("SELECT 1 FROM public_page WHERE $where AND outcome NOT IN ('LEGACY','OK') LIMIT 1", args).use { it.moveToFirst() }
        if (hasGaps) {
            // A now-missing tail can be a decreased publisher total, not a permanent
            // bad page. Revalidate the affected lane's first page once per explicit retry.
            db.execSQL("""UPDATE public_page SET outcome=NULL WHERE $where AND page=1 AND
                EXISTS (SELECT 1 FROM public_page gap WHERE gap.station=public_page.station
                    AND gap.category=public_page.category AND gap.outcome NOT IN ('LEGACY','OK') AND gap.page>1)""",args)
            db.execSQL("UPDATE public_page SET outcome=NULL WHERE $where AND outcome NOT IN ('LEGACY','OK')",args)
        } else db.execSQL("UPDATE public_page SET outcome=NULL WHERE $where",args)
    }

    fun prepareDirectories(db: SQLiteDatabase, directories: List<PublicStationDirectory>, gapsOnly: Boolean = false) {
        directories.forEach { admit(db, it.id, 0, it.path) }
        val filter = if (gapsOnly) " AND outcome!='OK'" else ""
        db.execSQL("UPDATE public_page SET outcome=NULL WHERE category=0$filter")
    }

    /** Explicit startup recovery also reopens failed episode tickets, never successful siblings. */
    fun prepareEpisodeGaps(db: SQLiteDatabase) {
        val gap = "outcome NOT IN ('LEGACY','OK')"
        db.execSQL("""DELETE FROM public_repair WHERE EXISTS (
            SELECT 1 FROM public_page p WHERE p.station=public_repair.station
            AND p.category=public_repair.category AND p.category!=0 AND p.$gap
        )""")
        val structuralTail = """EXISTS (SELECT 1 FROM public_page tail
            WHERE tail.station=public_page.station AND tail.category=public_page.category AND tail.page>1
            AND tail.outcome IN ('INVALID_METADATA','COVERAGE_MISMATCH','REVISION_CHANGED'))"""
        // A migrated anchor can have a previous denominator but no stored membership.
        // In this explicit structural replay, previously verified siblings cannot be
        // tied to the new anchor. Reopen those siblings now, without touching unrelated
        // lanes or the normal migration's tail-first work order.
        db.execSQL("""UPDATE public_page SET outcome=NULL WHERE category!=0 AND page>1 AND outcome='OK'
            AND EXISTS (SELECT 1 FROM public_page anchor
                JOIN public_lane l ON l.station=anchor.station AND l.category=anchor.category
                WHERE anchor.station=public_page.station AND anchor.category=public_page.category
                AND anchor.page=1 AND anchor.outcome IN ('OK','LEGACY') AND l.reported IS NOT NULL)
            AND NOT EXISTS (SELECT 1 FROM public_seen first
                WHERE first.station=public_page.station AND first.category=public_page.category AND first.page=1)
            AND $structuralTail""")
        // A structural tail failure can mean the broadcaster shortened the listing.
        // Confirm the current total once via only the affected programme's first page.
        db.execSQL("""UPDATE public_page SET outcome=NULL WHERE category!=0 AND page=1 AND outcome IN ('OK','LEGACY')
            AND $structuralTail""")
        db.execSQL("UPDATE public_page SET outcome=NULL WHERE category!=0 AND $gap")
    }

    fun choose(
        db: SQLiteDatabase, directories: List<PublicStationDirectory>, selected: PublicCatalogueLink?, restart: Boolean,
        partition: PublicWorkPartition = PublicWorkPartition.ALL,
    ): PublicTicket? {
        require(selected == null || partition == PublicWorkPartition.ALL)
        val where = if (selected != null) "p.station=? AND p.category=?" else when (partition) {
            PublicWorkPartition.ALL -> "1"
            PublicWorkPartition.DIRECTORIES -> "p.category=0"
            PublicWorkPartition.EPISODES -> "p.category!=0"
        }
        val args = if (selected == null) emptyArray() else arrayOf(selected.station.id, selected.programme.category.toString())
        if (selected == null) {
            directories.forEach { admit(db,it.id,0,it.path) }
        } else {
            // A pasted alias must prove page one on its own before replacing any admitted path.
            val admitted = db.rawQuery("SELECT path FROM public_lane WHERE station=? AND category=?", args)
                .use { if (it.moveToFirst()) it.getString(0) else null }
            if (admitted != selected.programme.path) {
                return PublicTicket(selected.station, selected.programme.category, selected.programme.path, 1)
            }
        }
        if (restart) {
            if (partition == PublicWorkPartition.DIRECTORIES) {
                // A new foreground launch refreshes each supported directory once. Do
                // not reset any episode ticket, stage or failure recovery checkpoint.
                prepareDirectories(db, directories)
            } else reset(db, where.replace("p.",""), args)
        }
        fun next(predicate: String): PublicTicket? = db.rawQuery("""SELECT p.station,p.category,l.path,p.page FROM public_page p
            JOIN public_lane l USING(station,category) WHERE $where AND $predicate
            ORDER BY (p.category!=0),p.page,
            CASE WHEN p.page=1 AND EXISTS (SELECT 1 FROM public_directory_listing d
                WHERE d.station=p.station AND d.category=p.category AND d.supplemental=1) THEN 0 ELSE 1 END,
            p.station,p.category LIMIT 1""", args).use {
            if (!it.moveToFirst()) null else PublicTicket(
                directories.single { station -> station.id == it.getString(0) }, it.getInt(1), it.getString(2), it.getInt(3),
            )
        }
        // v4 knew the next page, not which articles belonged to earlier offsets. Resume
        // new tail work first, then verify its legacy prefix before claiming completion.
        return next("p.outcome IS NULL") ?: next("p.outcome='LEGACY'")
    }

    fun commit(db: SQLiteDatabase, receipt: PublicPageReceipt, now: Instant) {
        val t = receipt.ticket
        val key = arrayOf(t.station.id, t.category.toString())
        val prior = db.rawQuery("SELECT path,reported FROM public_lane WHERE station=? AND category=?", key)
            .use { if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) null else it.getInt(1)) else null }
        val accepted = prior?.first
        val previousTotal = prior?.second?.takeIf { accepted == t.path }
        // Never replace a known route or poison its successful checkpoint when a pasted alias fails.
        if (receipt.gap != null && accepted != t.path) return
        admit(db, t.station.id,t.category,t.path)
        if (accepted != null && accepted != t.path) {
            db.execSQL("UPDATE public_lane SET path=? WHERE station=? AND category=?", arrayOf(t.path,*key))
            changedRoute(db,key)
        }
        if (receipt.gap == null) {
            if (t.category == 0) db.delete("public_directory_listing", "station=?", arrayOf(t.station.id))
            for (programme in receipt.programmes) {
                db.execSQL("INSERT INTO public_directory_listing VALUES(?,?,?)",
                    arrayOf<Any>(t.station.id, programme.category, if (programme.supplemental || programme.title == null) 1 else 0))

                val child = arrayOf(t.station.id, programme.category.toString())
                admit(db,t.station.id,programme.category,programme.path)
                // The current directory can publish a renamed route. Keep stable category identity
                // and committed rows; verify the new first page before trusting its current total.
                val changed = db.compileStatement("UPDATE public_lane SET path=? WHERE station=? AND category=? AND path!=?").use {
                    it.bindString(1,programme.path); it.bindString(2,child[0]); it.bindString(3,child[1]); it.bindString(4,programme.path)
                    it.executeUpdateDelete() > 0
                }
                if (changed) changedRoute(db,child)
            }
            receipt.reported?.let { total ->
                val last = maxOf(1, (total + EPISODES_PER_PAGE - 1) / EPISODES_PER_PAGE)
                if (total != previousTotal) {
                    db.execSQL("UPDATE public_lane SET reported=? WHERE station=? AND category=?", arrayOf<Any>(total,*key))
                    // Never delete archive entries on disappearance or shifting offset pages.
                    db.execSQL("DELETE FROM public_page WHERE station=? AND category=? AND page>?", arrayOf<Any>(*key,last))
                    db.execSQL("""WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<?)
                        INSERT OR IGNORE INTO public_page(station,category,page) SELECT ?,?,i FROM n""", arrayOf<Any>(last,*key))
                }
                val changed = previousTotal != null && total != previousTotal
                // A repeat article on two different offsets is direct evidence of a moving page
                // boundary, even when total stayed constant. Revisit earlier pages as well.
                val ids = receipt.articles.distinct()
                // An anchor being revalidated can change membership without changing its
                // total or overlapping the old tail. These offset pages no longer form one
                // coherent observation, even if each page would parse successfully alone.
                val previousFirstPage = if (t.page == 1 && previousTotal != null) db.rawQuery(
                    "SELECT article FROM public_seen WHERE station=? AND category=? AND page=1", key,
                ).use { rows -> buildSet { while (rows.moveToNext()) add(rows.getString(0)) } } else emptySet()
                val changedFirstPage = previousFirstPage.isNotEmpty() && previousFirstPage != ids.toSet()
                // The v4 cursor proves which offset to try first, not that accepting a
                // later first page certifies previously observed siblings. Bind this anchor
                // once, then reconcile only its own lane if those siblings need proof.
                val boundAfterVerifiedSibling = t.page == 1 && previousTotal != null &&
                    previousFirstPage.isEmpty() && db.rawQuery("""SELECT 1 FROM public_page
                        WHERE station=? AND category=? AND page>1 AND outcome='OK' LIMIT 1""",
                        key,
                    ).use { it.moveToFirst() }
                val overlaps = ids.isNotEmpty() && db.rawQuery("""SELECT 1 FROM public_seen s
                    JOIN public_page p USING(station,category,page) WHERE s.station=? AND s.category=?
                    AND s.page!=? AND p.outcome='OK' AND s.article IN (${ids.joinToString(",") { "?" }})
                    LIMIT 1""",arrayOf(*key,t.page.toString(),*ids.toTypedArray())).use { it.moveToFirst() }
                if (changed || changedFirstPage || boundAfterVerifiedSibling || overlaps || ids.size != receipt.articles.size) {
                    val attempts = db.rawQuery("SELECT attempts FROM public_repair WHERE station=? AND category=?",key).use {
                        if (it.moveToFirst()) it.getInt(0) else 0
                    }
                    val exhausted = attempts >= MAX_REPAIRS
                    db.execSQL("INSERT OR REPLACE INTO public_repair VALUES(?,?,?)",arrayOf<Any>(*key,attempts+1))
                    db.execSQL("DELETE FROM public_seen WHERE station=? AND category=?",key)
                    if (exhausted) {
                        db.execSQL("UPDATE public_page SET outcome='REVISION_CHANGED' WHERE station=? AND category=?",key)
                        return
                    }
                    db.execSQL("UPDATE public_page SET outcome=NULL WHERE station=? AND category=?",key)
                    // A fresh, noncontradictory page one can start the repaired range immediately.
                    if (t.page != 1 || ids.size != receipt.articles.size) return
                }
                db.execSQL("DELETE FROM public_seen WHERE station=? AND category=? AND page=?",arrayOf<Any>(*key,t.page))
                ids.forEach { id ->
                    db.execSQL("INSERT INTO public_seen VALUES(?,?,?,?)",arrayOf<Any>(*key,t.page,id))
                }
            }
        }
        db.execSQL("UPDATE public_page SET outcome=?, observed_at=? WHERE station=? AND category=? AND page=?",
            arrayOf<Any>(receipt.gap?.name ?: "OK", now.toEpochMilli(), *key, t.page))
    }

    /** Report one directory attempt, independent of its programme episode backlog. */
    fun directoryObservation(db: SQLiteDatabase, index: IndexStatus, directoryCount: Int): DirectoryObservation {
        val progress = db.rawQuery("""SELECT COUNT(CASE WHEN outcome='OK' THEN 1 END),
            COUNT(CASE WHEN outcome IS NOT NULL AND outcome!='OK' THEN 1 END)
            FROM public_page WHERE category=0""", null).use {
            it.moveToFirst()
            it.getInt(0) to it.getInt(1)
        }
        val listed = db.rawQuery("""SELECT COUNT(CASE WHEN l.supplemental=0 OR e.row_id IS NOT NULL THEN 1 END),
            COUNT(CASE WHEN l.supplemental=1 AND e.row_id IS NULL THEN 1 END)
            FROM public_directory_listing l JOIN public_page p ON p.station=l.station AND p.category=0 AND p.outcome='OK'
            LEFT JOIN archive_entry e ON e.source=? AND e.kind='PROGRAMME' AND e.source_id=l.station||':'||l.category""",
            arrayOf(index.namespace.value)).use {
            it.moveToFirst()
            it.getInt(0) to it.getInt(1)
        }
        return DirectoryObservation(index, (directoryCount - progress.first - progress.second).coerceAtLeast(0),
            progress.first, listed.first, listed.second, progress.second)
    }

    fun status(db: SQLiteDatabase, base: IndexStatus, selected: PublicCatalogueLink?): IndexStatus {
        val where = if (selected == null) "1" else "p.station=? AND p.category=?"
        val args = if (selected == null) emptyArray() else arrayOf(selected.station.id, selected.programme.category.toString())
        val inventory = db.rawQuery("""SELECT COUNT(CASE WHEN category=0 AND ok>0 THEN 1 END),
            COUNT(CASE WHEN category!=0 THEN 1 END),COUNT(CASE WHEN category!=0 AND ok>0 THEN 1 END),
            COUNT(CASE WHEN category!=0 AND ok=n THEN 1 END),
            COALESCE(SUM(gaps),0),COALESCE(SUM(n-ok-gaps),0),SUM(reported),COALESCE(SUM(n),0),COALESCE(SUM(ok),0),
            MAX(last_at),MIN(reason),COALESCE(SUM(legacy),0)
            FROM (SELECT p.category,l.reported,COUNT(*) AS n,COUNT(CASE WHEN outcome='OK' THEN 1 END) AS ok,
            COUNT(CASE WHEN outcome NOT IN ('LEGACY','OK') THEN 1 END) AS gaps,
            COUNT(CASE WHEN outcome='LEGACY' THEN 1 END) AS legacy,
            MIN(CASE WHEN outcome NOT IN ('LEGACY','OK') THEN outcome END) AS reason,MAX(CASE WHEN outcome='OK' THEN observed_at END) AS last_at
            FROM public_page p JOIN public_lane l USING(station,category) WHERE $where GROUP BY p.station,p.category)""",args).use {
            it.moveToFirst()
            val mediaArgs = if (selected == null) arrayOf(base.namespace.value)
                else arrayOf(base.namespace.value,selected.programme.programmeId(selected.station).sourceKey)
            val parent = if (selected == null) "" else " AND parent_id=?"
            val media = db.rawQuery("""SELECT COUNT(media_reference),
                COUNT(CASE WHEN unavailable_reason IN ('UNSUPPORTED_LOCATOR','AMBIGUOUS_RECORDINGS') THEN 1 END),
                COUNT(CASE WHEN media_reference IS NULL AND (unavailable_reason IS NULL OR unavailable_reason NOT IN ('UNSUPPORTED_LOCATOR','AMBIGUOUS_RECORDINGS')) THEN 1 END)
                FROM archive_entry WHERE source=? AND kind='EPISODE'$parent""",mediaArgs).use { c ->
                c.moveToFirst(); Triple(c.getInt(0),c.getInt(1),c.getInt(2))
            }
            Triple(PublicInventory(it.getInt(0),it.getInt(1),it.getInt(2),it.getInt(3),it.getInt(4),
                media.first,it.getInt(5),media.second,media.third, if (it.isNull(6)) null else it.getInt(6),
                it.getInt(7),it.getInt(8),it.getInt(11)), if (it.isNull(9)) null else Instant.ofEpochMilli(it.getLong(9)),
                if (it.isNull(10)) null else SourceFailure.valueOf(it.getString(10)))
        }
        val supplemental = if (selected == null) db.rawQuery("""SELECT COUNT(*) FROM public_directory_listing l
            LEFT JOIN archive_entry e ON e.source=? AND e.kind='PROGRAMME' AND e.source_id=l.station||':'||l.category
            WHERE l.supplemental=1 AND e.row_id IS NULL""", arrayOf(base.namespace.value)).use {
            it.moveToFirst(); it.getInt(0)
        } else 0
        val s = inventory.first.copy(supplementalPending = supplemental)
        val unconfirmed = selected != null && db.rawQuery("SELECT 1 FROM public_lane WHERE station=? AND category=? AND path=?",
            arrayOf(*args,selected.programme.path)).use { !it.moveToFirst() }
        return base.copy(
            coverage = if (base.counts.isEmpty && s.observedPages == 0) IndexCoverage.UNINDEXED else IndexCoverage.PARTIAL,
            checkpoint = if (s.pending > 0 || unconfirmed) "pending" else null,
            committedPages = s.observedPages.toLong() + s.legacyPages, failure = inventory.third.takeIf { s.pending == 0 && !unconfirmed },
            skippedListings = s.gaps.toLong(), lastObservedAt = inventory.second ?: base.lastObservedAt,
            inventory = s, lastCompleteAt = null, lastCompleteRevision = null, retryNotBefore = null,
        )
    }
}
