package pl.prplus.archive.artwork

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.get
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.R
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
import pl.prplus.archive.catalog.ProgrammeArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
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
import java.io.File
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ProgrammeArtworkUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val namespace = PublicRadioArchive.NAMESPACE
    private val station = Station(id("trojka"), "Antena testowa")
    private val cover = testArt(801, "51454000-0000-4000-8000-000000000001")
    private val programme = Programme(cover.programme, station.id, "Światło w studiu", provenance = ArchiveProvenance(cover.programmePath))
    private val brokenCover = testArt(802, "51454000-0000-4000-8000-000000000002")
    private val fallback = Programme(brokenCover.programme, station.id, "Reportaż bez okładki",
        provenance = ArchiveProvenance(brokenCover.programmePath))
    private val first = episode(programme, 1, "Nocna transmisja", 5)
    private val another = episode(programme, 2, "Drugie nocne nagranie", 4)
    private val noImage = episode(fallback, 1, "Rozmowa pod chmurami", 3)

    @Test fun foregroundConsentAndOneParentImageAcrossRealNavigationPlaybackAndFallback() {
        val fixture = "artwork-ui-${UUID.randomUUID()}"
        val database = "$fixture.db"
        val bytes = syntheticImage()
        val requests = AtomicInteger()
        val unavailableRequests = AtomicInteger()
        val owner = PlaybackFixtureOwner(context)
        LoopbackMp3().use { server ->
            seed(database)
            owner.install(LocalPlaybackFixture.Configuration(server.source, database))
            ArtworkFixture.configuration = ArtworkConfiguration(
                access = object : ArtworkAccess {
                    override val sourceAvailable = true
                    override fun authorize(art: ProgrammeArtwork) = when (art) {
                        cover -> ArtworkGrant(art, "original-fixture", true, "PRPlus, ilustracja testowa")
                        brokenCover -> ArtworkGrant(art, "original-fixture", true, "Niedostępne zdjęcie testowe")
                        else -> null
                    }
                },
                transport = ArtworkTransport { art ->
                    when (art) {
                        cover -> {
                            requests.incrementAndGet()
                            ArtworkFetch(ArtworkPayload(bytes, "image/png"))
                        }
                        brokenCover -> {
                            unavailableRequests.incrementAndGet()
                            ArtworkFetch(null)
                        }
                        else -> error("No grant for this artwork")
                    }
                },
                scopeName = fixture,
            )
            try {
                ActivityScenario.launch(MainActivity::class.java).use { screen ->
                    awaitTag("archive-featured")
                    assertNoArt()
                    assertEquals(0, requests.get())
                    assertTrue(server.requests.isEmpty())
                    enable()
                    back()
                    awaitArt("archive-featured")
                    captureHomePhoto()

                    click("archive-tab-catalogue")
                    awaitArt("shelf:catalogue")
                    click("tile:${programme.id.sourceKey}")
                    awaitArt()
                    awaitTag("artwork-programme-source")
                    val credit = context.getString(R.string.artwork_credit, "PRPlus, ilustracja testowa")
                    ui.waitUntil(8_000) { ui.onAllNodes(hasText(credit)).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithText(credit).assertIsDisplayed()
                    back()
                    click("archive-search")
                    val query = ui.onNodeWithTag("archive-query")
                    query.performClick().performTextInput("Światło w studiu")
                    query.performImeAction()
                    awaitArt("row:${programme.id.sourceKey}")
                    back()

                    click("archive-tab-favourites")
                    awaitArt("personal:${namespace.value}:${programme.id.sourceKey}")
                    click("archive-tab-history")
                    awaitArt("personal:${namespace.value}:${another.id.sourceKey}")
                    click("archive-tab-home")
                    scrollTo("featured-play")
                    assertEquals("Browsing artwork must not fetch audio", 0, server.requests.size)
                    withPlaybackFixtureController(context) { control ->
                        click("featured-play")
                        awaitArt("archive-full-art")
                        eventually { onMain { control.isPlaying && control.currentPosition > 400L } }
                        saveUiScreenshot("artwork-full")
                        back()
                        awaitArt("archive-mini-art")
                        saveUiScreenshot("artwork-mini")
                        // Real progress ticks, pause and a seek cannot cause art refetch.
                        onMain { control.pause() }
                        eventually { onMain { !control.isPlaying } }
                        onMain { control.seekTo(2_400L) }
                        eventually { onMain { control.currentPosition >= 1_950L } }
                        assertEquals(1, requests.get())
                        screen.recreate()
                        awaitArt("archive-mini-art")
                        click("archive-mini-open")
                        awaitArt("archive-full-art")
                        val preceding = onMain { control.currentMediaItem?.mediaId }
                        assertEquals(first.id.sourceKey, preceding)
                        fun switch(to: Episode) {
                            val result = onMain { control.sendCustomCommand(PLAY_EPISODE, Bundle().apply { putString(EPISODE_KEY, to.id.sourceKey) }) }
                                .get(5, TimeUnit.SECONDS)
                            assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
                            eventually { onMain { control.currentMediaItem?.mediaId == to.id.sourceKey && control.playbackState == Player.STATE_READY } }
                        }
                        switch(another)
                        awaitArt("archive-full-art")
                        assertEquals("Shared parent stays independent of episode ID and playback position", 1, requests.get())
                        switch(noImage)
                        awaitTag("archive-full-art")
                        eventually { unavailableRequests.get() > 0 }
                        eventually {
                            ui.onAllNodes(hasTestTag(tag()) and hasAnyAncestor(hasTestTag("archive-full-art")), useUnmergedTree = true)
                                .fetchSemanticsNodes().isEmpty()
                        }
                        ui.onNodeWithText(context.getString(R.string.artwork_credit, "Niedostępne zdjęcie testowe")).assertDoesNotExist()
                        ui.onNodeWithText(credit).assertDoesNotExist()
                        saveUiScreenshot("artwork-fallback")
                        onMain { control.stop() }
                        eventually { onMain { control.currentMediaItem == null } }
                    }
                    if (ui.onAllNodes(hasTestTag("archive-full-player")).fetchSemanticsNodes().isNotEmpty()) back()
                    click("archive-settings")
                    scrollTo("artwork-consent")
                    click("artwork-consent")
                    scrollTo("artwork-clear")
                    click("artwork-clear")
                    eventually { File(context.cacheDir, fixture).listFiles().orEmpty().isEmpty() }
                    back()
                    awaitTag("archive-featured")
                    assertNoArt()
                    assertEquals(1, requests.get())
                }
            } finally {
                try { owner.closeAndDelete(database) } finally {
                    ArtworkFixture.configuration = null
                    context.deleteSharedPreferences(fixture)
                    File(context.cacheDir, fixture).deleteRecursively()
                }
            }
        }
    }

    private fun enable() {
        click("archive-settings")
        scrollTo("artwork-consent")
        ui.waitUntil(8_000) { ui.onAllNodes(hasTestTag("artwork-consent") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        click("artwork-consent")
        ui.onNodeWithText(context.getString(R.string.artwork_enable)).performClick()
    }

    private fun click(key: String) { awaitTag(key); ui.onNodeWithTag(key).performClick() }
    private fun back() = click("archive-back")
    private fun tag() = "publisher-art:${programme.id.sourceKey}"
    private fun assertNoArt() {
        ui.onNodeWithTag(tag(), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun awaitTag(key: String) {
        ui.waitUntil(9_000) { ui.onAllNodes(hasTestTag(key)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitArt(parent: String? = null) {
        val art = hasTestTag(tag())
        val match = if (parent == null) art else art and hasAnyAncestor(hasTestTag(parent))
        ui.waitUntil(9_000) { ui.onAllNodes(match, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        if (parent != null) ui.onNode(match, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun captureHomePhoto() {
        val match = hasTestTag(tag()) and hasAnyAncestor(hasTestTag("archive-featured"))
        val nodes = ui.onAllNodes(match, useUnmergedTree = true)
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        var attempts = 0
        var last = "no visible featured image node"
        do {
            val node = nodes.fetchSemanticsNodes().singleOrNull()
            if (node != null) {
                val bounds = node.boundsInRoot.translate(node.positionOnScreen - node.positionInRoot)
                attempts++
                val saved = saveUiScreenshotIf("artwork-home") { frame ->
                    val pigments = featuredPigments(bounds, frame)
                    last = "bounds=$bounds; frame=" + frame.width + "x" + frame.height +
                        "; featured fixture pigments=$pigments"
                    pigments?.matches == true
                }
                if (saved) return
            }
            SystemClock.sleep(75)
        } while (SystemClock.elapsedRealtime() < deadline)
        throw AssertionError("Home featured-semantic node did not paint the original fixture in $attempts captures: $last")
    }

    private fun featuredPigments(bounds: Rect, frame: Bitmap): Pigments? {
        if (bounds.width < 20f || bounds.height < 20f || bounds.left < 0f || bounds.top < 0f ||
            bounds.right > frame.width || bounds.bottom > frame.height) return null
        var blue = 0
        var gold = 0
        var ink = 0
        // Sample the actual clipped box, away from rounded corners. All three
        // parts of the synthetic art must be present in this card, not in a
        // different shelf, mini-player or previous screen.
        for (row in 2..18) for (column in 2..18) {
            val x = (bounds.left + bounds.width * column / 20f).toInt()
            val y = (bounds.top + bounds.height * row / 20f).toInt()
            val pixel = frame[x, y]
            if (pixel.near(fixtureBlue)) blue++
            if (pixel.near(fixtureGold)) gold++
            if (pixel.near(fixtureInk)) ink++
        }
        return Pigments(blue, gold, ink)
    }

    private fun Int.near(other: Int): Boolean =
        abs(Color.red(this) - Color.red(other)) <= 8 &&
            abs(Color.green(this) - Color.green(other)) <= 8 &&
            abs(Color.blue(this) - Color.blue(other)) <= 8

    private data class Pigments(val blue: Int, val gold: Int, val ink: Int) {
        val matches: Boolean get() = blue >= 58 && gold >= 58 && ink >= 12 // out of 289 samples
    }

    private fun scrollTo(key: String) {
        ui.waitUntil(8_000) {
            try { ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(key)); true }
            catch (_: AssertionError) { false }
        }
    }

    private fun id(value: String) = ArchiveId(namespace, value)

    private fun episode(programme: Programme, number: Int, title: String, day: Int) = Episode(
        id("${programme.id.sourceKey}:$number"), programme.id, title,
        broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 7, day, 20, 0)),
        durationSeconds = 14, media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"),
    )

    private fun seed(database: String) = runBlocking {
        val rows = listOf(station, programme, fallback, first, another, noImage)
        val source = object : ArchiveSource {
            override val namespace = this@ProgrammeArtworkUiTest.namespace
            override suspend fun fetch(request: ArchiveRequest) = if (request.cursor == null)
                ArchiveReply.Page("fixture-cover", rows, "secondary-art", artwork = cover)
            else ArchiveReply.Page("fixture-cover", emptyList(), null, artwork = brokenCover)
        }
        ArchiveRepository(context, database).use { it.synchronize(source, RefreshMode.OBSERVATIONAL) }
        val library = PersonalLibraries.get(context, libraryNameForTest(database))
        library.toggleFavourite(programme)
        val lease = library.startListening(another.id, another.title)
        // A completed prior listen seeds the history tab without taking Home's recent focus.
        library.record(lease, ListeningProgress(14_000, 14_000, true))
        library.endListening(lease)
        assertEquals(14_000L, library.history(another.id)?.positionMs)
    }
}
