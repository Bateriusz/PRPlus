package pl.prplus.archive.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.annotation.OptIn
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.R
import pl.prplus.archive.catalog.BroadcastTime
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.UiDisplayGeometry
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.library.PersonalLibraries
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PlaybackServiceUiTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun explicitIndexedPlayOpensPlayerAndActualServiceContinuesInBackgroundWithSystemControls() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = "playback-${UUID.randomUUID()}.db"
        LoopbackMp3().use { fixture ->
            fixture.mode = LoopbackMp3.Mode.NO_RANGE
            seed(context, database)
            val destroyed = CountDownLatch(1)
            val owner = PlaybackFixtureOwner(context)
            owner.install(LocalPlaybackFixture.Configuration(fixture.source, database, destroyed::countDown))
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    clickRow("fixture-station")
                    clickRow("fixture-programme")
                    clickRow("fixture-episode")
                    compose.waitUntil(8_000) {
                        try {
                            compose.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("playback-entry"))
                            true
                        } catch (_: AssertionError) { false }
                    }
                    compose.onNodeWithTag("playback-entry").assertIsEnabled()
                    assertTrue("Browsing must not fetch audio", fixture.requests.isEmpty())
                    withPlaybackFixtureController(context) { controller ->
                        assertFalse(onMain { controller.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM) })
                        assertFalse(onMain { controller.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) })
                        val unknown = onMain {
                            controller.sendCustomCommand(PLAY_EPISODE, Bundle().apply {
                                putString(EPISODE_KEY, "https://example.invalid/untrusted.mp3")
                            })
                        }.get(5, TimeUnit.SECONDS)
                        assertEquals(SessionError.ERROR_BAD_VALUE, unknown.resultCode)
                        assertTrue("Unknown stable IDs and raw URIs must never be fetched", fixture.requests.isEmpty())
                        compose.onNodeWithTag("playback-entry").performClick()
                        eventually { onMain { controller.isPlaying && controller.currentPosition > 350 } }
                        compose.onNodeWithText("Odtwarzacz").assertIsDisplayed()
                        compose.onNodeWithText("Sygnał testowy PRPlus").assertIsDisplayed()
                        compose.onNodeWithText("Źródło nie udostępnia przewijania tego nagrania.").performScrollTo().assertIsDisplayed()
                        compose.onNodeWithTag("archive-player-seek").assertDoesNotExist()
                        compose.onNodeWithTag("archive-full-art").performScrollTo()
                        saveUiScreenshot("player")
                    }
                    compose.onNodeWithTag("archive-back").performClick()
                    compose.onNodeWithTag("archive-mini-player").assertIsDisplayed()
                    awaitMiniToggleLabel(context.getString(R.string.player_pause))
                    tapMiniPlayerControl(activity, "archive-mini-toggle")
                    awaitMiniToggleLabel(context.getString(R.string.archive_play))
                    tapMiniPlayerControl(activity, "archive-mini-toggle")
                    awaitMiniToggleLabel(context.getString(R.string.player_pause))
                    saveUiScreenshot("mini-player")
                    tapMiniPlayerControl(activity, "archive-mini-open")
                    compose.onNodeWithTag("archive-full-player").assertIsDisplayed()
                    assertEquals(listOf(LoopbackMp3.PATH to 0L), fixture.requests.toList())

                    // Real HOME drives MainActivity.onStop and releases its controller.
                    shell("input keyevent KEYCODE_HOME")
                    eventually { activity.state == Lifecycle.State.CREATED }
                    eventually { hasForegroundMediaNotification(context) }
                    if (Build.VERSION.SDK_INT >= 29) {
                        val ui = instrumentation.uiAutomation
                        ui.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
                        try {
                            val manager = context.getSystemService(MediaSessionManager::class.java)
                            val system = checkNotNull(manager.getActiveSessions(null).firstOrNull { it.packageName == context.packageName })
                            assertEquals(PlaybackState.STATE_PLAYING, system.playbackState?.state)
                            val atHome = systemPosition(system)
                            eventually {
                                system.playbackState?.state == PlaybackState.STATE_PLAYING && systemPosition(system) > atHome + 260
                            }
                            shell("input keyevent KEYCODE_SLEEP")
                            try {
                                val power = context.getSystemService(PowerManager::class.java)
                                eventually { !power.isInteractive }
                                system.transportControls.pause()
                                eventually { system.playbackState?.state == PlaybackState.STATE_PAUSED }
                            } finally {
                                shell("input keyevent KEYCODE_WAKEUP")
                                shell("wm dismiss-keyguard")
                            }
                            system.transportControls.play()
                            eventually { system.playbackState?.state == PlaybackState.STATE_PLAYING }
                            system.transportControls.stop()
                        } finally { ui.dropShellPermissionIdentity() }
                    } else {
                        // On API 26–28 shell identity adoption is unavailable; use the Media3 controller for controls.
                        withPlaybackFixtureController(context) { control ->
                            eventually { onMain { control.isPlaying && control.currentPosition > 650 } }
                            onMain { control.pause() }
                            eventually { onMain { !control.isPlaying } }
                            onMain { control.stop() }
                            eventually { onMain { control.currentMediaItem == null } }
                        }
                    }
                    assertTrue("Platform Stop left a started service in the background", destroyed.await(8, TimeUnit.SECONDS))
                }
            } finally {
                owner.closeAndDelete(database)
            }
        }
    }

    @Test
    fun endingPlaybackInTheAppDestroysTheServiceAfterHomeWithoutCleanup() = endPlaybackThenHome(fromPlatform = false)

    @Test
    fun platformStopDestroysTheServiceAfterHomeWithoutCleanup() = endPlaybackThenHome(fromPlatform = true)

    private fun endPlaybackThenHome(fromPlatform: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val database = "ended-playback-${UUID.randomUUID()}.db"
        LoopbackMp3().use { fixture ->
            fixture.mode = LoopbackMp3.Mode.NO_RANGE
            seed(context, database)
            val destroyed = CountDownLatch(1)
            val owner = PlaybackFixtureOwner(context)
            owner.install(LocalPlaybackFixture.Configuration(fixture.source, database, destroyed::countDown))
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    clickRow("fixture-station")
                    clickRow("fixture-programme")
                    clickRow("fixture-episode")
                    compose.waitUntil(8_000) {
                        try {
                            compose.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("playback-entry"))
                            true
                        } catch (_: AssertionError) { false }
                    }
                    compose.waitUntil(5_000) {
                        compose.onAllNodes(hasTestTag("playback-entry") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("playback-entry").performClick()
                    compose.waitUntil(8_000) { compose.onAllNodesWithText("Odtwarzanie").fetchSemanticsNodes().isNotEmpty() }
                    eventually { hasForegroundMediaNotification(context) }
                    assertEquals(1L, destroyed.count)
                    assertEquals(listOf(LoopbackMp3.PATH to 0L), fixture.requests.toList())
                    if (fromPlatform) {
                        platformStop(context)
                        compose.waitUntil(5_000) {
                            compose.onAllNodesWithText("Nie wybrano odcinka do odtworzenia.").fetchSemanticsNodes().isNotEmpty()
                        }
                    } else {
                        compose.onNodeWithText("Zakończ odtwarzanie").performScrollTo().performClick()
                        compose.waitUntil(5_000) {
                            compose.onAllNodesWithTag("archive-full-player").fetchSemanticsNodes().isEmpty() &&
                                compose.onAllNodesWithTag("archive-mini-player").fetchSemanticsNodes().isEmpty()
                        }
                    }
                    assertEquals("The active Activity still owns its connection", 1L, destroyed.count)

                    shell("input keyevent KEYCODE_HOME")
                    eventually { activity.state == Lifecycle.State.CREATED }
                    // Check the real onDestroy callback before any explicit test cleanup.
                    assertTrue("Ended playback left an idle started service", destroyed.await(8, TimeUnit.SECONDS))
                }
            } finally {
                owner.closeAndDelete(database)
            }
        }
    }

    @Test
    fun fixtureWaitsForActualServiceDestructionWhileAnotherControllerIsBound() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "owned-playback-${UUID.randomUUID()}.db"
        LoopbackMp3().use { fixture ->
            seed(context, database)
            val owner = PlaybackFixtureOwner(context)
            val destroyed = CountDownLatch(1)
            var raw: Player? = null // main thread
            owner.install(LocalPlaybackFixture.Configuration(fixture.source, database, destroyed::countDown, observePlayer = { raw = it }))
            val personal = PersonalLibraries.get(context, libraryNameForTest(database))
            val episode = ArchiveId(PublicRadioArchive.NAMESPACE, "fixture-episode")
            var connection: PlaybackFixtureController? = null
            val stopRequested = CountDownLatch(1)
            val teardown = FutureTask {
                owner.stopAndAwaitDestruction(stopRequested::countDown)
                assertEquals("Cleanup returned before the real Android onDestroy", 0L, destroyed.count)
            }
            try {
                val held = ActivityScenario.launch(MainActivity::class.java).use {
                    val control = connectPlaybackFixture(context).also { connection = it }.await()
                    val result = onMain {
                        control.sendCustomCommand(PLAY_EPISODE, Bundle().apply { putString(EPISODE_KEY, episode.sourceKey) })
                    }.get(5, TimeUnit.SECONDS)
                    assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
                    eventually { onMain { raw?.let { it.isPlaying && it.currentPosition > 400 } == true } }
                    control
                }
                val flush = onMain { held.sendCustomCommand(FLUSH_LISTENING, Bundle.EMPTY) }.get(5, TimeUnit.SECONDS)
                assertEquals(SessionResult.RESULT_SUCCESS, flush.resultCode)
                val initial = checkNotNull(runBlocking { personal.history(episode) })
                val laterPosition = maxOf(4_000L, initial.positionMs + 2_000L)
                onMain { held.seekTo(laterPosition) }
                eventually { onMain { raw?.let { it.isPlaying && it.currentPosition > laterPosition + 350 } == true } }

                // The Activity is gone, but the external controller deliberately
                // retains the real service past the asynchronous stop request.
                Thread(teardown, "playback-fixture-cleanup").start()
                assertTrue("Cleanup did not issue a stop request", stopRequested.await(5, TimeUnit.SECONDS))
                assertThrows(TimeoutException::class.java) { teardown.get(300, TimeUnit.MILLISECONDS) }
                assertEquals("The test controller must still own the service", 1L, destroyed.count)
                val current = onMain { checkNotNull(LocalPlaybackFixture.configuration) }
                val replacement = PlaybackFixtureOwner(context)
                val rejected = assertThrows(ExecutionException::class.java) {
                    replacement.install(LocalPlaybackFixture.Configuration(fixture.source, "replacement-$database"))
                }
                assertTrue(rejected.cause is IllegalStateException)
                assertSame("Rejecting a new owner must retain the live fixture", current, onMain { LocalPlaybackFixture.configuration })
                val beforeDestroy = checkNotNull(runBlocking { personal.history(episode) })
                assertTrue("Later playback should not be persisted yet: $beforeDestroy", beforeDestroy.positionMs < laterPosition)
                val beforeRelease = onMain { checkNotNull(raw).currentPosition }
                checkNotNull(connection).close()
                connection = null
                teardown.get(10, TimeUnit.SECONDS)

                // The worker remains open through recorder release and can drain
                // the final snapshot before fixture data is closed or deleted.
                val row = checkNotNull(runBlocking { personal.history(episode) })
                assertTrue("Expected final snapshot at raw $beforeRelease ms; before=$beforeDestroy after=$row",
                    row.positionMs >= beforeRelease - 250 && row.positionMs >= laterPosition)
            } finally {
                try { connection?.close() } finally { owner.closeAndDelete(database) }
            }
        }
    }

    @Test
    fun timedOutMediaControllerAcquisitionCancelsTheOwnedFuture() {
        val pending = SettableFuture.create<MediaController>()
        assertThrows(TimeoutException::class.java) {
            PlaybackFixtureController(pending).use { it.await(timeoutMs = 0) }
        }
        assertTrue("Media3 releaseFuture must cancel the still-pending connection", pending.isCancelled)
    }

    private fun platformStop(context: Context) {
        if (Build.VERSION.SDK_INT >= 29) {
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.adoptShellPermissionIdentity(Manifest.permission.MEDIA_CONTENT_CONTROL)
            try {
                val manager = context.getSystemService(MediaSessionManager::class.java)
                val system = checkNotNull(manager.getActiveSessions(null).firstOrNull { it.packageName == context.packageName })
                assertEquals(PlaybackState.STATE_PLAYING, system.playbackState?.state)
                system.transportControls.stop()
            } finally {
                automation.dropShellPermissionIdentity()
            }
        } else {
            withPlaybackFixtureController(context) { controller ->
                onMain { controller.stop() }
                eventually { onMain { controller.currentMediaItem == null } }
            }
        }
    }

    private fun awaitMiniToggleLabel(label: String) {
        try {
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasTestTag("archive-mini-toggle") and hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            runCatching { saveUiScreenshot("mini-touch-diagnostic") }
            throw AssertionError("Real mini-player button did not report $label", timeout)
        }
    }

    private fun tapMiniPlayerControl(activity: ActivityScenario<MainActivity>, tag: String) {
        val target = compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
        var inspected: Pair<UiDisplayGeometry, androidx.compose.ui.geometry.Rect>? = null
        compose.waitUntil(5_000) {
            val node = target.fetchSemanticsNode()
            activity.onActivity { current ->
                inspected = UiDisplayGeometry.read(current, node)?.let { it to it.onScreen(node.touchBoundsInRoot) }
            }
            inspected != null
        }
        val (screen, hit) = checkNotNull(inspected)
        val safe = screen.safe
        assertTrue("Mini-player touch bounds $hit cross the system navigation area; safe area is $safe; ${screen.diagnostics}",
            !hit.isEmpty && hit.left >= safe.left && hit.top >= safe.top && hit.right <= safe.right && hit.bottom <= safe.bottom)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, hit.center.x, hit.center.y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("Could not inject a screen touch on $tag", automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
    }

    private fun hasForegroundMediaNotification(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).activeNotifications.any { active ->
            with(active.notification) {
                extras.containsKey(Notification.EXTRA_MEDIA_SESSION) && (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
            }
        }

    private fun clickRow(id: String) {
        val tag = "row:$id"
        compose.waitUntil(8_000) {
            try {
                compose.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
                true
            } catch (_: AssertionError) { false }
        }
        compose.onNodeWithTag(tag).performClick()
    }

    @Test
    fun fullPlayerUsesTheEpisodeHeroAndSelectedMetadataWithoutAutoplayOnNavigation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = "episode-hero-${UUID.randomUUID()}.db"
        val owner = PlaybackFixtureOwner(context)
        val description = "Opis przygotowany wyłącznie do testu odtwarzacza."
        LoopbackMp3().use { audio ->
            seed(context, db, description)
            owner.install(LocalPlaybackFixture.Configuration(audio.source, db))
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    clickRow("fixture-station")
                    clickRow("fixture-programme")
                    clickRow("fixture-episode")
                    val detailArt = compose.onNodeWithTag("archive-episode-art", useUnmergedTree = true)
                        .performScrollTo().assertIsDisplayed().fetchSemanticsNode().size
                    assertTrue(audio.requests.isEmpty())
                    withPlaybackFixtureController(context) { control ->
                        compose.onNodeWithTag("playback-entry").performScrollTo().performClick()
                        eventually { onMain { control.isPlaying } }
                        // Pause via the visible UI. Subsequent reading/navigation must not resume playback.
                        compose.onNodeWithTag("archive-player-toggle").performScrollTo().performClick()
                        eventually { onMain { !control.playWhenReady } }
                        val selected = onMain { checkNotNull(control.currentMediaItem).mediaMetadata }
                        assertEquals(description, selected.description.toString())
                        assertEquals("fixture-station", selected.extras?.getString(STATION_ID_KEY))
                        assertEquals("2026-01-03T18:30", selected.extras?.getString(BROADCAST_LOCAL_KEY))
                        assertEquals(944L, selected.extras?.getLong(LISTED_DURATION_KEY))

                        val art = compose.onNodeWithTag("archive-full-art", useUnmergedTree = true)
                            .performScrollTo().assertIsDisplayed().fetchSemanticsNode()
                        val screen = compose.onNodeWithTag("archive-full-player").fetchSemanticsNode().boundsInRoot
                        assertEquals(detailArt, art.size)
                        assertEquals(art.size.width, art.size.height)
                        assertEquals(screen.center.x, art.boundsInRoot.center.x, 2f)
                        compose.onNodeWithText("Testowa audycja", substring = true).performScrollTo().assertIsDisplayed()
                        compose.onNodeWithText("18:30", substring = true).performScrollTo().assertIsDisplayed()
                        compose.onNodeWithText("0:15:44", substring = true).performScrollTo().assertIsDisplayed()
                        compose.onNodeWithText(description).performScrollTo().assertIsDisplayed()
                        compose.onNodeWithTag("archive-full-time").performScrollTo().assertIsDisplayed()
                        compose.onNodeWithTag("archive-back").performClick()
                        compose.onNodeWithTag("archive-mini-open").performClick()
                        compose.onNodeWithTag("archive-full-art").performScrollTo().assertIsDisplayed()
                        assertFalse(onMain { control.playWhenReady })
                        assertEquals("fixture-episode", onMain { control.currentMediaItem?.mediaId })
                    }
                }
            } finally { owner.closeAndDelete(db) }
        }
    }

    @Test
    fun backToActiveEpisodeAllowsMedia3SeekWithoutStartingOrReplacingAnItem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = "episode-seek-${UUID.randomUUID()}.db"
        val owner = PlaybackFixtureOwner(context)
        val seekReceipt = AtomicLong(-1L)
        LoopbackMp3().use { audio ->
            seed(context, db, includeAnotherEpisode = true)
            owner.install(LocalPlaybackFixture.Configuration(audio.source, db, observePlayer = { player ->
                player.addListener(object : Player.Listener {
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) seekReceipt.set(newPosition.positionMs)
                    }
                })
            }))
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    clickRow("fixture-station")
                    clickRow("fixture-programme")
                    clickRow("fixture-episode")
                    compose.onNodeWithTag("archive-episode-seek").assertDoesNotExist()
                    compose.onNodeWithTag("archive-episode-time").assertDoesNotExist()
                    assertTrue(audio.requests.isEmpty())
                    withPlaybackFixtureController(context) { control ->
                        compose.onNodeWithTag("playback-entry").performScrollTo().performClick()
                        eventually { onMain { control.isPlaying && control.isCurrentMediaItemSeekable && control.duration > 10_000 } }
                        compose.onNodeWithTag("archive-back").performClick()
                        compose.onNodeWithTag("archive-full-player").assertDoesNotExist()
                        compose.onNodeWithTag("archive-episode-time").performScrollTo().assertIsDisplayed()
                        val duration = onMain { control.duration }
                        val target = (duration * .4).toLong()
                        compose.onNodeWithTag("archive-episode-seek").performScrollTo().assertIsEnabled()
                            .performSemanticsAction(SemanticsActions.SetProgress) { seek ->
                                assertTrue("The active-episode seek must accept a new position.", seek(.4f))
                            }
                        eventually {
                            seekReceipt.get() in (target - 300)..(target + 300) &&
                                onMain { control.currentMediaItem?.mediaId == "fixture-episode" && control.isPlaying }
                        }

                        // Neither an item switch nor an implicit resume is permitted while looking at another episode.
                        onMain { control.pause() }
                        eventually { onMain { !control.playWhenReady } }
                        compose.onNodeWithTag("archive-back").performClick()
                        clickRow("fixture-other-episode")
                        compose.onNodeWithTag("playback-entry").performScrollTo().assertIsEnabled()
                        compose.onNodeWithTag("archive-episode-seek").assertDoesNotExist()
                        compose.onNodeWithTag("archive-episode-time").assertDoesNotExist()
                        assertFalse(onMain { control.playWhenReady })
                        assertEquals("fixture-episode", onMain { control.currentMediaItem?.mediaId })
                    }
                }
            } finally { owner.closeAndDelete(db) }
        }
    }

    private fun seed(context: Context, db: String, description: String? = null, includeAnotherEpisode: Boolean = false) {
        val namespace = PublicRadioArchive.NAMESPACE
        val station = Station(ArchiveId(namespace, "fixture-station"), "Testowa antena")
        val programme = Programme(ArchiveId(namespace, "fixture-programme"), station.id, "Testowa audycja")
        val episode = Episode(
            ArchiveId(namespace, "fixture-episode"), programme.id, "Sygnał testowy PRPlus",
            broadcastTime = description?.let { BroadcastTime.Local(LocalDateTime.parse("2026-01-03T18:30")) },
            durationSeconds = description?.let { 944L }, description = description,
            media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"),
        )
        val other = episode.copy(id = ArchiveId(namespace, "fixture-other-episode"), title = "Inny odcinek")
        val entries = listOf(station, programme, episode) + listOfNotNull(other.takeIf { includeAnotherEpisode })
        val source = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                ArchiveReply.Page("synthetic-media", entries, null)
        }
        ArchiveRepository(context, db).use { repository ->
            runBlocking {
                assertEquals(if (includeAnotherEpisode) 2L else 1L,
                    repository.synchronize(source, RefreshMode.OBSERVATIONAL).counts.episodes)
            }
        }
    }

    private fun systemPosition(controller: android.media.session.MediaController): Long {
        val state = controller.playbackState ?: return 0
        val delta = android.os.SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
        return state.position + (delta.coerceAtLeast(0) * state.playbackSpeed).toLong()
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }
}
