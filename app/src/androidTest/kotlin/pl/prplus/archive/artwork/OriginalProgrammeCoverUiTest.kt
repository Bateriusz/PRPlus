package pl.prplus.archive.artwork

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.get
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationLogos
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.library.ListeningProgress
import pl.prplus.archive.library.PersonalLibraries
import pl.prplus.archive.playback.EPISODE_KEY
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PLAY_EPISODE
import pl.prplus.archive.playback.PlaybackFixtureOwner
import pl.prplus.archive.playback.eventually
import pl.prplus.archive.playback.libraryNameForTest
import pl.prplus.archive.playback.onMain
import pl.prplus.archive.playback.withPlaybackFixtureController
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.saveUiScreenshotIf
import pl.prplus.archive.ui.programmeCoverTag
import pl.prplus.archive.ui.ProgrammeArtworkCache
import java.util.concurrent.atomic.AtomicInteger
import pl.prplus.archive.ui.theme.Appearance
import pl.prplus.archive.ui.theme.AppearanceSettings
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class OriginalProgrammeCoverUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val namespace = PublicRadioArchive.NAMESPACE
    private val station = Station(id("trojka"), "Antena testowa")
    private val wiernik = Programme(id("trojka:9101"), station.id, "Rocka klasyka według Wiernika")
    private val dread = Programme(id("trojka:11445"), station.id, "Strefa Dread")
    private val other = Programme(id("trojka:9012"), station.id, "Studio testowe")
    private val first = episode(wiernik, 101, "Nocna transmisja", 5)
    private val nextWiernik = episode(wiernik, 102, "Drugie nocne nagranie", 2)
    private val dubEpisode = episode(dread, 201, "Puls w eterze", 4)
    private val otherEpisode = episode(other, 301, "Rozmowa pod chmurami", 3)

    @Test fun publishedProgrammeImageIsSharedByCardsEpisodesAndPlayer() {
        val database = "published-cover-${UUID.randomUUID()}.db"
        val reference = "pr-art:/00000000-0000-4000-8000-000000000002.file:700"
        val programme = wiernik.copy(provenance = ArchiveProvenance(
            "/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101", reference))
        val fixture = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest) =
                ArchiveReply.Page("published-cover-fixture", listOf(station, programme, first, nextWiernik), null)
        }
        runBlocking {
            ArchiveRepository(context, database).use { assertNull(it.synchronize(fixture, RefreshMode.OBSERVATIONAL).failure) }
        }
        val count = AtomicInteger()
        val stationCount = AtomicInteger()
        val stationUrl = PublicStationLogos.url(requireNotNull(PublicStationLogos.reference(station.id)))
        val cache = ProgrammeArtworkCache { url ->
            val stationImage = url == stationUrl
            if (stationImage) stationCount.incrementAndGet() else {
                assertEquals("https://static.prsa.pl/00000000-0000-4000-8000-000000000002.file?format=700", url)
                count.incrementAndGet()
            }
            Bitmap.createBitmap(96, 48, Bitmap.Config.ARGB_8888).apply {
                eraseColor(if (stationImage) Color.YELLOW else Color.CYAN)
            }
        }
        val owner = PlaybackFixtureOwner(context)
        LoopbackMp3().use { audio ->
            owner.install(LocalPlaybackFixture.Configuration(audio.source, database, artworkCache = cache))
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    fun assertPublished(parent: String): SemanticsNode {
                        val matcher = hasTestTag("published-programme-art") and hasAnyAncestor(hasTestTag(parent))
                        ui.waitUntil(8_000) { ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                        return ui.onNode(matcher, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
                    }
                    fun assertSameSize(reference: IntSize, cover: SemanticsNode) {
                        assertTrue("Artwork reference=$reference actual=${cover.size}",
                            abs(reference.width - cover.size.width) <= 2 && abs(reference.height - cover.size.height) <= 2)
                    }
                    fun assertCentred(parent: String, cover: SemanticsNode) {
                        val area = ui.onNodeWithTag(parent, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                        assertTrue("Artwork ${cover.boundsInRoot} is not centred in $area",
                            abs(area.center.x - cover.boundsInRoot.center.x) <= 2f)
                    }
                    scrollTo("archive-station-chips")
                    fun assertStation(parent: String) {
                        val matcher = hasTestTag("published-station-art:${station.id.sourceKey}") and hasAnyAncestor(hasTestTag(parent))
                        ui.waitUntil(8_000) { ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
                        ui.onNode(matcher, useUnmergedTree = true).assertIsDisplayed()
                    }
                    assertStation("station-chip:${station.id.sourceKey}")
                    saveUiScreenshot("station-logo-home")
                    scrollTo("row:${station.id.sourceKey}")
                    assertStation("row:${station.id.sourceKey}")
                    click("row:${station.id.sourceKey}")
                    assertStation("archive-station-art")
                    back()
                    scrollTo("shelf:programmes")
                    val shelf = assertPublished("tile:${programme.id.sourceKey}").size
                    assertTrue(shelf.width > 0 && abs(shelf.width - shelf.height) <= 2)
                    click("tile:${programme.id.sourceKey}")
                    val heroSize = assertPublished("archive-programme-art").size
                    assertTrue("Large square programme hero vs shelf $shelf: $heroSize",
                        heroSize.width > shelf.width && abs(heroSize.width - heroSize.height) <= 2)
                    scrollTo("row:${nextWiernik.id.sourceKey}")
                    val rowSize = assertPublished("row:${nextWiernik.id.sourceKey}").size
                    assertTrue("Episode rows are square and more compact than the hero",
                        rowSize.width in 1 until heroSize.width && abs(rowSize.width - rowSize.height) <= 2)
                    scrollTo("row:${first.id.sourceKey}")
                    assertSameSize(rowSize, assertPublished("row:${first.id.sourceKey}"))
                    saveUiScreenshot("prp14-episode-list")
                    click("row:${first.id.sourceKey}")
                    val detail = assertPublished("archive-episode-art")
                    assertSameSize(heroSize, detail)
                    assertCentred("archive-episode-cover-area", detail)
                    saveUiScreenshot("prp14-episode-detail")
                    assertTrue(audio.requests.isEmpty())
                    scrollTo("playback-entry")
                    withPlaybackFixtureController(context) { player ->
                        click("playback-entry")
                        eventually { onMain { player.currentMediaItem?.mediaId == first.id.sourceKey && player.isPlaying } }
                        val full = assertPublished("archive-full-art")
                        assertSameSize(heroSize, full)
                        assertCentred("archive-full-player", full)
                        saveUiScreenshot("prp14-full-player")
                        back()
                        val mini = assertPublished("archive-mini-art")
                        assertTrue("Mini player stays compact", mini.size.width < rowSize.width)
                        assertEquals("All surfaces use one cached publisher image", 1, count.get())
                        assertEquals("Station surfaces use a different shared image", 1, stationCount.get())
                    }
                }
            } finally { owner.closeAndDelete(database) }
        }
    }

    @Test fun appOwnedCoversShowAcrossIndexPersonalLibraryAndRealMediaSession() {
        val database = "original-covers-${UUID.randomUUID()}.db"
        val preference = AppearanceSettings(context)
        val previous = preference.read()
        preference.set(Appearance.DARK)
        val owner = PlaybackFixtureOwner(context)
        LoopbackMp3().use { audio ->
            seed(database)
            owner.install(LocalPlaybackFixture.Configuration(audio.source, database))
            try {
                ActivityScenario.launch(MainActivity::class.java).use { screen ->
                    scrollTo("shelf:programmes")
                    capture(screen, "artwork-home", wax("tile:${wiernik.id.sourceKey}"))
                    chooseAppearance(Appearance.LIGHT)
                    scrollTo("shelf:programmes")
                    capture(screen, "artwork-light", wax("tile:${wiernik.id.sourceKey}"), light = true)
                    chooseAppearance(Appearance.DARK)

                    click("archive-tab-catalogue")
                    capture(screen, "artwork-catalogue", wax("tile:${wiernik.id.sourceKey}"), dub("tile:${dread.id.sourceKey}"))
                    click("tile:${wiernik.id.sourceKey}")
                    assertCover(wax("archive-programme-art"))
                    scrollTo("row:${first.id.sourceKey}")
                    assertCover(wax("row:${first.id.sourceKey}"))
                    click("row:${first.id.sourceKey}")
                    assertCover(wax("archive-episode-art"))
                    back()
                    back()

                    click("archive-search")
                    val query = ui.onNodeWithTag("archive-query")
                    query.performClick().performTextInput("Strefa Dread")
                    query.performImeAction()
                    assertCover(dub("row:${dread.id.sourceKey}"))
                    back()

                    click("archive-tab-favourites")
                    assertCover(wax("personal:${namespace.value}:${wiernik.id.sourceKey}"))
                    click("archive-tab-history")
                    assertCover(wax("personal:${namespace.value}:${nextWiernik.id.sourceKey}"))
                    click("archive-tab-home")
                    scrollTo("tile:${wiernik.id.sourceKey}")
                    click("tile:${wiernik.id.sourceKey}")
                    scrollTo("row:${first.id.sourceKey}")
                    click("row:${first.id.sourceKey}")
                    scrollTo("playback-entry")
                    assertTrue("Browsing covers does not request audio", audio.requests.isEmpty())

                    withPlaybackFixtureController(context) { player ->
                        click("playback-entry")
                        eventually { onMain { player.currentMediaItem?.mediaId == first.id.sourceKey && player.isPlaying && player.currentPosition > 400L } }
                        capture(screen, "artwork-full", wax("archive-full-art"))
                        back()
                        capture(screen, "artwork-mini", wax("archive-mini-art"))

                        onMain { player.pause() }
                        eventually { onMain { !player.isPlaying } }
                        onMain { player.seekTo(2_400L) }
                        eventually { onMain { player.currentPosition >= 1_950L } }
                        screen.recreate()
                        assertCover(wax("archive-mini-art"))
                        click("archive-mini-open")
                        assertEquals(first.id.sourceKey, onMain { player.currentMediaItem?.mediaId })
                        assertCover(wax("archive-full-art"))

                        switch(player, nextWiernik)
                        assertCover(wax("archive-full-art"))
                        switch(player, dubEpisode) // same audio locator and a different stable programme
                        capture(screen, "artwork-dread-full", dub("archive-full-art"))
                        switch(player, otherEpisode)
                        capture(screen, "artwork-fallback", fallback("archive-full-art"))
                        onMain { player.stop() }
                        eventually { onMain { player.currentMediaItem == null } }
                    }

                }
            } finally {
                try { owner.closeAndDelete(database) } finally { preference.set(previous) }
            }
        }
    }

    private fun switch(player: MediaController, episode: Episode) {
        val result = onMain {
            player.sendCustomCommand(PLAY_EPISODE, Bundle().apply { putString(EPISODE_KEY, episode.id.sourceKey) })
        }.get(5, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
        eventually { onMain { player.currentMediaItem?.mediaId == episode.id.sourceKey && player.playbackState == Player.STATE_READY } }
    }

    private fun click(tag: String) {
        ui.waitUntil(8_000) { ui.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag(tag).performClick()
    }

    private fun chooseAppearance(mode: Appearance) {
        val tag = when (mode) {
            Appearance.LIGHT -> "appearance-light"
            Appearance.DARK -> "appearance-dark"
            Appearance.SYSTEM -> error("This fixture verifies explicit Light and Dark")
        }
        click("archive-settings")
        scrollTo(tag)
        click(tag)
        ui.onNodeWithTag(tag).assertIsSelected()
        assertEquals(mode, AppearanceSettings(context).read())
        back()
    }

    private fun back() = click("archive-back")

    private fun scrollTo(tag: String) {
        ui.waitUntil(8_000) {
            try { ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag)); true }
            catch (_: AssertionError) { false }
        }
    }

    private fun assertCover(cover: ExpectedCover) {
        val matcher = cover.match()
        ui.waitUntil(8_000) { ui.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(matcher, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun capture(screen: ActivityScenario<MainActivity>, name: String, vararg expected: ExpectedCover, light: Boolean = false) {
        expected.forEach(::assertCover)
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        var attempts = 0
        var report = "no visible cover bounds"
        do {
            val bounds = expected.mapNotNull { cover ->
                val node = ui.onAllNodes(cover.match(), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()
                var measured: Pair<Rect, String>? = null
                if (node != null) screen.onActivity { current ->
                    measured = UiDisplayGeometry.read(current,node)?.let { it.onScreen(node.boundsInRoot) to it.diagnostics }
                }
                measured?.let { (area, diagnostics) -> Triple(cover,area,diagnostics) }
            }
            if (bounds.size == expected.size) {
                attempts++
                if (saveUiScreenshotIf(name) { frame ->
                    val checks = bounds.map { (cover, area) ->
                        val pigments = Signature.entries.associateWith { counts(area, frame, it) }
                        cover to pigments
                    }
                    val locationDetails = bounds.map { (cover, area, diagnostics) -> "${cover.parent}: $area; $diagnostics" }
                    val y = bounds.first().second.center.y.toInt().coerceIn(0, frame.height - 1)
                    val gutter = frame[(frame.width * .018f).toInt(), y]
                    val lightBackdrop = Color.red(gutter) >= 215 && Color.green(gutter) >= 215 && Color.blue(gutter) >= 215
                    report = "frame=${frame.width}x${frame.height}; gutter=${gutter.toUInt().toString(16)}; $checks; $locationDetails"
                    (!light || lightBackdrop) && checks.all { (cover, pigments) ->
                        // The same raw region must identify only the expected
                        // composition, not either of the other test covers.
                        pigments.filter { (signature, samples) -> signature.matches(samples) }.keys == setOf(cover.signature)
                    }
                }) return
            }
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        runCatching { saveUiScreenshot("artwork-display-diagnostic") }
        throw AssertionError("$name did not draw the expected cover pixels in $attempts raw frames: $report")
    }

    private fun counts(area: Rect, frame: Bitmap, cover: Signature): Pair<Int, Int>? {
        if (area.width < 20f || area.height < 20f || area.left < 0 || area.top < 0 ||
            area.right > frame.width || area.bottom > frame.height) return null
        var first = 0
        var second = 0
        for (row in 2..18) for (column in 2..18) {
            val pixel = frame[(area.left + area.width * column / 20f).toInt(), (area.top + area.height * row / 20f).toInt()]
            if (pixel.near(cover.first)) first++
            if (pixel.near(cover.second)) second++
        }
        return first to second
    }

    private fun Int.near(other: Int): Boolean =
        abs(Color.red(this) - Color.red(other)) <= 8 && abs(Color.green(this) - Color.green(other)) <= 8 &&
            abs(Color.blue(this) - Color.blue(other)) <= 8

    private data class ExpectedCover(val programme: ArchiveId, val parent: String, val signature: Signature) {
        fun match() = hasTestTag(programmeCoverTag(programme)) and hasAnyAncestor(hasTestTag(parent))
    }

    // Use broad pigment fills, not thin decorative lines at mini-player size.
    private enum class Signature(val first: Int, val second: Int, val firstMin: Int, val secondMin: Int) {
        WAX(0xFFFFCD78.toInt(), 0xFF272033.toInt(), 25, 25),
        DUB(0xFF66DEBD.toInt(), 0xFFE4DB76.toInt(), 18, 9),
        GENERIC_SAMPLE(0xFF82D3D8.toInt(), 0xFFDFEFEC.toInt(), 15, 8);

        fun matches(samples: Pair<Int, Int>?) = samples != null && samples.first >= firstMin && samples.second >= secondMin
    }

    private fun wax(parent: String) = ExpectedCover(wiernik.id, parent, Signature.WAX)
    private fun dub(parent: String) = ExpectedCover(dread.id, parent, Signature.DUB)
    private fun fallback(parent: String) = ExpectedCover(other.id, parent, Signature.GENERIC_SAMPLE)

    private fun id(key: String) = ArchiveId(namespace, key)

    private fun episode(programme: Programme, number: Int, title: String, day: Int) = Episode(
        id("${programme.id.sourceKey}:$number"), programme.id, title,
        broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 7, day, 20, 0)), durationSeconds = 14,
        media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"),
    )

    private fun seed(database: String) = runBlocking {
        val rows = listOf(station, wiernik, dread, other, first, nextWiernik, dubEpisode, otherEpisode)
        val fixture = object : ArchiveSource {
            override val namespace = this@OriginalProgrammeCoverUiTest.namespace
            override suspend fun fetch(request: ArchiveRequest) = ArchiveReply.Page("original-artwork", rows, null)
        }
        ArchiveRepository(context, database).use { assertNull(it.synchronize(fixture, RefreshMode.OBSERVATIONAL).failure) }
        val library = PersonalLibraries.get(context, libraryNameForTest(database))
        library.toggleFavourite(wiernik)
        val lease = library.startListening(nextWiernik.id, nextWiernik.title)
        library.record(lease, ListeningProgress(14_000, 14_000, true))
        library.endListening(lease)
        assertEquals(14_000L, library.history(nextWiernik.id)?.positionMs)
    }
}
