package pl.prplus.archive.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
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
import androidx.compose.ui.geometry.Rect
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.R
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
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.library.PersonalLibraries
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
            LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(fixture.source, database, destroyed::countDown)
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
                    val token = SessionToken(context, ComponentName(context, ArchivePlaybackService::class.java))
                    val controller = onMain { MediaController.Builder(context, token).buildAsync() }.get(8, TimeUnit.SECONDS)
                    try {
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
                        compose.onNodeWithText("Źródło nie udostępnia przewijania tego nagrania.").assertIsDisplayed()
                        compose.onNodeWithTag("archive-player-seek").assertDoesNotExist()
                        saveUiScreenshot("player")
                    } finally { onMain { controller.release() } }
                    compose.onNodeWithTag("archive-back").performClick()
                    compose.onNodeWithTag("archive-mini-player").assertIsDisplayed()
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
                        val control = onMain { MediaController.Builder(context, token).buildAsync() }.get(8, TimeUnit.SECONDS)
                        try {
                            eventually { onMain { control.isPlaying && control.currentPosition > 650 } }
                            onMain { control.pause() }
                            eventually { onMain { !control.isPlaying } }
                            onMain { control.stop() }
                            eventually { onMain { control.currentMediaItem == null } }
                        } finally { onMain { control.release() } }
                    }
                    assertTrue("Platform Stop left a started service in the background", destroyed.await(8, TimeUnit.SECONDS))
                }
            } finally {
                onMain { context.stopService(android.content.Intent(context, ArchivePlaybackService::class.java)) }
                instrumentation.waitForIdleSync()
                LocalPlaybackFixture.configuration = null
                val personalName = libraryNameForTest(database)
                runBlocking { PersonalLibraries.takeForTest(personalName)?.close() }
                context.deleteDatabase(personalName)
                context.deleteDatabase(database)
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
            LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(fixture.source, database, destroyed::countDown)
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
                onMain { context.stopService(android.content.Intent(context, ArchivePlaybackService::class.java)) }
                instrumentation.waitForIdleSync()
                LocalPlaybackFixture.configuration = null
                val personalName = libraryNameForTest(database)
                runBlocking { PersonalLibraries.takeForTest(personalName)?.close() }
                context.deleteDatabase(personalName)
                context.deleteDatabase(database)
            }
        }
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
            val token = SessionToken(context, ComponentName(context, ArchivePlaybackService::class.java))
            val controller = onMain { MediaController.Builder(context, token).buildAsync() }.get(8, TimeUnit.SECONDS)
            try {
                onMain { controller.stop() }
                eventually { onMain { controller.currentMediaItem == null } }
            } finally {
                onMain { controller.release() }
            }
        }
    }

    private fun awaitMiniToggleLabel(label: String) {
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("archive-mini-toggle") and hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun tapMiniPlayerControl(activity: ActivityScenario<MainActivity>, tag: String) {
        var navigableArea: Rect? = null
        activity.onActivity { current ->
            val decor = current.window.decorView
            val navigation = checkNotNull(ViewCompat.getRootWindowInsets(decor))
                .getInsets(WindowInsetsCompat.Type.navigationBars())
            val (x, y) = IntArray(2).also(decor::getLocationOnScreen)
            navigableArea = Rect(
                (x + navigation.left).toFloat(), (y + navigation.top).toFloat(),
                (x + decor.width - navigation.right).toFloat(), (y + decor.height - navigation.bottom).toFloat(),
            )
        }

        val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        val hit = node.touchBoundsInRoot.translate(node.positionOnScreen - node.positionInRoot)
        val safe = checkNotNull(navigableArea)
        assertTrue("Mini-player touch bounds $hit cross the system navigation area; safe area is $safe",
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

    private fun seed(context: Context, db: String) {
        val namespace = PublicRadioArchive.NAMESPACE
        val station = Station(ArchiveId(namespace, "fixture-station"), "Testowa antena")
        val programme = Programme(ArchiveId(namespace, "fixture-programme"), station.id, "Testowa audycja")
        val episode = Episode(
            ArchiveId(namespace, "fixture-episode"), programme.id, "Sygnał testowy PRPlus",
            media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"),
        )
        val source = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                ArchiveReply.Page("synthetic-media", listOf(station, programme, episode), null)
        }
        ArchiveRepository(context, db).use { repository ->
            runBlocking { assertEquals(1L, repository.synchronize(source, RefreshMode.OBSERVATIONAL).counts.episodes) }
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
