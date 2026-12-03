package pl.prplus.archive.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.annotation.OptIn
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.UiDisplayGeometry
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveProvenance
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.BroadcastTime
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationLogos
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PlaybackFixtureOwner
import pl.prplus.archive.playback.eventually
import pl.prplus.archive.playback.onMain
import pl.prplus.archive.playback.withPlaybackFixtureController
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.saveUiScreenshotIf
import pl.prplus.archive.ui.theme.Appearance
import pl.prplus.archive.ui.theme.AppearanceSettings

/** Same public app routes and synthetic assets on the exact PR base and candidate. */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class Prp15ScreenshotEvidenceTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val before = InstrumentationRegistry.getArguments().getString("prp15Evidence") == "before"
    private val prefix get() = "prp15-${if (before) "before" else "after"}"

    @Test fun sameFixtureShowsHomeBothStationCataloguesProgrammeEpisodePlayerAndCache() {
        val database = "prp15-evidence-${UUID.randomUUID()}.db"
        val appearance = AppearanceSettings(context)
        val oldAppearance = appearance.read()
        appearance.set(Appearance.DARK)
        val trojka = Station(id("trojka"), "Trójka")
        val czworka = Station(id("czworka"), "Czwórka")
        val focus = Programme(id("visual-aksamit"), trojka.id, "Aksamit. Audycja przykładowa", provenance = art(11))
        val longTitle = Programme(id("visual-night"), trojka.id, "Błękitne światło nad Łodzią. Dźwięki z północy i południa", provenance = art(12))
        val noArt = Programme(id("visual-missing"), trojka.id, "Cisza bez okładki")
        val archives = Programme(id("visual-vinyl"), trojka.id, "Wieczorne archiwum", provenance = art(13))
        val fourthA = Programme(id("visual-four-a"), czworka.id, "Bity po zmroku", provenance = art(14))
        val fourthB = Programme(id("visual-four-b"), czworka.id, "Cisza i dźwięk", provenance = art(15))
        val episode = Episode(id("visual-episode"), focus.id, "Nocny sygnał w archiwum",
            broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 4, 5, 21, 0)),
            durationSeconds = 14, media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"))
        val earlier = episode.copy(id = id("visual-earlier"), title = "Wcześniejsza rozmowa",
            broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 4, 4, 19, 0)))
        val source = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page("prp15-visual-fixture",
                listOf(trojka, czworka, focus, longTitle, noArt, archives, fourthA, fourthB, episode, earlier), null)
        }
        val focusUrl = url(focus)
        val count = ConcurrentHashMap<String, AtomicInteger>()
        val images = mapOf(
            focusUrl to Swatch("AKSAMIT", 360, 360, 0xff754e83.toInt()),
            url(longTitle) to Swatch("BŁĘKITNE ŚWIATŁO", 480, 240, 0xff7c4319.toInt()),
            url(archives) to Swatch("ARCHIWUM", 320, 320, 0xff285d8e.toInt()),
            url(fourthA) to Swatch("BITY", 360, 360, 0xff71274a.toInt()),
            url(fourthB) to Swatch("DŹWIĘK", 240, 380, 0xff276247.toInt()),
            requireNotNull(PublicStationLogos.reference(trojka.id)?.let(PublicStationLogos::url)) to
                Swatch("3", 100, 100, 0xffaa2440.toInt()),
            requireNotNull(PublicStationLogos.reference(czworka.id)?.let(PublicStationLogos::url)) to
                Swatch("4", 100, 100, 0xffe27b27.toInt()),
        )
        val cache = ProgrammeArtworkCache { raw ->
            count.computeIfAbsent(raw) { AtomicInteger() }.incrementAndGet()
            checkNotNull(images[raw]) { "Unexpected artwork source in the isolated visual fixture" }.bitmap()
        }
        try {
            runBlocking { ArchiveRepository(context, database).use { assertNull(it.synchronize(source, RefreshMode.OBSERVATIONAL).failure) } }
            LoopbackMp3().use { audio ->
                val fixture = PlaybackFixtureOwner(context)
                fixture.install(LocalPlaybackFixture.Configuration(audio.source, database, artworkCache = cache))
                try {
                    ActivityScenario.launch(MainActivity::class.java).use { activity ->
                        scrollTo("tile:${focus.id.sourceKey}")
                        published("tile:${focus.id.sourceKey}")
                        ui.onNodeWithTag("archive-tab-home").assertIsSelected()
                        capture("home")

                        scrollTo("station-chip:czworka")
                        click("station-chip:czworka")
                        station(czworka, fourthA, fourthB)
                        capture("czworka")
                        click("archive-back")

                        scrollTo("station-chip:trojka")
                        click("station-chip:trojka")
                        station(trojka, focus, longTitle)
                        if (before) capture("trojka") else captureLandscapeTile(activity, longTitle)
                        if (!before) {
                            scrollTo("row:${noArt.id.sourceKey}")
                            val missing = hasTestTag("archive-cover-fallback-title") and
                                hasAnyAncestor(hasTestTag("row:${noArt.id.sourceKey}"))
                            ui.onNode(missing, useUnmergedTree = true).assertIsDisplayed()
                        }
                        scrollTo("row:${focus.id.sourceKey}")
                        click("row:${focus.id.sourceKey}")
                        scrollTo("archive-programme-art")
                        val programme = published("archive-programme-art")
                        val programmeWidth = programme.size.width
                        if (!before) {
                            assertSquare(programme.size.width, programme.size.height)
                            assertCentred(programme.boundsInRoot, "archive-screen")
                            ui.onNodeWithTag("archive-tabs").assertIsDisplayed()
                        }
                        capture("programme")

                        scrollTo("row:${episode.id.sourceKey}")
                        click("row:${episode.id.sourceKey}")
                        scrollTo("archive-episode-art")
                        val detail = published("archive-episode-art")
                        if (!before) {
                            assertSquare(detail.size.width, detail.size.height)
                            assertTrue(abs(programmeWidth - detail.size.width) <= 2)
                            assertCentred(detail.boundsInRoot, "archive-screen")
                            ui.onNodeWithTag("archive-tabs").assertIsDisplayed()
                        }
                        assertTrue("Entering programme and episode details must not request audio", audio.requests.isEmpty())
                        capture("episode")

                        withPlaybackFixtureController(context) { player ->
                            scrollTo("playback-entry")
                            click("playback-entry")
                            eventually { onMain { player.currentMediaItem?.mediaId == episode.id.sourceKey && player.isPlaying } }
                            onMain { player.pause() }
                            eventually { onMain { !player.isPlaying } }
                            val full = published("archive-full-art")
                            if (!before) {
                                assertSquare(full.size.width, full.size.height)
                                assertTrue(abs(programmeWidth - full.size.width) <= 2)
                                assertCentred(full.boundsInRoot, "archive-full-player")
                                ui.onNodeWithTag("archive-tabs").assertIsDisplayed()
                            }
                            capture("player")
                            if (!before) {
                                click("archive-tab-history")
                                ui.onNodeWithTag("archive-tab-history").assertIsSelected()
                                assertEquals(episode.id.sourceKey, onMain { player.currentMediaItem?.mediaId })
                                click("archive-tab-home")
                            } else click("archive-back") // the baseline full player has no tabs
                            repeat(3) { click("archive-back") }
                            ui.onNodeWithTag("archive-tab-home").assertIsSelected()
                            scrollTo("tile:${focus.id.sourceKey}")
                            // Do not wait for an artwork request on revisiting a warm Home.
                            val homePicture = hasTestTag("published-programme-art") and
                                hasAnyAncestor(hasTestTag("tile:${focus.id.sourceKey}"))
                            if (!before) ui.onNode(homePicture, useUnmergedTree = true).assertIsDisplayed()
                            else published("tile:${focus.id.sourceKey}")
                            assertEquals(episode.id.sourceKey, onMain { player.currentMediaItem?.mediaId })
                            assertEquals("Warm revisits and playback surfaces share one source request", 1, count[focusUrl]?.get())
                            capture("navigation-cache")
                        }
                    }
                } finally { fixture.closeAndDelete(database) }
            }
        } finally { appearance.set(oldAppearance) }
    }

    private fun station(station: Station, left: Programme, right: Programme) {
        scrollTo("row:${left.id.sourceKey}")
        val a = ui.onNodeWithTag("row:${left.id.sourceKey}").assertIsDisplayed().fetchSemanticsNode()
        if (before) {
            published("row:${left.id.sourceKey}")
            return
        }
        val b = ui.onNodeWithTag("row:${right.id.sourceKey}").assertIsDisplayed().fetchSemanticsNode()
        assertSquare(a.size.width, a.size.height)
        assertSquare(b.size.width, b.size.height)
        assertTrue(abs(a.size.width - b.size.width) <= 2)
        assertTrue("Covers share a grid row: ${a.boundsInRoot}, ${b.boundsInRoot}",
            abs(a.boundsInRoot.top - b.boundsInRoot.top) <= 2f && a.boundsInRoot.right < b.boundsInRoot.left)
        for ((programme, tile) in listOf(left to a, right to b)) {
            assertTrue("Accessible programme title must survive hiding visible card labels",
                tile.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains(programme.title))
            val art = published("row:${programme.id.sourceKey}")
            assertSquare(art.size.width, art.size.height)
            val logo = hasTestTag("published-station-art:${station.id.sourceKey}") and
                hasAnyAncestor(hasTestTag("row:${programme.id.sourceKey}"))
            ui.waitUntil(8_000) { ui.onAllNodes(logo, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            val logoArea = ui.onNode(logo, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Station mark must be in the tile's upper-right corner",
                logoArea.center.x > tile.boundsInRoot.center.x && logoArea.center.y < tile.boundsInRoot.center.y)
            val visibleLabels = ui.onNodeWithTag("row:${programme.id.sourceKey}").fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.Text).orEmpty()
            assertTrue("An identifying cover must not repeat its catalogue title visually",
                visibleLabels.none { it.text == programme.title })
        }
        ui.onNodeWithTag("archive-tabs").assertIsDisplayed()
    }

    private fun assertCentred(cover: Rect, container: String) {
        val viewport = ui.onNodeWithTag(container).fetchSemanticsNode().boundsInRoot
        assertTrue("Artwork $cover is not centred within $viewport", abs(cover.center.x - viewport.center.x) <= 2f)
    }

    private fun assertSquare(width: Int, height: Int) {
        assertTrue("Cover must be square, got $width x $height", width > 0 && abs(width - height) <= 2)
    }

    private fun published(ancestor: String): androidx.compose.ui.semantics.SemanticsNode {
        val query = hasTestTag("published-programme-art") and hasAnyAncestor(hasTestTag(ancestor))
        ui.waitUntil(8_000) { ui.onAllNodes(query, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(query, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
    }

    private fun click(tag: String) {
        ui.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }

    private fun scrollTo(tag: String) {
        ui.waitUntil(8_000) {
            try { ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag)); true }
            catch (_: AssertionError) { false }
        }
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        saveUiScreenshot("$prefix-$name")
    }

    private fun captureLandscapeTile(activity: ActivityScenario<MainActivity>, programme: Programme) {
        val picture = published("row:${programme.id.sourceKey}")
        val expected = 0xff7c4319.toInt()
        fun isFixtureColour(pixel: Int): Boolean = abs(Color.red(pixel) - Color.red(expected)) <= 20 &&
            abs(Color.green(pixel) - Color.green(expected)) <= 20 && abs(Color.blue(pixel) - Color.blue(expected)) <= 20
        ui.waitUntil(8_000) {
            var coordinates: Rect? = null
            activity.onActivity { current ->
                coordinates = UiDisplayGeometry.read(current, picture)?.onScreen(picture.boundsInRoot)
            }
            val tile = coordinates ?: return@waitUntil false
            saveUiScreenshotIf("$prefix-trojka") { frame ->
                val x = (tile.left + .22f * tile.width).toInt()
                val top = (tile.top + .12f * tile.height).toInt()
                val middle = tile.center.y.toInt()
                val bottom = (tile.bottom - .12f * tile.height).toInt()
                x in 0 until frame.width && top >= 0 && bottom < frame.height &&
                    isFixtureColour(frame.getPixel(x, middle)) && !isFixtureColour(frame.getPixel(x, top)) &&
                    !isFixtureColour(frame.getPixel(x, bottom))
            }
        }
    }

    private fun id(key: String) = ArchiveId(PublicRadioArchive.NAMESPACE, key)
    private fun art(n: Int) = ArchiveProvenance(null, "pr-art:/00000000-0000-4000-8000-${n.toString().padStart(12, '0')}.file:700")
    private fun url(programme: Programme) = requireNotNull(PublicArtwork.url(requireNotNull(programme.provenance?.artworkRef)))

    private data class Swatch(val label: String, val width: Int, val height: Int, val colour: Int) {
        fun bitmap(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.drawColor(colour)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x19ffffff }
            canvas.drawCircle(width * .5f, height * .42f, minOf(width, height) * .28f, paint)
            paint.apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = minOf(width, height) * .11f }
            canvas.drawText(label, width * .5f, height * .60f, paint)
        }
    }
}
