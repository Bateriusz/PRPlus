package pl.prplus.archive.catalog

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PublicLedgerTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val clock = Clock.fixed(Instant.parse("2026-11-01T12:00:00Z"),ZoneOffset.UTC)
    private val sites = listOf("trojka","dwojka","jedynka","chopin").map { PublicStationDirectory(it,it) }
    private val data = mapOf("trojka" to listOf(9101 to 312,11445 to 91,8685 to 14),
        "dwojka" to listOf(755 to 22), "jedynka" to listOf(15 to 8),"chopin" to listOf(9 to 0))
    private fun path(station: String, category: Int) = "/$station/audycje/programme,$category"

    private fun document(path: String, json: String, links: String=""): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val packet = "0:{\"urlParts\":[$parts]}\n1:$json\n"
        return "$links<script>self.__next_f.push([1,${JsonPrimitive(packet)}])</script>"
    }

    private fun catalogue(path: String, overrideTotal: Int?=null): String {
        val station = path.split('/')[1]
        val programmes = data.getValue(station)
        if (path == "/$station/audycje") {
            val rows = programmes.joinToString(",") { (id,_) -> """{"categoryId":$id,"name":"Programme $id"}""" }
            val links = programmes.joinToString("") { (id,_) -> """<a href="${this.path(station,id)}">Programme $id</a>""" }
            return document(path,"""{"station":"$station","data":[$rows]}""",links)
        }
        val id = path.substringAfterLast(',').substringBefore('?').toInt()
        val total = overrideTotal ?: programmes.single { it.first==id }.second
        val page = path.substringAfter("?page=","1").toInt()
        val rows = ((page-1)*10+1..minOf(page*10,total)).joinToString(",") { n ->
            """{"articleId":$n,"title":"Programme $id episode $n","sounds":["https://static.prsa.pl/00000000-0000-4000-8000-000000000001.mp3"]}"""
        }
        return document(path,"""{"antenna":"$station","categoryId":$id,"total":$total,"showName":"Programme $id","showEpisodes":[$rows]}""")
    }

    @Test fun descriptionsAndArticleArtworkSurviveSparseObservationsAndProcessReopen() = runBlocking {
        val name = "prp15-descriptions-${UUID.randomUUID()}.db"
        val station = PublicStationDirectory("trojka", "Trójka")
        val programme = path("trojka", 42)
        val articleImage = "https://static.prsa.pl/00000000-0000-4000-8000-000000000001.file"
        val cover = "https://static.prsa.pl/00000000-0000-4000-8000-000000000002.file"
        val parent = EntryKey(EntryKind.PROGRAMME, ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:42"))
        val child = EntryKey(EntryKind.EPISODE, ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:42:11"))
        val second = EntryKey(EntryKind.EPISODE, ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:42:12"))
        var sparse = false
        val calls = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url, _ ->
            calls += url
            when (url) {
                station.path -> {
                    val field = if (sparse) "" else ""","description":"Opis audycji.", "image":"$cover""""
                    document(url, """{"station":"trojka","data":[{"categoryId":42,"name":"Audycja"$field}]}""",
                        """<a href="$programme">Audycja</a>""")
                }
                programme -> {
                    val field = if (sparse) "" else ""","lead":"<p>Opis <b>odcinka</b>.</p>", "image":"$articleImage""""
                    document(url, """{"antenna":"trojka","categoryId":42,"showName":"Audycja","total":2,"showEpisodes":[{"articleId":11,"title":"Jeden"$field},{"articleId":12,"title":"Dwa","description":"https://not-allowed.invalid/?token=secret"}]}""")
                }
                else -> error("Unrequested metadata URL")
            }
        }, listOf(station), clock)
        try {
            ArchiveRepository(context, name, clock).use { repo ->
                suspend fun observe() {
                    assertNull(repo.synchronize(source, RefreshMode.OBSERVATIONAL, restart = true).failure)
                }
                observe()
                sparse = true
                observe()
            }
            ArchiveRepository(context, name, clock).use { repo ->
                assertEquals("Opis audycji.", (repo.entry(parent) as Programme).description)
                val episode = repo.entry(child) as Episode
                assertEquals("Opis odcinka.", episode.description)
                assertEquals(PublicArtwork.reference(articleImage), episode.provenance?.artworkRef)
                val absent = repo.entry(second) as Episode
                assertNull(absent.description)
                assertNull(absent.provenance?.artworkRef)
                assertEquals(PublicArtwork.reference(cover), repo.entry(parent)?.provenance?.artworkRef)
                assertEquals(listOf(station.path, programme, station.path, programme), calls)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun versionEightMetadataUpgradeAddsNullableTextWithoutDiscardingRows() {
        val name = "prp15-v8-${UUID.randomUUID()}.db"
        try {
            val file = context.getDatabasePath(name)
            file.parentFile?.mkdirs()
            // Minimal genuine v8 shape: no description column. No public fetch needed to migrate.
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                old.execSQL("CREATE TABLE archive_entry (source TEXT, kind TEXT, source_id TEXT, title TEXT)")
                old.execSQL("INSERT INTO archive_entry VALUES ('fixture','PROGRAMME','7','Istniejąca')")
                old.version = 8
            }
            ArchiveDatabase(context, name).use { helper ->
                val db = helper.readableDatabase
                assertEquals(9, db.version)
                db.rawQuery("SELECT title, description FROM archive_entry WHERE source_id='7'", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("Istniejąca", it.getString(0))
                    assertTrue(it.isNull(1))
                }
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun observationalSyncEnrichesKnownProgrammeTitlesFromTheirFirstPages() = runBlocking {
        val name = "observational-covers-${UUID.randomUUID()}.db"
        val historical = path("trojka", 9101)
        val listed = path("trojka", 42)
        val station = PublicStationDirectory("trojka", "Trójka", listOf(historical), mapOf(9101 to "Wiernik"))
        val images = mapOf(9101 to "https://static.prsa.pl/00000000-0000-4000-8000-000000000001.file",
            42 to "https://static.prsa.pl/00000000-0000-4000-8000-000000000002.file")
        val calls = mutableListOf<String>()
        var publishCovers = true
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url, _ ->
            calls += url
            if (url == station.path) document(url,
                """{"station":"trojka","data":[{"categoryId":42,"name":"Listed","hosts":[{"name":"Jan","surname":"Test"}]}]}""",
                """<a href="$listed">Listed</a>""")
            else {
                val id = when (url) { historical -> 9101; listed -> 42; else -> error("Unexpected request: $url") }
                val image = if (publishCovers) """"image":"${images.getValue(id)}",""" else ""
                document(url, """{${image}"antenna":"trojka","categoryId":$id,"total":1,"showName":"Programme $id","showEpisodes":[{"articleId":1,"title":"Episode","sounds":[]}]}""")
            }
        }, listOf(station), clock)
        try {
            ArchiveRepository(context, name, clock).use { repo ->
                suspend fun programme(id: Int) = repo.entry(EntryKey(EntryKind.PROGRAMME,
                    ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:$id"))) as Programme
                assertNull(repo.synchronize(source, RefreshMode.OBSERVATIONAL, maxPages = 1).failure)
                assertEquals(listOf(station.path), calls)
                assertEquals("Wiernik", programme(9101).title)
                assertEquals(listOf("Jan Test"), programme(42).presenters)
                assertTrue(images.keys.all { programme(it).provenance?.artworkRef == null })

                // Exercise the public fetch cursor via synchronize, not the separate planner API.
                for (restart in listOf(false, true)) {
                    publishCovers = !restart // a later refresh without cover metadata must not erase it
                    assertNull(repo.synchronize(source, RefreshMode.OBSERVATIONAL, restart = restart).failure)
                    for ((id, image) in images) {
                        val row = programme(id)
                        assertEquals(requireNotNull(PublicArtwork.reference(image)), row.provenance?.artworkRef)
                        assertEquals(1L, repo.programmeEpisodeCount(row.id))
                    }
                    assertEquals(listOf("Jan Test"), programme(42).presenters)
                }
                assertEquals(listOf(station.path, historical, listed, station.path, historical, listed), calls)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun upgradesExistingProgrammeArtworkWithoutDuplicatingEpisodesOrRefetchingTail() = runBlocking {
        val name = "artwork-upgrade-${UUID.randomUUID()}.db"
        val station = PublicStationDirectory("trojka", "Trójka")
        val programme = path("trojka", 9101)
        val image = "https://static.prsa.pl/00000000-0000-4000-8000-000000000002.file?format=700"
        val reference = PublicArtwork.reference(image)
        var published = false
        val calls = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url, _ ->
            calls += url
            if (url == station.path) document(url,
                """{"station":"trojka","data":[{"categoryId":9101,"name":"Wiernik"}]}""",
                """<a href="$programme">Wiernik</a>""")
            else {
                val rows = (if (url.endsWith("?page=2")) 11..12 else 1..10).joinToString(",") { n ->
                    """{"articleId":$n,"title":"Episode $n","sounds":[]}"""
                }
                val html = if (published && url == programme) """<img alt="Wiernik" src="$image">""" else ""
                document(url, """{"antenna":"trojka","categoryId":9101,"total":12,"showName":"Wiernik","showEpisodes":[$rows]}""", html)
            }
        }, listOf(station), clock)
        val key = EntryKey(EntryKind.PROGRAMME, ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:9101"))
        try {
            ArchiveRepository(context, name, clock).use { repo ->
                source.prepareDirectories(repo)
                source.refreshDirectory(repo, newAttempt = false)
                repeat(2) { source.refreshEpisodes(repo) }
                assertEquals(12L, repo.programmeEpisodeCount(key.id))
                assertNull(repo.entry(key)?.provenance?.artworkRef)
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.version = 7
            }
            published = true
            calls.clear()
            ArchiveRepository(context, name, clock).use { repo ->
                source.prepareDirectories(repo)
                source.refreshDirectory(repo, newAttempt = false)
                assertEquals(12L, repo.programmeEpisodeCount(key.id))
                assertTrue(source.hasEpisodeWork(repo))
                source.refreshEpisodes(repo)
                assertFalse(source.hasEpisodeWork(repo))
                assertEquals(listOf(station.path, programme), calls)
                assertEquals(reference, repo.entry(key)?.provenance?.artworkRef)
                val browser = pl.prplus.archive.ui.LocalArchiveBrowserData(repo, source)
                val rows = browser.rows(EntryKind.EPISODE, key, 20, 0)
                assertEquals(12, rows.size)
                assertTrue(rows.all { it.artworkRef == reference && it.entry.provenance?.artworkRef == null })
                source.prepareDirectories(repo)
                source.refreshDirectory(repo, newAttempt = false)
                assertEquals(reference, repo.entry(key)?.provenance?.artworkRef)
                assertFalse(source.hasEpisodeWork(repo))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun knownWiernikIsSearchableBeforeAnyEpisodeRequestEvenWhenMissingFromDirectory() = runBlocking {
        val name = "known-supplement-${UUID.randomUUID()}.db"
        val historical = "/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101"
        val station = PublicStationDirectory("trojka", "Trójka", listOf(historical),
            mapOf(9101 to "Rocka klasyka według Wiernika"))
        val calls = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url, _ ->
            calls += url
            if (url == station.path) document(url,
                """{"station":"trojka","data":[{"categoryId":7,"name":"Other"}]}""",
                """<a href="/trojka/audycje/other,7">Other</a>""")
            else document(url, """{"antenna":"trojka","categoryId":9101,"total":0,"showName":"Rocka klasyka według Wiernika","showEpisodes":[]}""")
        }, listOf(station), clock)
        try {
            ArchiveRepository(context, name, clock).use { repo ->
                source.prepareDirectories(repo)
                val observation = source.refreshDirectory(repo, newAttempt = false)
                assertEquals(0, observation.remaining)
                assertEquals(2, observation.refreshedProgrammes)
                assertEquals(0, observation.supplementalPending)
                assertEquals(listOf(station.path), calls)
                assertEquals(0L, observation.index.counts.episodes)
                assertTrue(repo.search("Rocka klasyka wg Wiernika").any { it.id.sourceKey == "trojka:9101" })
                source.refreshEpisodes(repo)
                assertEquals(listOf(station.path, historical), calls)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun directoryPhaseDoesNotSpendEpisodeWorkAndAccountsForArchivedSupplements() = runBlocking {
        val name = "directory-stage-${UUID.randomUUID()}.db"
        val supplemental = path("trojka",7100)
        val sitesWithArchive = sites.map { if (it.id == "trojka") it.copy(historicalLinks=listOf(supplemental)) else it }
        val calls = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            calls += url
            when (url) {
                "/chopin/audycje" -> "<html>not a directory payload</html>"
                supplemental -> document(url,"""{"antenna":"trojka","categoryId":7100,"total":0,"showName":"Historical","showEpisodes":[]}""")
                else -> catalogue(url)
            }
        },sitesWithArchive,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                source.prepareDirectories(repo)
                repeat(sites.size - 1) { source.refreshDirectory(repo,newAttempt=false) }
            }
            ArchiveRepository(context,name,clock).use { repo ->
                val finished=source.refreshDirectory(repo,newAttempt=false)
                assertEquals(0,finished.remaining)
                assertEquals(sites.size-1,finished.refreshedStations)
                assertEquals(5,finished.refreshedProgrammes)
                assertEquals(1,finished.supplementalPending)
                assertEquals(1,finished.directoryGaps)
                assertEquals(1,finished.index.inventory?.supplementalPending)
                assertEquals(sites.map { it.path }.sorted(),calls)
                assertTrue(source.hasEpisodeWork(repo))
                repeat(6) { source.refreshEpisodes(repo) }
                assertEquals(0,source.catalogueStatus(repo).inventory?.supplementalPending)
                assertEquals(1,source.catalogueStatus(repo).inventory?.gaps)
                assertTrue(calls.drop(sites.size).all { it !in sites.map { site -> site.path } && '?' !in it })
                assertTrue(calls.contains(supplemental))
                // A directory attempt starts again, but the first-page episode receipts do not.
                source.prepareDirectories(repo)
                repeat(sites.size) { source.refreshDirectory(repo,newAttempt=false) }
                source.refreshEpisodes(repo)
                assertTrue(calls.last().endsWith("?page=2"))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun episodeGapRecoveryDoesNotResetSuccessfulPagesOrTheIndependentDirectoryGap() = runBlocking {
        val name = "episode-gap-recovery-${UUID.randomUUID()}.db"
        val calls = mutableListOf<String>()
        val targetPath = "${path("dwojka",755)}?page=2"
        var episodeFails = true
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            calls += url
            when {
                url == "/chopin/audycje" || (url == targetPath && episodeFails) -> "<html>malformed publisher markup</html>"
                else -> catalogue(url)
            }
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                source.prepareDirectories(repo)
                repeat(sites.size) { source.refreshDirectory(repo,newAttempt=false) }
                repeat(100) { if (source.hasEpisodeWork(repo)) source.refreshEpisodes(repo) }
                assertEquals(2,source.catalogueStatus(repo).inventory?.gaps)
                val priorRequests = calls.size
                episodeFails = false
                source.prepareDirectories(repo,gapsOnly=true)
                val retryDirectory = source.refreshDirectory(repo,newAttempt=false)
                assertEquals(1,retryDirectory.directoryGaps)
                source.prepareEpisodeGaps(repo)
                assertTrue(source.hasEpisodeWork(repo))
                repeat(2) { assertEquals(1,source.refreshEpisodes(repo).inventory?.gaps) }
                assertEquals(listOf("/chopin/audycje",path("dwojka",755),targetPath),calls.drop(priorRequests))
                assertEquals(22L,repo.programmeEpisodeCount(ArchiveId(source.namespace,"dwojka:755")))
                assertFalse(source.hasEpisodeWork(repo))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun structuralTailGapRetiresOldOffsetAfterOneAffectedFirstPageShowsShrink() = runBlocking {
        val name = "episode-gap-shrink-${UUID.randomUUID()}.db"
        val calls = mutableListOf<String>()
        val programme = path("dwojka",755)
        var listingSize = 13
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            calls += url
            when {
                url == "/chopin/audycje" || url == "$programme?page=2" -> "<html>missing listing</html>"
                url == programme -> catalogue(url,listingSize)
                else -> catalogue(url)
            }
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                source.prepareDirectories(repo)
                repeat(sites.size) { source.refreshDirectory(repo,newAttempt=false) }
                repeat(100) { if (source.hasEpisodeWork(repo)) source.refreshEpisodes(repo) }
                assertEquals(2,source.catalogueStatus(repo).inventory?.gaps)
                val prior = calls.size
                listingSize = 10
                source.prepareDirectories(repo,gapsOnly=true)
                source.refreshDirectory(repo,newAttempt=false)
                source.prepareEpisodeGaps(repo)
                source.refreshEpisodes(repo)
                assertEquals(listOf("/chopin/audycje",programme),calls.drop(prior))
                assertFalse(source.hasEpisodeWork(repo))
                assertEquals(1,source.catalogueStatus(repo).inventory?.gaps)
                val link=checkNotNull(source.previewLink("https://www.polskieradio.pl$programme"))
                val status=source.programmeStatus(repo,link)
                assertEquals(1,status.inventory?.expectedPages)
                assertEquals(10,status.inventory?.reportedArticles)
                assertEquals(10L,repo.programmeEpisodeCount(ArchiveId(source.namespace,"dwojka:755")))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun structuralGapConfirmsMigratedFirstPageBeforeRevisitingItsObsoleteTail() = runBlocking {
        val name = "episode-gap-v4-shrink-${UUID.randomUUID()}.db"
        val programme = path("dwojka",755)
        val configured = sites.filter { it.id == "dwojka" }
        val before = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            catalogue(url,13)
        },configured,clock)
        val link = checkNotNull(before.previewLink("https://www.polskieradio.pl$programme"))
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                repo.synchronize(before.linkSource(link),RefreshMode.OBSERVATIONAL,maxPages=1)
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                for (table in listOf("public_directory_listing","public_seen","public_repair","public_page","public_lane")) {
                    db.execSQL("DROP TABLE $table")
                }
                db.version=4
            }
            val calls = mutableListOf<String>()
            val after = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
                calls += url
                if (url == "$programme?page=2") "<html>obsolete offset</html>" else catalogue(url,10)
            },configured,clock)
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(1,after.programmeStatus(repo,link).inventory?.legacyPages)
                after.refreshEpisodes(repo)
                assertEquals(listOf("$programme?page=2"),calls)
                assertEquals(1,after.programmeStatus(repo,link).inventory?.gaps)
                after.prepareEpisodeGaps(repo)
                after.refreshEpisodes(repo)
                // The explicit structural retry consults the migrated anchor first and
                // sees that requesting the old offset again would be pointless.
                assertEquals(listOf("$programme?page=2",programme),calls)
                assertEquals(0,after.programmeStatus(repo,link).inventory?.legacyPages)
                assertFalse(after.hasEpisodeWork(repo))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun unboundMigratedAnchorRevalidatesAOnceVerifiedSiblingInStructuralRecovery() = runBlocking {
        for (bindAutomatically in listOf(false, true)) {
            checkUnboundMigratedAnchor(bindAutomatically, structuralGap = true)
        }
    }

    @Test fun normalMigrationCannotCertifyDisjointSameTotalOffsetsWithoutBindingTheAnchor() = runBlocking {
        checkUnboundMigratedAnchor(bindAutomatically = true, structuralGap = false)
    }

    private suspend fun checkUnboundMigratedAnchor(bindAutomatically: Boolean, structuralGap: Boolean) {
        val name = "episode-gap-v4-unbound-${UUID.randomUUID()}.db"
        val target = path("dwojka",755)
        val configured = sites.filter { it.id == "dwojka" }
        val callOrder = mutableListOf<String>()
        var replaced = false
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            callOrder += url
            if (url == "$target?page=3" && !replaced && structuralGap) "<html>missing third page</html>" else {
                val page = url.substringAfter("?page=","1").toInt()
                val start = (page-1)*10+1
                val rows = (start..minOf(start+9,23)).joinToString(",") {
                    val id = it + if (replaced) 100 else 0
                    """{"articleId":$id,"title":"episode $id"}"""
                }
                document(url,"""{"antenna":"dwojka","categoryId":755,"total":23,"showName":"Programme","showEpisodes":[$rows]}""")
            }
        },configured,clock)
        val link = checkNotNull(source.previewLink("https://www.polskieradio.pl$target"))
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                repo.synchronize(source.linkSource(link),RefreshMode.OBSERVATIONAL,maxPages=1)
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
                for (table in listOf("public_directory_listing","public_seen","public_repair","public_page","public_lane")) {
                    db.execSQL("DROP TABLE $table")
                }
                db.version=4
            }
            callOrder.clear()
            ArchiveRepository(context,name,clock).use { repo ->
                repeat(2) { source.refreshEpisodes(repo) }
                assertEquals(listOf("$target?page=2","$target?page=3"),callOrder)
                val previous = source.programmeStatus(repo,link)
                assertEquals(1,previous.inventory?.legacyPages)
                assertEquals(if (structuralGap) 1 else 2,previous.inventory?.observedPages)
                assertEquals(if (structuralGap) 1 else 0,previous.inventory?.gaps)
                replaced = true
                if (bindAutomatically) {
                    source.refreshEpisodes(repo) // A legacy prefix is selected after pending tails.
                    assertEquals(listOf("$target?page=2","$target?page=3",target),callOrder)
                    assertEquals(0,source.programmeStatus(repo,link).inventory?.legacyPages)
                    assertTrue(source.hasEpisodeWork(repo))
                }
                source.prepareEpisodeGaps(repo)
                repeat(if (bindAutomatically) 2 else 3) { source.refreshEpisodes(repo) }
                assertEquals(listOf("$target?page=2","$target?page=3",target,"$target?page=2","$target?page=3"),callOrder)
                assertFalse(source.hasEpisodeWork(repo))
                assertEquals(3,source.programmeStatus(repo,link).inventory?.observedPages)
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:111"))))
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:11"))))
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun changedFirstPageMembershipReconcilesTheSameTotalOnlyInItsOwnLane() = runBlocking {
        val name = "episode-gap-disjoint-offsets-${UUID.randomUUID()}.db"
        val target = path("dwojka",755)
        val calls = mutableListOf<String>()
        var changed = false
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            calls += url
            when {
                url == "/chopin/audycje" || (url == "$target?page=3" && !changed) -> "<html>unresolved</html>"
                url == target || url.startsWith("$target?page=") -> {
                    val page = url.substringAfter("?page=","1").toInt()
                    val start = (page-1)*10+1
                    val rows = (start..minOf(start+9,23)).joinToString(",") {
                        val id = it + if (changed) 100 else 0
                        """{"articleId":$id,"title":"episode $id"}"""
                    }
                    document(url,"""{"antenna":"dwojka","categoryId":755,"total":23,"showName":"Programme","showEpisodes":[$rows]}""")
                }
                else -> catalogue(url)
            }
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                source.prepareDirectories(repo)
                repeat(sites.size) { source.refreshDirectory(repo,newAttempt=false) }
                repeat(100) { if (source.hasEpisodeWork(repo)) source.refreshEpisodes(repo) }
                assertEquals(20L,repo.programmeEpisodeCount(ArchiveId(source.namespace,"dwojka:755")))
                assertEquals(2,source.catalogueStatus(repo).inventory?.gaps)
                val prior = calls.size
                changed = true
                source.prepareEpisodeGaps(repo)
                repeat(4) { if (source.hasEpisodeWork(repo)) source.refreshEpisodes(repo) }
                assertEquals(listOf(target,"$target?page=2","$target?page=3"),calls.drop(prior))
                assertFalse(source.hasEpisodeWork(repo))
                assertEquals(1,source.catalogueStatus(repo).inventory?.gaps)
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:111"))))
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:11"))))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun backoffAndAuthorizationApplyBeforeEpisodePartitionCanRequestAnything() = runBlocking {
        for (reason in listOf(SourceFailure.RATE_LIMITED,SourceFailure.TEMPORARILY_UNAVAILABLE,SourceFailure.NOT_AUTHORIZED)) {
            val name = "directory-stop-${UUID.randomUUID()}.db"
            val calls=mutableListOf<String>()
            val deadline=clock.instant().plusSeconds(60).takeUnless { reason==SourceFailure.NOT_AUTHORIZED }
            val source=PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
                calls+=url; throw PublicCatalogueRejection(reason,deadline)
            },sites,clock)
            try {
                ArchiveRepository(context,name,clock).use { repo ->
                    source.prepareDirectories(repo)
                    val result=source.refreshDirectory(repo,false)
                    assertEquals(reason,result.index.failure)
                    assertEquals(deadline,result.index.retryNotBefore)
                    assertTrue(result.remaining>0)
                    assertFalse(source.hasEpisodeWork(repo))
                    source.refreshEpisodes(repo)
                    assertEquals(listOf(sites.map { it.path }.min()),calls)
                }
            } finally { context.deleteDatabase(name) }
        }
        Unit
    }

    @Test fun breadthSelectedDurableGapAndReconciliation() = runBlocking {
        val name = "public-ledger-${UUID.randomUUID()}.db"
        val calls = mutableListOf<String>()
        val bad = path("trojka",9101) + "?page=2"
        var fail = true
        var dreadTotal = 91
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { url,_ ->
            calls += url
            if (url == bad && fail) throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA,localListingFailure=true)
            catalogue(url,dreadTotal.takeIf { ",11445" in url })
        },sites,clock)
        val selected = source.previewLink("https://www.polskieradio.pl"+path("dwojka",755))!!
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(0, source.catalogueStatus(repo).inventory!!.observedPages)
                source.refresh(repo,4)
                assertEquals(sites.map { it.path }.toSet(), calls.toSet())
                assertEquals(6,source.catalogueStatus(repo).inventory!!.programmes)
                assertEquals(0L,source.catalogueStatus(repo).counts.episodes)
                assertNotNull(source.programmeStatus(repo,selected).checkpoint)
                assertEquals(4,calls.size)
                val first = source.refreshProgramme(repo,selected,false)
                assertEquals(path("dwojka",755),calls.last())
                assertEquals(10L,first.status.counts.episodes)
            }
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(1,source.programmeStatus(repo,selected).inventory!!.observedPages)
                repeat(3) { source.refresh(repo,1) }
                val state = source.refresh(repo,40)
                if (state.checkpoint != null) source.refresh(repo,40)
                var status = source.catalogueStatus(repo)
                assertNull(status.checkpoint)
                assertEquals(1,status.inventory!!.gaps)
                assertEquals(437L,status.counts.episodes) // all reachable articles, excluding ten on failed Wiernik p2
                assertEquals(SourceFailure.INVALID_METADATA,status.failure)
                assertTrue(calls.indexOf(path("trojka",11445)) < calls.indexOf(bad))
                assertTrue(calls.indexOf(path("jedynka",15)) < calls.indexOf(bad))
                assertTrue(calls.contains(path("trojka",9101)+"?page=32"))
                assertTrue(calls.contains(path("trojka",11445)+"?page=10"))
                fail = false
                val before = calls.size
                status = source.refresh(repo,2,restart=true)
                assertEquals(listOf(path("trojka",9101),bad),calls.drop(before))
                assertEquals(0,status.inventory!!.gaps)
                assertEquals(447L,status.counts.episodes)
                assertEquals(447,status.inventory!!.references)
                assertEquals(6,status.inventory!!.completed)
                // Real listings are mutable. Shrinking totals retire tickets, never archive rows.
                dreadTotal=8
                val dread = source.previewLink("https://www.polskieradio.pl"+path("trojka",11445))!!
                val shrunk = source.refreshProgramme(repo,dread,true).status
                assertEquals(8,shrunk.inventory!!.reportedArticles)
                assertEquals(1,shrunk.inventory!!.expectedPages)
                assertEquals(91L,repo.programmeEpisodeCount(dread.programme.programmeId(dread.station)))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun renamedAdmittedRouteSupersedesOldImportAndFailedAliasTerminates() = runBlocking {
        val name = "public-alias-${UUID.randomUUID()}.db"
        val old = path("dwojka",755)
        val fresh = old.replace("programme,", "nowa,")
        var renamed = false
        val calls = mutableListOf<String>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
            calls += p
            if (renamed && p==old) throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA,localListingFailure=true)
            when {
                renamed && p=="/dwojka/audycje" -> catalogue(p).replace(old,fresh)
                p.startsWith(fresh) -> {
                    val page=p.substringAfter("?page=","1").toInt()
                    val rows=((page-1)*10+201..minOf(page*10+200,222)).joinToString(",") {
                        """{"articleId":$it,"title":"changed $it"}"""
                    }
                    document(p,"""{"antenna":"dwojka","categoryId":755,"total":22,"showName":"New","showEpisodes":[$rows]}""")
                }
                else -> catalogue(p)
            }
        },sites,clock)
        try {
            val previous=source.previewLink("https://www.polskieradio.pl"+old)!!
            val updated=source.previewLink("https://www.polskieradio.pl"+fresh)!!
            ArchiveRepository(context,name,clock).use { repo ->
                assertNull(source.importLink(repo,"https://www.polskieradio.pl"+old,4).checkpoint)
                renamed=true
                source.refresh(repo,4)
                assertEquals(fresh,repo.publicProgrammePath(previous.programme.programmeId(previous.station)))
                val before=calls.size
                val gap=source.refreshProgramme(repo,previous,false)
                assertEquals(SourceFailure.INVALID_METADATA,gap.status.failure)
                assertEquals(listOf(old),calls.drop(before))
                assertNull(source.refreshProgramme(repo,updated,false).status.failure)
                assertEquals(fresh,calls.last())
                assertNotNull(source.programmeStatus(repo,updated).checkpoint)
                source.importLink(repo,"https://www.polskieradio.pl"+fresh,4)
                assertTrue(calls.contains(fresh+"?page=3"))
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:222"))))
                assertEquals(44L,repo.programmeEpisodeCount(updated.programme.programmeId(updated.station)))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun failedFirstPageAfterRenameNeverBorrowsTheOriginalRoutesTailOrDenominator() = runBlocking {
        val name="public-unproven-tail-${UUID.randomUUID()}.db"
        val old=path("dwojka",755)
        val renamed=old.replace("programme,","renamed,")
        val calls=mutableListOf<String>()
        val source=PublicRadioArchive.withTransport(PublicCatalogueTransport { route,_ ->
            calls+=route
            when {
                route=="/dwojka/audycje" -> catalogue(route).replace(old,renamed)
                route.startsWith(renamed) -> throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA,localListingFailure=true)
                else -> catalogue(route)
            }
        },listOf(sites[1]),clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                source.importLink(repo,"https://www.polskieradio.pl"+old,4)
                assertEquals(22L,source.catalogueStatus(repo).counts.episodes)
                calls.clear()
                val status=source.refresh(repo,8)
                assertEquals(listOf("/dwojka/audycje",renamed),calls)
                val selected=source.programmeStatus(repo,source.previewLink("https://www.polskieradio.pl"+renamed)!!)
                assertEquals(1,selected.inventory!!.expectedPages)
                assertNull(selected.inventory!!.reportedArticles)
                assertEquals(1,status.inventory!!.gaps)
                assertEquals(22L,status.counts.episodes)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun changingOffsetsRevisitEarlierMissingArticlesAndBoundNeverStableSources() = runBlocking {
        val programme=path("dwojka",755)
        for (scenario in listOf("growth","constant_overlap","unstable")) {
            val name="public-mutation-${UUID.randomUUID()}.db"
            var calls=0
            val source=PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
                val page=p.substringAfter("?page=","1").toInt()
                val beforeMutation=calls++==0
                val total=if(scenario=="growth" && !beforeMutation) 21 else 20
                val start=when {
                    scenario=="unstable" -> 101 // distinct articles within a page, duplicated across the boundary
                    beforeMutation -> 101
                    else -> 100+(page-1)*10
                }
                val rows=(start until start+minOf(10,total-(page-1)*10)).joinToString(",") {
                    """{"articleId":$it,"title":"article $it"}"""
                }
                document(p,"""{"antenna":"dwojka","categoryId":755,"total":$total,"showName":"Programme","showEpisodes":[$rows]}""")
            },sites,clock)
            try {
                ArchiveRepository(context,name,clock).use { repo ->
                    val status=source.importLink(repo,"https://www.polskieradio.pl"+programme,40)
                    if(scenario=="unstable") {
                        assertEquals(SourceFailure.REVISION_CHANGED,status.failure)
                        assertTrue(status.inventory!!.gaps>0)
                        assertTrue("No busy loop",calls in 3..7)
                    } else {
                        assertNull(status.failure)
                        assertEquals(1,status.inventory!!.completed)
                        assertEquals(if(scenario=="growth")21L else 20L,status.counts.episodes)
                        assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:100"))))
                        assertTrue("Earlier page revisited",calls>=4)
                    }
                }
            } finally { context.deleteDatabase(name) }
        }
        Unit
    }

    @Test fun rateLimitAcrossProcessAndDirectRouteDoesNotSpendAnotherRequest() = runBlocking {
        val name = "public-quota-${UUID.randomUUID()}.db"
        val calls = mutableListOf<String>()
        val url = "https://www.polskieradio.pl"+path("dwojka",755)
        val until = clock.instant().plusSeconds(120)
        try {
            val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
                calls += p; throw PublicCatalogueRejection(SourceFailure.RATE_LIMITED,until)
            },sites,clock)
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(until,source.refresh(repo,1).retryNotBefore)
            }
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(until,source.catalogueStatus(repo).retryNotBefore)
                assertEquals(until,source.importLink(repo,url,restart=true).retryNotBefore)
                assertEquals(1,calls.size)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun temporaryFailureRotatesAfterHostWideCooldownIncludingSeparateEpisodeScope() = runBlocking {
        val name = "public-503-${UUID.randomUUID()}.db"
        val calls = mutableListOf<String>()
        val until = clock.instant().plusSeconds(120)
        val direct = "https://www.polskieradio.pl"+path("dwojka",755)+"/odcinek/detail,00000000-0000-4000-8000-000000000001"
        val outage = PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
            calls+=p; throw PublicCatalogueRejection(SourceFailure.TEMPORARILY_UNAVAILABLE,until)
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                assertEquals(until,outage.refresh(repo,1).retryNotBefore)
                assertEquals(until,outage.importLink(repo,direct).retryNotBefore)
                assertEquals(1,calls.size)
            }
            val recoveredClock=Clock.fixed(until.plusSeconds(1),ZoneOffset.UTC)
            val available=PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ -> calls+=p; catalogue(p) },sites,recoveredClock)
            ArchiveRepository(context,name,recoveredClock).use { repo ->
                assertEquals(1,available.catalogueStatus(repo).inventory!!.gaps)
                available.refresh(repo,1)
                assertNotEquals(calls.first(),calls.last())
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun verifiedDetailSurvivesSubsequentInconclusiveListingButAnotherArticleNeverSubstitutes() = runBlocking {
        val name = "public-detail-${UUID.randomUUID()}.db"
        val programme=path("dwojka",755)
        val uuid="00000000-0000-4000-8000-000000000001"
        val detail="$programme/odcinek/test,$uuid"
        var article=999
        var listingSounds="[]"
        val calls=mutableListOf<String>()
        val source=PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
            calls+=p
            if (p==detail) document(p,"""{"antenna":"dwojka","categoryId":755,"showTitle":"Programme","articleId":$article,"title":"Title","sounds":["http://static.prsa.pl/$uuid.mp3"]}""")
            else document(p,"""{"antenna":"dwojka","categoryId":755,"total":1,"showName":"Programme","showEpisodes":[{"articleId":1,"title":"Title","sounds":$listingSounds}]}""",
                """<a href="$detail"><h4>Title</h4></a>""")
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                val link=source.previewLink("https://www.polskieradio.pl"+programme)!!
                source.refreshProgramme(repo,link,false)
                val key=EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:1"))
                val original=repo.entry(key) as Episode
                assertNull(PublicRadioArchive.resolveMp3(original))
                assertEquals(detail,original.provenance?.catalogueRef)
                val mismatch=source.refreshEpisode(repo,original)!!
                assertEquals(SourceFailure.INVALID_METADATA,mismatch.status.failure)
                assertNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(source.namespace,"dwojka:755:999"))))
                article=1
                assertNull(source.refreshEpisode(repo,original)!!.status.failure)
                source.refreshProgramme(repo,link,true)
                assertNotNull(PublicRadioArchive.resolveMp3(repo.entry(key) as Episode))
                assertEquals(listOf(programme,detail,detail,programme),calls)
                // The same card still exists, but two distinct permitted current recordings
                // have no verified selection semantics. The old detail must no longer Play.
                listingSounds="""["https://static.prsa.pl/$uuid.mp3","https://static.prsa.pl/00000000-0000-4000-8000-000000000002.mp3"]"""
                source.refreshProgramme(repo,link,true)
                val ambiguous=repo.entry(key) as Episode
                assertEquals(ArchiveMedia.Unavailable(Unavailability.AMBIGUOUS_RECORDINGS),ambiguous.media)
                assertNull(PublicRadioArchive.resolveMp3(ambiguous))
                assertEquals(1,source.programmeStatus(repo,link).inventory!!.unsupported)
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun invalidDuplicateArticleRollsBackAndQuarantinesOnlyThatPage() = runBlocking {
        val name = "public-duplicate-${UUID.randomUUID()}.db"
        val bad=path("trojka",8685)
        val source=PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
            if(p==bad) document(p,"""{"antenna":"trojka","categoryId":8685,"total":2,"showName":"Bad","showEpisodes":[{"articleId":1,"title":"a"},{"articleId":1,"title":"b"}]}""")
            else catalogue(p)
        },sites,clock)
        try {
            ArchiveRepository(context,name,clock).use { repo ->
                repeat(3) { source.refresh(repo,40) }
                val state=source.catalogueStatus(repo)
                assertEquals(1,state.inventory!!.gaps)
                assertEquals(0L,repo.programmeEpisodeCount(ArchiveId(source.namespace,"trojka:8685")))
                assertEquals(312L,repo.programmeEpisodeCount(ArchiveId(source.namespace,"trojka:9101")))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }

    @Test fun migratesV4ConfirmedProgrammeCheckpointWithoutNetwork() = runBlocking {
        val name = "public-v4-${UUID.randomUUID()}.db"
        try {
            val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ -> catalogue(p) },sites,clock)
            val link = source.previewLink("https://www.polskieradio.pl"+path("trojka",9101))!!
            ArchiveRepository(context,name,clock).use { repo ->
                // The legacy adapter records the same schema-v4 direct cursor as an installed APK.
                repo.synchronize(source.linkSource(link),RefreshMode.OBSERVATIONAL,maxPages=3)
            }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path,null,SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("DROP TABLE public_page"); it.execSQL("DROP TABLE public_lane"); it.version=4
            }
            val calls = mutableListOf<String>()
            val upgraded = PublicRadioArchive.withTransport(PublicCatalogueTransport { p,_ ->
                calls+=p
                // The publisher already inserted a newest item and dropped an oldest item
                // without changing this programme's total while the v4 APK was stopped.
                val page=p.substringAfter("?page=","1").toInt()
                val ids=((page-1)*10 until minOf(page*10,312)).map { if(it==0) 900 else it }
                val rows=ids.joinToString(",") { """{"articleId":$it,"title":"entry $it"}""" }
                document(p,"""{"antenna":"trojka","categoryId":9101,"total":312,"showName":"Programme","showEpisodes":[$rows]}""")
            },sites,clock)
            ArchiveRepository(context,name,clock).use { repo ->
                val restored = upgraded.programmeStatus(repo,link)
                assertEquals(3L,restored.committedPages)
                assertEquals(30L,restored.counts.episodes)
                assertTrue(calls.isEmpty())
                upgraded.refreshProgramme(repo,link,false)
                assertEquals(listOf(link.programme.path+"?page=4"),calls)
                var finished=upgraded.importLink(repo,"https://www.polskieradio.pl"+link.programme.path,40)
                // Binding an unproven migrated anchor may reopen its observed siblings.
                // A second bounded call continues the same attempt, not a full reset.
                if (finished.checkpoint != null) finished=upgraded.importLink(repo,"https://www.polskieradio.pl"+link.programme.path,40)
                assertEquals(1,finished.inventory!!.completed)
                assertEquals(0,finished.inventory!!.legacyPages)
                assertTrue(calls.contains(link.programme.path))
                assertNotNull(repo.entry(EntryKey(EntryKind.EPISODE,ArchiveId(upgraded.namespace,"trojka:9101:900"))))
            }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
