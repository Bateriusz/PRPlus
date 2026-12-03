package pl.prplus.archive.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.catalog.ArchiveEntry
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveProvenance
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationLogos
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.library.ListeningProgress
import pl.prplus.archive.library.PersonalLibraries
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PlaybackFixtureOwner
import pl.prplus.archive.playback.libraryNameForTest

/** Candidate-only regressions: the paired baseline screenshot journey is unchanged. */
@RunWith(AndroidJUnit4::class)
class Prp15ArtworkRegressionUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val station = Station(id("trojka"), "Trójka")
    private val markRef = requireNotNull(PublicStationLogos.reference(station.id))
    private val markUrl = requireNotNull(PublicStationLogos.url(markRef))

    @Test fun stationOnlyAndSharedProgrammeImagesNeverHideIdentifyingLabels() {
        val logoAsCover = requireNotNull(PublicArtwork.reference(markUrl))
        val small = ref(31, 320)
        val large = ref(31, 700)
        val logoOnly = programme("grid-logo", "A. Wyłącznie logo anteny", logoAsCover)
        val sharedA = programme("grid-shared-a", "B. Wieczorne rozmowy", small)
        val sharedB = programme("grid-shared-b", "C. Dźwięki na śniadanie", large)
        val loaded = mapOf(
            markUrl to bitmap(0xffad173c.toInt()),
            url(small) to bitmap(0xff22618c.toInt()),
            url(large) to bitmap(0xff22618c.toInt()),
        )
        val cache = ProgrammeArtworkCache { unexpected -> checkNotNull(loaded[unexpected]) }
        runBlocking {
            assertNotNull(cache.load(logoAsCover))
            assertNotNull(cache.load(small))
            assertNotNull(cache.load(large))
        }

        fixture(cache, station, logoOnly, sharedA, sharedB) { _, _ ->
            clickScrolled("station-chip:${station.id.sourceKey}")
            for (item in listOf(logoOnly, sharedA, sharedB)) {
                val tile = "row:${item.id.sourceKey}"
                scrollTo(tile)
                ui.onNode(hasTestTag("archive-cover-fallback-title") and hasText(item.title) and hasAnyAncestor(hasTestTag(tile)),
                    useUnmergedTree = true).assertIsDisplayed()
            }
            val logoTile = "row:${logoOnly.id.sourceKey}"
            scrollTo(logoTile)
            val badge = "archive-cover-station-mark:${station.id.sourceKey}"
            ui.onNode(hasTestTag(badge) and hasAnyAncestor(hasTestTag(logoTile)), useUnmergedTree = true).assertIsDisplayed()
            assertPublished("published-station-art:${station.id.sourceKey}", logoTile, badge)
            val stationLogoAsProgramme = hasTestTag("published-programme-art") and hasAnyAncestor(hasTestTag(logoTile))
            ui.onNode(stationLogoAsProgramme, useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test fun warmProgrammePixelsBackUnavailableEpisodeInResumeHistoryAndCompactRows() {
        val programmeRef = ref(32)
        val missingRef = ref(33)
        val programme = programme("fallback-programme", "Zapisana audycja", programmeRef)
        val episode = Episode(id("fallback-episode"), programme.id, "Odcinek bez własnej okładki", durationSeconds = 14,
            media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"), provenance = ArchiveProvenance(null, missingRef))
        val programmeRequests = AtomicInteger()
        val failedEpisodes = AtomicInteger()
        val cache = ProgrammeArtworkCache { requested ->
            when (requested) {
                url(programmeRef) -> bitmap(0xff35ad81.toInt()).also { programmeRequests.incrementAndGet() }
                url(missingRef) -> {
                    failedEpisodes.incrementAndGet()
                    null
                }
                markUrl -> bitmap(0xffad173c.toInt())
                else -> error("Unexpected artwork URL in isolated fallback fixture")
            }
        }
        runBlocking { assertNotNull(cache.load(programmeRef)) }
        fixture(cache, station, programme, episode, setup = { database ->
            val library = PersonalLibraries.get(context, libraryNameForTest(database))
            val lease = library.startListening(episode.id, episode.title)
            library.record(lease, ListeningProgress(positionMs = 5_000, durationMs = 14_000, completed = false))
            library.endListening(lease)
            // This read is serialized behind the write, independent of player timing.
            assertEquals(5_000L, runBlocking { library.history(episode.id)?.positionMs })
        }) { _, audio ->
            scrollTo("shelf:resume")
            assertPublished("published-programme-art", "shelf:resume", "tile:${episode.id.sourceKey}")

            ui.onNodeWithTag("archive-tab-history").performClick()
            val history = "personal:${episode.id.namespace.value}:${episode.id.sourceKey}"
            scrollTo(history)
            assertPublished("published-programme-art", history)

            ui.onNodeWithTag("archive-tab-home").performClick()
            scrollTo("shelf:programmes")
            ui.onNodeWithTag("tile:${programme.id.sourceKey}").performClick()
            val compact = "row:${episode.id.sourceKey}"
            scrollTo(compact)
            assertPublished("published-programme-art", compact)

            ui.onNodeWithTag(compact).performClick()
            scrollTo("archive-episode-art")
            assertPublished("published-programme-art", "archive-episode-art") // hero control
            ui.waitUntil(8_000) { failedEpisodes.get() > 0 }
            assertEquals("All surfaces reuse the warmed programme source", 1, programmeRequests.get())
            assertTrue("Artwork-only browsing must not fetch the MP3", audio.requests.isEmpty())
        }
    }

    private fun id(key: String) = ArchiveId(PublicRadioArchive.NAMESPACE, key)
    private fun ref(asset: Int, format: Int = 700) =
        "pr-art:/00000000-0000-4000-8000-${asset.toString().padStart(12, '0')}.file:$format"

    private fun url(reference: String) = requireNotNull(PublicArtwork.url(reference))
    private fun programme(key: String, title: String, artworkRef: String) =
        Programme(id(key), station.id, title, provenance = ArchiveProvenance(null, artworkRef))

    private fun bitmap(colour: Int) = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }

    private fun scrollTo(tag: String) {
        ui.waitUntil(8_000) {
            try { ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag)); true }
            catch (_: AssertionError) { false }
        }
    }

    private fun clickScrolled(tag: String) {
        scrollTo(tag)
        ui.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private fun assertPublished(tag: String, vararg parents: String) {
        val matcher = parents.fold(hasTestTag(tag)) { all, parent -> all and hasAnyAncestor(hasTestTag(parent)) }
        ui.waitUntil(8_000) { ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(matcher, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun fixture(
        cache: ProgrammeArtworkCache,
        vararg entries: ArchiveEntry,
        setup: (String) -> Unit = {},
        test: (ActivityScenario<MainActivity>, LoopbackMp3) -> Unit,
    ) {
        val database = "prp15-art-regression-${UUID.randomUUID()}.db"
        val source = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page("prp15-art-regressions", entries.toList(), null)
        }
        runBlocking {
            ArchiveRepository(context, database).use { assertNull(it.synchronize(source, RefreshMode.OBSERVATIONAL).failure) }
        }
        LoopbackMp3().use { audio ->
            val owner = PlaybackFixtureOwner(context)
            owner.install(LocalPlaybackFixture.Configuration(audio.source, database, artworkCache = cache))
            try {
                setup(database)
                ActivityScenario.launch(MainActivity::class.java).use { test(it, audio) }
            } finally { owner.closeAndDelete(database) }
        }
    }
}
