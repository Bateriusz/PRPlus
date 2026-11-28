package pl.prplus.archive.artwork

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveCounts
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveProvenance
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.ArtworkFinding
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.ProgrammeArtwork
import pl.prplus.archive.catalog.PublicCatalogueRejection
import pl.prplus.archive.catalog.PublicCatalogueTransport
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationDirectory
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.library.ListeningProgress
import pl.prplus.archive.library.PersonalLibraries
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ArtworkRepositoryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val namespace = PublicRadioArchive.NAMESPACE
    private val station = Station(ArchiveId(namespace, "trojka"), "Trójka")
    private val one = programme(801, "Wieczorne studio")
    private val two = programme(802, "Rozmowy bez dekoracji")
    private val episode = Episode(ArchiveId(namespace, "trojka:801:1"), one.id, "Dwa ślady",
        media = ArchiveMedia.Reference("mp3:11111111-aaaa-4aaa-8aaa-111111111111"))
    private val original = "51454000-0000-4000-8000-000000000001"
    private val changed = "51454000-0000-4000-8000-000000000002"

    @Test fun v4MigrationAndResumableBackfillLeaveEpisodePagesSearchAndPersonalLibraryIntact() = runBlocking {
        val name = "artwork-migration-${UUID.randomUUID()}.db"
        val personal = PersonalLibraries.openFile(context, "$name-personal")
        try {
            personal.toggleFavourite(one)
            val lease = personal.startListening(episode.id, episode.title)
            personal.record(lease, ListeningProgress(4_000, 14_000, false))
            personal.endListening(lease)
            assertEquals(4_000L, personal.history(episode.id)?.positionMs)
            ArchiveRepository(context, name).use { repo -> seed(repo) }
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("DROP TABLE archive_programme_artwork")
                it.execSQL("DROP TABLE archive_artwork_scan")
                it.execSQL("INSERT INTO archive_programme_import VALUES (?, ?, ?)", arrayOf(namespace.value, one.id.sourceKey, one.path()))
                it.execSQL("INSERT INTO archive_sync VALUES (?,1,'OBSERVATIONAL','r1','next-page',4,NULL,NULL,NULL,NULL,0,NULL)",
                    arrayOf("${namespace.value}\u001fprogramme:legacy"))
                it.version = 4
            }
            val calls = mutableListOf<String>()
            val reached = CompletableDeferred<Unit>()
            var hold = true
            var version = original
            val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
                calls += path
                when (path) {
                    one.path() -> programmeHtml(one, version)
                    two.path() -> {
                        if (hold) {
                            reached.complete(Unit)
                            CompletableDeferred<Unit>().await()
                        }
                        programmeHtml(two, null)
                    }
                    else -> error("Backfill contacted a directory/episode/unverified route")
                }
            }, listOf(PublicStationDirectory("trojka", "Trójka")))
            ArchiveRepository(context, name).use { repo ->
                assertNull("Legacy opaque artwork ref does not resolve", repo.artwork(one.id))
                assertEquals(listOf(episode), repo.entries(namespace, EntryKind.EPISODE, one.key))
                assertEquals(one.path(), repo.programmeImportPath(one.id))
                assertEquals("next-page", repo.observationStatus(namespace, "programme:legacy").checkpoint)
                val first = source.refreshArtwork(repo, restart = false, maxProgrammes = 1)
                assertEquals(1, first.checked)
                assertFalse(first.complete)
                assertEquals(original, repo.artwork(one.id)?.publisherImageId)
                val job = async { source.refreshArtwork(repo, restart = false) }
                withTimeout(4_000) { reached.await() }
                job.cancelAndJoin()
                assertEquals(first, repo.artworkScan(namespace))
                assertNull(repo.artwork(two.id))
            }
            hold = false
            ArchiveRepository(context, name).use { reopened ->
                val completed = source.refreshArtwork(reopened, restart = false)
                assertEquals(2, completed.checked)
                assertTrue(completed.complete)
                assertEquals(1, completed.located)
                assertEquals(1, completed.missing)
                assertEquals(listOf(one.path(), two.path(), two.path()), calls)
                assertEquals(ArtworkFinding.MISSING, reopened.artwork(two.id)?.finding)
                assertEquals(listOf(episode.key), reopened.search("dwa slady").map { it.key })
                assertEquals(ArchiveCounts(1, 2, 1), reopened.status(namespace).counts)
                assertEquals("next-page", reopened.observationStatus(namespace, "programme:legacy").checkpoint)
                assertTrue(personal.favourite(one.id))
                assertEquals(4_000L, personal.history(episode.id)?.positionMs)
                version = changed
                assertTrue(source.refreshArtwork(reopened, restart = true).complete)
                assertEquals(changed, reopened.artwork(one.id)?.publisherImageId)
            }
        } finally {
            personal.close()
            context.deleteDatabase("$name-personal")
            context.deleteDatabase(name)
        }
    }

    @Test fun malformedAcceptedDocumentSkipsWithoutErasingKnownArtButTransportDenialPauses() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            seed(repo)
            val prior = ProgrammeArtwork(one.id, one.path(), ArtworkFinding.LOCATED, original)
            val observation = object : ArchiveSource {
                override val namespace = this@ArtworkRepositoryTest.namespace
                override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page("old-picture", emptyList(), null, artwork = prior)
            }
            assertNull(repo.synchronize(observation, RefreshMode.OBSERVATIONAL).failure)
            val calls = mutableListOf<String>()
            var denied = true
            val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
                calls += path
                when (path) {
                    one.path() -> {
                        if (denied) throw PublicCatalogueRejection(SourceFailure.NOT_AUTHORIZED)
                        "<html><body>Programme HTML without the required catalogue packet</body></html>"
                    }
                    two.path() -> programmeHtml(two, changed)
                    else -> error("Unexpected route")
                }
            }, listOf(PublicStationDirectory("trojka", "Trójka")))
            val paused = source.refreshArtwork(repo, restart = false)
            assertEquals(SourceFailure.NOT_AUTHORIZED, paused.failure)
            assertEquals(0, paused.checked)
            assertNull(paused.after)
            denied = false
            val completed = source.refreshArtwork(repo, restart = false)
            assertTrue(completed.complete)
            assertEquals(2, completed.checked)
            assertEquals(1, completed.rejected)
            assertEquals(1, completed.located)
            assertEquals(prior, repo.artwork(one.id))
            assertEquals(changed, repo.artwork(two.id)?.publisherImageId)
            assertEquals(listOf(one.path(), one.path(), two.path()), calls)
        }
    }

    @Test fun laterDirectoryAndRejectedObservationDoNotEraseLastKnownArtwork() = runBlocking {
        ArchiveRepository(context, null).use { repo ->
            seed(repo)
            suspend fun observe(art: ProgrammeArtwork?, rows: List<Programme> = emptyList()) {
                val source = object : ArchiveSource {
                    override val namespace = this@ArtworkRepositoryTest.namespace
                    override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page("observed", rows, null, artwork = art)
                }
                assertNull(repo.synchronize(source, RefreshMode.OBSERVATIONAL).failure)
            }
            observe(ProgrammeArtwork(one.id, one.path(), ArtworkFinding.LOCATED, original))
            observe(null, listOf(one.copy(presenters = listOf("Nowy gospodarz"))))
            observe(ProgrammeArtwork(one.id, one.path(), ArtworkFinding.REJECTED))
            assertEquals(original, repo.artwork(one.id)?.publisherImageId)
            observe(ProgrammeArtwork(one.id, one.path(), ArtworkFinding.MISSING))
            assertEquals(ArtworkFinding.MISSING, repo.artwork(one.id)?.finding)
            assertNull(repo.artwork(one.id)?.publisherImageId)
        }
    }

    private suspend fun seed(repo: ArchiveRepository) {
        val seed = object : ArchiveSource {
            override val namespace = this@ArtworkRepositoryTest.namespace
            override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page(
                "v4", listOf(station, one, two, episode), null, ArchiveCounts(1, 2, 1),
            )
        }
        assertNull(repo.synchronize(seed).failure)
    }

    private fun programme(id: Int, title: String): Programme = Programme(
        ArchiveId(namespace, "trojka:$id"), station.id, title, provenance = ArchiveProvenance("/trojka/audycje/studio,$id", "opaque:legacy"),
    )
    private fun Programme.path() = requireNotNull(provenance?.catalogueRef)

    private fun programmeHtml(programme: Programme, id: String?): String {
        val path = programme.path()
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val records = "0:{\"urlParts\":[$parts]}\n1:{\"antenna\":\"trojka\",\"categoryId\":${path.substringAfterLast(',')}," +
            "\"total\":0,\"showName\":${JsonPrimitive(programme.title)},\"showEpisodes\":[]}\n"
        val image = id?.let { """<img alt="${programme.title}" src="https://static.prsa.pl/images/$it.file?format=700">""" }.orEmpty()
        return """<html><head><link rel="canonical" href="https://www.polskieradio.pl$path"></head>
            <body><main><header data-programme-hero="true">$image</header></main>
            <script>self.__next_f.push([1,${JsonPrimitive(records)}])</script></body></html>"""
    }
}
