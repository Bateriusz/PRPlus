package pl.prplus.archive.ui

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.ActionMode
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Window
import androidx.annotation.OptIn
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.withKeyDown
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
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
import pl.prplus.archive.R
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.BroadcastTime
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PlaybackFixtureOwner
import pl.prplus.archive.playback.eventually
import pl.prplus.archive.playback.onMain
import pl.prplus.archive.playback.withPlaybackFixtureController
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.ui.theme.Appearance
import pl.prplus.archive.ui.theme.AppearanceSettings
import pl.prplus.archive.ui.theme.legacyNavigationBackground
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ArchiveRedesignUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun exploresRealArtworkShelvesGlobalSearchPersonalTabsAndPersistentAppearance() = fixture { server ->
        withMenuProbe {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                ui.onNodeWithTag("archive-settings").assertContentDescriptionEquals(context.getString(R.string.archive_settings))
                ui.onNodeWithTag("archive-search").assertContentDescriptionEquals(context.getString(R.string.archive_search))
                ui.onNodeWithTag("archive-tab-home").assertIsSelected()
                tapChecked(activity, "archive-tab-catalogue")
                ui.onNodeWithTag("archive-tab-catalogue").assertIsSelected()
                scrollTag("shelf:catalogue")
                ui.onNodeWithTag("tile:prp-08").assertIsNotDisplayed()
                saveUiScreenshot("redesign-catalogue")
                repeat(4) { ui.onNodeWithTag("shelf:catalogue").performTouchInput { swipeLeft() } }
                val lateTile = ui.onNodeWithTag("tile:prp-08").assertIsDisplayed()
                val before = catalogueRailPosition()
                val leftBefore = lateTile.fetchSemanticsNode().boundsInRoot.left
                assertTrue("The real swipes must move the shelf away from its start: $before", before > 1f)
                lateTile.performClick()
                show("Nocne studio 08")
                saveUiScreenshot("redesign-programme")
                tapChecked(activity, "archive-tab-home")
                ui.onNodeWithTag("archive-tab-home").assertIsSelected()
                tapChecked(activity, "archive-tab-catalogue")
                show("Nocne studio 08") // Catalogue retains its independent detail stack.
                pressBack()
                assertCatalogueViewport(before, leftBefore)
                saveUiScreenshot("redesign-catalogue-restored")
                activity.recreate()
                assertCatalogueViewport(before, leftBefore)
                ui.onNodeWithTag("station-chip:trzecia").performClick()
                ui.onNodeWithTag("station-chip:trzecia").assertIsSelected()
                val editor = NativeEditorProbe(activity)
                tapChecked(activity, "archive-search")
                ui.onNodeWithTag("archive-query").assertIsDisplayed()
                assertOneMenu("catalogue")
                saveUiScreenshot("redesign-search-initial")
                search("ROCKA KLASYKA WG WIERNIKA")
                scrollTag("row:wiernik")
                ui.onNodeWithTag("row:wiernik").assertIsDisplayed()
                search("rocka klasyka wedlug wiernika")
                scrollTag("row:wiernik")
                val imeMode = openNativeCopyMenu(editor, "before IME Search", requireIme = true)
                ui.onNodeWithTag("archive-query").performImeAction()
                awaitEditorClosed(editor, "after IME Search", imeMode, queryRemains = true)
                ui.onNodeWithTag("row:wiernik").assertIsDisplayed()
                saveUiScreenshot("redesign-search-results")
                search("strefa dread")
                scrollTag("row:dread")
                search("Zapiski z północy")
                scrollTag("row:beyond")
                val backMode = openNativeCopyMenu(editor, "before toolbar Back")
                tapChecked(activity, "archive-back")
                awaitEditorClosed(editor, "after toolbar Back", backMode)
                ui.onNodeWithTag("archive-query").assertDoesNotExist()
                tapChecked(activity, "archive-tab-home")
                ui.onNodeWithText("Katalog częściowy. Nie wszystkie audycje są ujęte w zapisanym katalogu.").assertDoesNotExist()
                tapChecked(activity, "archive-settings")
                scrollTag("archive-catalogue-status")
                tapChecked(activity, "archive-catalogue-status")
                show("Katalog częściowy. Nie wszystkie audycje są ujęte w zapisanym katalogu.")
                awaitEditorClosed(editor, "catalogue status capture", backMode)
                saveUiScreenshot("redesign-partial")
                tapChecked(activity, "archive-back")

                ui.onNodeWithTag("appearance-dark").assertIsSelected()
                assertChrome(activity, true)
                ui.onNodeWithTag("appearance-light").performClick().assertIsSelected()
                assertChrome(activity, false)
                activity.recreate()
                ui.onNodeWithTag("appearance-light").assertIsSelected()
                tapChecked(activity, "archive-back")
                ui.waitUntil(8_000) {
                    ui.onAllNodesWithTag("archive-tab-home").fetchSemanticsNodes().isNotEmpty() &&
                        ui.onAllNodesWithTag("archive-screen").fetchSemanticsNodes().isNotEmpty()
                }
                ui.onNodeWithTag("archive-tab-home").assertIsSelected()
                ui.onNodeWithTag("archive-screen").performScrollToIndex(0)
                ui.onNodeWithText(context.getString(R.string.archive_home_intro)).assertIsDisplayed()
                assertChrome(activity, false)
                awaitEditorClosed(editor, "Light Home capture", backMode)
                saveUiScreenshot("redesign-light")
                tapChecked(activity, "archive-settings")
                ui.onNodeWithTag("appearance-system").performClick().assertIsSelected()
                var systemDark = false
                activity.onActivity { current ->
                    systemDark = current.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                        Configuration.UI_MODE_NIGHT_YES
                }
                assertChrome(activity, systemDark)
                activity.recreate()
                ui.onNodeWithTag("appearance-system").assertIsSelected()
                assertTrue("Browse/theme/search never open the MP3", server.requests.isEmpty())
            }
        }
    }

    @Test
    fun miniPlayerShowsRealProgressAndArtworkAcrossBrowsingAndPlayerControls() = fixture { server ->
        val beforeHeaders = CountDownLatch(1)
        server.firstResponseGate = beforeHeaders
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                withPlaybackFixtureController(context) { control ->
                    openFirstArchiveEpisode(activity)
                    eventually { server.requests.isNotEmpty() && onMain { control.playbackState == Player.STATE_BUFFERING } }
                    ui.onNodeWithTag("archive-back").performClick()
                    ui.onNodeWithText(context.getString(R.string.player_buffering), useUnmergedTree = true).assertIsDisplayed()
                    assertEquals(ProgressBarRangeInfo.Indeterminate, miniProgress())
                    beforeHeaders.countDown()
                    eventually { onMain { control.isPlaying && control.currentPosition > 450 } }
                    ui.onNodeWithTag("archive-mini-art", useUnmergedTree = true).assertIsDisplayed()
                    val initial = requireNotNull(miniProgress()).current
                    eventually { (miniProgress()?.current ?: 0f) >= initial + .06f }

                    tapChecked(activity, "archive-mini-toggle")
                    eventually { onMain { !control.isPlaying } }
                    ui.onNodeWithTag("archive-full-player").assertDoesNotExist()
                    val paused = requireNotNull(miniProgress()).current
                    // Real device wall clock elapses while the actual Media3 item is paused.
                    SystemClock.sleep(480)
                    assertEquals(paused, requireNotNull(miniProgress()).current, .005f)
                    val savedTitle = ui.onNodeWithTag("archive-mini-time", useUnmergedTree = true).fetchSemanticsNode()
                        .config[SemanticsProperties.Text].single().text
                    assertTrue("Elapsed/total comes from actual audio: $savedTitle", savedTitle.matches(Regex("0:[0-9]{2} / 0:14")))
                    repeat(3) { ui.onNodeWithTag("archive-back").performClick() }
                    ui.onNodeWithTag("archive-screen").performScrollToIndex(0)
                    saveUiScreenshot("redesign-home-active")

                    tapChecked(activity, "archive-mini-open")
                    ui.onNodeWithTag("archive-full-art").assertIsDisplayed()
                    ui.onNodeWithTag("archive-player-seek").performScrollTo().assertIsDisplayed()
                    onMain { control.seekTo(6_200) }
                    eventually { onMain { abs(control.currentPosition - 6_200) < 300 } }
                    saveUiScreenshot("redesign-full-player")
                    assertOneMenu("home")
                    ui.onNodeWithTag("archive-mini-player").assertDoesNotExist()
                    // Changing tab from inside the full player must neither restart
                    // nor replace this actual, paused Media3 selection/seek position.
                    val mediaBefore = onMain { control.currentMediaItem?.mediaId }
                    tapChecked(activity, "archive-tab-history")
                    assertOneMenu("history")
                    ui.onNodeWithTag("archive-full-player").assertDoesNotExist()
                    ui.onNodeWithTag("archive-mini-player").assertIsDisplayed()
                    assertEquals(mediaBefore, onMain { control.currentMediaItem?.mediaId })
                    assertTrue(onMain { !control.isPlaying && abs(control.currentPosition - 6_200) < 300 })
                    tapChecked(activity, "archive-tab-home")
                    tapChecked(activity, "archive-mini-open")
                    ui.onNodeWithTag("archive-back").performClick()
                    eventually { abs((miniProgress()?.current ?: 0f) - (6_200f / 14_000)) < .04f }

                    tapChecked(activity, "archive-search")
                    search("Rocka klasyka wg Wiernika")
                    scrollTag("row:wiernik")
                    ui.onNodeWithTag("row:wiernik").performClick()
                    scrollTag("archive-programme-favourite")
                    ui.onNodeWithTag("archive-programme-favourite")
                        .assertContentDescriptionEquals(context.getString(R.string.library_add_favourite)).performClick()
                    ui.waitUntil(8_000) {
                        ui.onAllNodesWithTag("archive-programme-favourite").fetchSemanticsNodes().singleOrNull()
                            ?.config?.getOrNull(SemanticsProperties.ContentDescription) ==
                            listOf(context.getString(R.string.library_remove_favourite))
                    }
                    ui.onNodeWithTag("archive-back").performClick()
                    ui.onNodeWithTag("archive-back").performClick()
                    tapChecked(activity, "archive-tab-favourites")
                    scrollTag("personal:${PublicRadioArchive.NAMESPACE.value}:wiernik")
                    saveUiScreenshot("redesign-favourites")
                    tapChecked(activity, "archive-tab-history")
                    scrollTag("personal:${PublicRadioArchive.NAMESPACE.value}:audio")
                    saveUiScreenshot("redesign-history")

                    tapChecked(activity, "archive-search")
                    search("Strefa Dread")
                    scrollTag("row:dread")
                    ui.onNodeWithTag("row:dread").performClick()
                    scrollTag("row:second-audio")
                    ui.onNodeWithTag("row:second-audio").performClick()
                    scrollTag("playback-entry")
                    tapChecked(activity, "playback-entry")
                    eventually { onMain { control.currentMediaItem?.mediaId == "second-audio" && control.isPlaying } }
                    ui.onNodeWithTag("archive-back").performClick()
                    eventually { (miniProgress()?.current ?: 1f) < .24f }

                    onMain { control.seekTo(13_500) }
                    eventually { onMain { control.playbackState == Player.STATE_ENDED } }
                    ui.onNodeWithText(context.getString(R.string.player_ended), useUnmergedTree = true).assertIsDisplayed()
                    tapChecked(activity, "archive-mini-toggle")
                    eventually { onMain { control.isPlaying && control.currentPosition < 1_800 } }
                    tapChecked(activity, "archive-mini-open")
                    ui.onNodeWithText(context.getString(R.string.player_stop)).performScrollTo().performClick()
                    eventually { onMain { control.currentMediaItem == null } }
                    ui.onNodeWithTag("archive-mini-player").assertDoesNotExist()
                }
            }
        } finally { beforeHeaders.countDown() }
    }

    @Test
    fun unavailableMp3OffersRetryAndAChunkedStreamShowsAnHonestlyUnknownDuration() = fixture { server ->
        server.mode = LoopbackMp3.Mode.GONE
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            withPlaybackFixtureController(context) { control ->
                openFirstArchiveEpisode(activity)
                eventually { onMain { control.playerError != null } }
                val unavailable = context.getString(R.string.player_unavailable)
                ui.onNodeWithText(unavailable).performScrollTo().assertIsDisplayed()
                ui.onNodeWithTag("archive-back").performClick()
                ui.onNodeWithText(unavailable, useUnmergedTree = true).assertIsDisplayed()
                ui.onNodeWithTag("archive-mini-toggle").assertContentDescriptionEquals(context.getString(R.string.archive_retry))
                assertEquals("No implicit retry", 1, server.requests.size)

                server.mode = LoopbackMp3.Mode.UNKNOWN_DURATION
                tapChecked(activity, "archive-mini-toggle")
                eventually {
                    onMain { control.isPlaying && control.currentPosition > 200 && control.duration == C.TIME_UNSET }
                }
                val unknown = context.getString(R.string.player_duration_unknown)
                val reportsUnknown = hasText(unknown, substring = true)
                ui.onNode(hasTestTag("archive-mini-time") and reportsUnknown, useUnmergedTree = true)
                    .assertIsDisplayed()
                ui.onNode(hasTestTag("archive-episode-time") and reportsUnknown, useUnmergedTree = true)
                    .performScrollTo().assertIsDisplayed()
                ui.onNodeWithTag("archive-episode-seek").assertDoesNotExist()
                assertNull("Unknown is neither determinate nor buffering", miniProgress())
                tapChecked(activity, "archive-mini-open")
                ui.onNode(hasTestTag("archive-full-time") and reportsUnknown).performScrollTo().assertIsDisplayed()
                ui.onNodeWithTag("archive-player-seek").assertDoesNotExist()
                ui.onNodeWithText(context.getString(R.string.player_stop)).performScrollTo().performClick()
                eventually { onMain { control.currentMediaItem == null } }
                assertEquals(listOf(0L, 0L), server.requests.map { it.second })
                ui.onNodeWithTag("archive-mini-player").assertDoesNotExist()
            }
        }
    }

    @Test
    fun nestedSearchStationEpisodeAndBackRestoreOneMenuPerTab() = fixture { audio ->
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            assertOneMenu("home")
            scrollTag("station-chip:trzecia")
            ui.onNodeWithTag("station-chip:trzecia").performClick()
            scrollTag("archive-station-art")
            assertOneMenu("home")
            tapChecked(activity, "archive-search")
            search("Rocka klasyka wg Wiernika")
            scrollTag("row:wiernik")
            tapChecked(activity, "row:wiernik")
            assertOneMenu("home")
            scrollTag("row:audio")
            tapChecked(activity, "row:audio")
            scrollTag("playback-entry")
            assertOneMenu("home")
            tapChecked(activity, "archive-tab-favourites")
            assertOneMenu("favourites")
            activity.recreate()
            tapChecked(activity, "archive-tab-home")
            scrollTag("playback-entry")
            assertOneMenu("home")
            // The route already present beneath programme/episode is reused: one
            // Back returns to the station, not a duplicate query or another episode.
            tapChecked(activity, "archive-search")
            ui.onNodeWithTag("archive-query").assertIsDisplayed()
            pressBack()
            scrollTag("archive-station-art")
            assertOneMenu("home")
            tapChecked(activity, "archive-tab-home")
            ui.onNodeWithTag("archive-settings").assertIsDisplayed()
            assertOneMenu("home")
            assertTrue("Navigating never starts an MP3", audio.requests.isEmpty())
        }
    }

    private fun assertOneMenu(selected: String) {
        // onNodeWithTag also rejects duplicate shell containers/tagged controls.
        ui.onNodeWithTag("archive-tabs").assertIsDisplayed()
        for (tab in listOf("home", "catalogue", "favourites", "history")) {
            val node = ui.onNodeWithTag("archive-tab-$tab").assertIsDisplayed()
            if (tab == selected) node.assertIsSelected() else node.assertIsNotSelected()
        }
    }

    private fun assertCatalogueViewport(expectedScroll: Float, expectedLeft: Float) {
        // A route can switch before its async catalogue read finishes. Await
        // the mounted shelf only; never scroll it to find the restored card.
        ui.waitUntil(8_000) {
            ui.onAllNodesWithTag("shelf:catalogue").fetchSemanticsNodes().any { it.boundsInRoot.height > 0f }
        }
        val after = catalogueRailPosition()
        assertEquals("Catalogue must restore the previously swiped horizontal viewport", expectedScroll, after, .02f)
        val leftAfter = ui.onNodeWithTag("tile:prp-08").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left
        assertEquals("The same late card must retain its measured left edge", expectedLeft, leftAfter, 2f)
    }

    private fun catalogueRailPosition(): Float =
        ui.onNodeWithTag("shelf:catalogue").fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()

    private fun miniProgress(): ProgressBarRangeInfo? =
        ui.onAllNodesWithTag("archive-mini-progress").fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.ProgressBarRangeInfo)

    @Test
    fun compactGesturalLayoutKeepsTabsAndMiniPlayerTouchableAboveSystemAndIme() = fixture { server ->
        val gesture = "com.android.internal.systemui.navbar.gestural"
        val threeButton = "com.android.internal.systemui.navbar.threebutton"
        val emulator = Build.VERSION.SDK_INT >= 30 && shell("getprop ro.kernel.qemu").trim() == "1"
        val initialNav = if (emulator) shell("settings get secure navigation_mode").trim() else ""
        val initialFont = if (emulator) shell("settings get system font_scale").trim() else ""
        try {
            if (emulator) {
                toggleNavigation(gesture, expected = "2")
                shell("settings put system font_scale 1.40")
            }
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                if (emulator) {
                    eventually {
                        var scaled = false
                        activity.onActivity { scaled = it.resources.configuration.fontScale >= 1.39f }
                        scaled
                    }
                }
                tapChecked(activity, "archive-tab-catalogue")
                tapChecked(activity, "archive-tab-home")
                openFirstArchiveEpisode(activity)
                ui.onNodeWithTag("archive-full-player").assertIsDisplayed()
                eventually { server.requests.isNotEmpty() }
                ui.onNodeWithTag("archive-back").performClick()
                repeat(3) { ui.onNodeWithTag("archive-back").performClick() }
                tapChecked(activity, "archive-mini-toggle")
                tapChecked(activity, "archive-search")
                ui.onNodeWithTag("archive-query").assertIsDisplayed().performClick()
                assertOneMenu("home")
                awaitIme(activity)
                tapChecked(activity, "archive-mini-open", checkIme = true)
                ui.onNodeWithTag("archive-full-player").assertIsDisplayed()
                ui.onNodeWithTag("archive-back").performClick()
                ui.onNodeWithTag("archive-query").performImeAction()
                ui.onNodeWithTag("archive-back").performClick()
                tapChecked(activity, "archive-tab-favourites")
                if (emulator) {
                    // Same measured hit rectangles, independently with the thicker navbar.
                    toggleNavigation(threeButton, expected = "0")
                    tapChecked(activity, "archive-mini-open")
                    ui.onNodeWithTag("archive-full-player").assertIsDisplayed()
                    ui.onNodeWithTag("archive-back").performClick()
                    rotate(activity, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                    tapChecked(activity, "archive-mini-open")
                    ui.onNodeWithTag("archive-full-player").assertIsDisplayed()
                    rotate(activity, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                    ui.onNodeWithTag("archive-full-player").assertIsDisplayed()
                }
            }
        } finally {
            if (emulator) {
                if (initialNav == "2") toggleNavigation(gesture, expected = "2")
                if (initialNav == "0") toggleNavigation(threeButton, expected = "0")
                if (initialFont == "null") shell("settings delete system font_scale")
                else if (initialFont.matches(Regex("[0-9]+(\\.[0-9]+)?"))) shell("settings put system font_scale $initialFont")
            }
        }
    }

    private fun rotate(activity: ActivityScenario<MainActivity>, requested: Int, expected: Int) {
        activity.onActivity { it.requestedOrientation = requested }
        eventually {
            var actual = Configuration.ORIENTATION_UNDEFINED
            activity.onActivity { actual = it.resources.configuration.orientation }
            actual == expected
        }
    }

    private fun search(value: String) {
        val field = ui.onNodeWithTag("archive-query")
        field.performTouchInput { click() }
        field.performKeyInput {
            withKeyDown(Key.CtrlLeft) { pressKey(Key.A) }
            pressKey(Key.Backspace)
        }
        field.performTextInput(value)
        field.performImeAction()
    }

    private class NativeEditorProbe(val activity: ActivityScenario<MainActivity>) {
        val started = CopyOnWriteArrayList<Int>()
        val finished = CopyOnWriteArrayList<Int>()

        init {
            activity.onActivity { current ->
                val original = checkNotNull(current.window.callback)
                // Instrumentation observes only. Forward both callbacks unchanged;
                // the real Activity owns dismissal and platform interactions.
                current.window.callback = object : Window.Callback by original {
                    override fun onActionModeStarted(mode: ActionMode) {
                        if (mode.type == ActionMode.TYPE_FLOATING) started += System.identityHashCode(mode)
                        original.onActionModeStarted(mode)
                    }

                    override fun onActionModeFinished(mode: ActionMode) {
                        if (mode.type == ActionMode.TYPE_FLOATING) finished += System.identityHashCode(mode)
                        original.onActionModeFinished(mode)
                    }
                }
            }
        }
    }

    private fun openNativeCopyMenu(editor: NativeEditorProbe, phase: String, requireIme: Boolean = false): Int {
        val previous = editor.started.size
        var snapshot: EditorSnapshot? = null
        var activeMode: Int? = null
        try {
            val field = ui.onNodeWithTag("archive-query")
            field.performTouchInput { click() }
            field.assertIsFocused().performTouchInput {
                longClick(Offset(center.x * .45f, center.y))
            }
            eventually {
                val current = editorSnapshot(editor)
                snapshot = current
                activeMode = current.started.drop(previous).lastOrNull { it !in current.finished }
                activeMode != null && current.queryFocused == true && (!requireIme || current.imeVisible) &&
                    current.menus.any { it.labels.size >= 2 }
            }
        } catch (error: AssertionError) {
            throw editorFailure(phase, activeMode, snapshot ?: runCatching { editorSnapshot(editor) }.getOrNull(), error)
        }
        return checkNotNull(activeMode)
    }

    private fun awaitEditorClosed(editor: NativeEditorProbe, phase: String, mode: Int, queryRemains: Boolean = false) {
        var closedSince: Long? = null
        var snapshot: EditorSnapshot? = null
        try {
            eventually {
                val now = SystemClock.uptimeMillis()
                val current = editorSnapshot(editor)
                snapshot = current
                val focusEnded = if (queryRemains) current.queryFocused == false else current.queryFocused == null
                val closed = mode in current.finished && focusEnded && !current.imeVisible &&
                    current.menus.none { it.labels.size >= 2 }
                if (!closed) closedSince = null
                else if (closedSince == null) closedSince = now
                closedSince?.let { now - it >= 220 } == true
            }
        } catch (error: AssertionError) {
            throw editorFailure(phase, mode, snapshot, error)
        }
    }

    private data class EditingWindow(val id: Int, val packageName: String?, val labels: List<String>)
    private data class EditorSnapshot(
        val queryFocused: Boolean?,
        val imeVisible: Boolean,
        val started: List<Int>,
        val finished: List<Int>,
        val menus: List<EditingWindow>,
    )

    private fun editorSnapshot(editor: NativeEditorProbe): EditorSnapshot {
        val automation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        val names = listOf(android.R.string.cut, android.R.string.copy, android.R.string.selectAll).map(context::getString)
        val roots = (automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow))
            .distinctBy { it.windowId }
        val menus = roots.mapNotNull { root ->
            val labels = names.filter { name ->
                root.findAccessibilityNodeInfosByText(name).any {
                    it.isVisibleToUser && (it.text?.toString() == name || it.contentDescription?.toString() == name)
                }
            }
            if (labels.isEmpty()) null else EditingWindow(root.windowId, root.packageName?.toString(), labels)
        }
        val focus = ui.onAllNodesWithTag("archive-query").fetchSemanticsNodes().singleOrNull()
            ?.config?.getOrNull(SemanticsProperties.Focused)
        var ime = false
        editor.activity.onActivity { current ->
            ime = ViewCompat.getRootWindowInsets(current.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return EditorSnapshot(focus, ime, editor.started.toList(), editor.finished.toList(), menus)
    }

    private fun editorFailure(phase: String, mode: Int?, snapshot: EditorSnapshot?, cause: AssertionError): AssertionError {
        runCatching {
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                context.openFileOutput("prplus-search-menu-diagnostic.png", Context.MODE_PRIVATE).use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { bitmap.recycle() }
        }.onFailure(cause::addSuppressed)
        return AssertionError("$phase: expected native action-mode identity=$mode; editor=$snapshot", cause)
    }

    private fun withMenuProbe(block: () -> Unit) {
        val automation = instrumentation.uiAutomation
        val flags = automation.serviceInfo.flags
        automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        try { block() } finally {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = flags }
        }
    }

    private fun openFirstArchiveEpisode(activity: ActivityScenario<MainActivity>) {
        tapChecked(activity, "archive-search")
        search("Rocka klasyka wg Wiernika")
        scrollTag("row:wiernik")
        tapChecked(activity, "row:wiernik")
        scrollTag("row:audio")
        tapChecked(activity, "row:audio")
        scrollTag("playback-entry")
        tapChecked(activity, "playback-entry")
    }

    private fun scrollTag(tag: String) = scrollTo { ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag)) }
    private fun show(text: String) {
        scrollTo { ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text)) }
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    private fun scrollTo(action: () -> Unit) {
        ui.waitUntil(8_000) {
            try { action(); true } catch (_: AssertionError) { false }
        }
    }

    private fun pressBack() { shell("input keyevent KEYCODE_BACK") }

    @Suppress("DEPRECATION")
    private fun assertChrome(activity: ActivityScenario<MainActivity>, expectedDark: Boolean) {
        activity.onActivity {
            val bar = WindowCompat.getInsetsController(it.window, it.window.decorView)
            assertEquals("Status icons must follow the in-app theme", !expectedDark, bar.isAppearanceLightStatusBars)
            assertEquals("Navigation icons must follow the in-app theme", !expectedDark, bar.isAppearanceLightNavigationBars)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                assertEquals("Legacy navbar scrim and icons must follow the same theme",
                    legacyNavigationBackground(expectedDark), it.window.navigationBarColor)
            }
        }
    }

    private fun awaitIme(activity: ActivityScenario<MainActivity>) = eventually {
        var visible = false
        activity.onActivity { visible = ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        visible
    }

    private fun tapChecked(activity: ActivityScenario<MainActivity>, tag: String, checkIme: Boolean = false) {
        val target = ui.onNodeWithTag(tag).assertIsDisplayed()
        var lastGeometry = "no focused window with delivered insets"
        var point: Offset? = null
        val minimum = 48 * context.resources.displayMetrics.density
        try {
            ui.waitUntil(8_000) {
                val node = target.fetchSemanticsNode()
                activity.onActivity { current ->
                    val screen = UiDisplayGeometry.read(current, node)
                    if (screen != null) {
                        val hit = screen.onScreen(node.touchBoundsInRoot)
                        val safe = screen.safe
                        lastGeometry = "$tag hit=$hit; safe=$safe; minimum=$minimum; ime=${screen.imeVisible}; ${screen.diagnostics}"
                        // Insets are asynchronous when SystemUI switches nav overlay, rotates,
                        // or opens the keyboard; wait for the actual hit area to be laid out.
                        if ((!checkIme || screen.imeVisible) && hit.width + 1 >= minimum && hit.height + 1 >= minimum &&
                            hit.left >= safe.left && hit.top >= safe.top && hit.right <= safe.right && hit.bottom <= safe.bottom
                        ) point = hit.center
                    }
                }
                point != null
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(lastGeometry, failure)
        }
        val hit = checkNotNull(point)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, hit.x, hit.y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                assertTrue("Actual screen touch $tag", instrumentation.uiAutomation.injectInputEvent(event, true))
            } finally { event.recycle() }
        }
    }

    private fun toggleNavigation(packageName: String, expected: String) {
        shell("cmd overlay enable-exclusive --category --user current $packageName")
        eventually { shell("settings get secure navigation_mode").trim() == expected }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun fixture(test: (LoopbackMp3) -> Unit) {
        val database = "prp10-ui-${UUID.randomUUID()}.db"
        val appearance = AppearanceSettings(context)
        val previous = appearance.read()
        appearance.set(Appearance.DARK)
        LoopbackMp3().use { server ->
            val station = Station(id("trzecia"), "Trójka")
            val another = Station(id("czwarta"), "Czwórka")
            val wiernik = Programme(id("wiernik"), station.id, "Rocka klasyka według Wiernika")
            val dread = Programme(id("dread"), another.id, "Strefa Dread")
            val beyond = Programme(id("beyond"), another.id, "Zapiski z północy")
            val samples = (1..8).map { n -> Programme(id("prp-%02d".format(n)), station.id, "Nocne studio %02d".format(n)) }
            val episode = Episode(id("audio"), wiernik.id, "Sygnał testowy z archiwum",
                broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 4, 5, 21, 0)),
                durationSeconds = 14, media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}"))
            val second = episode.copy(
                id = id("second-audio"), programme = dread.id, title = "Drugi sygnał testowy",
                broadcastTime = BroadcastTime.Local(LocalDateTime.of(2024, 4, 3, 21, 0)),
            )
            val source = object : ArchiveSource {
                override val namespace = PublicRadioArchive.NAMESPACE
                override suspend fun fetch(request: ArchiveRequest) =
                    ArchiveReply.Page("prp10-artwork", listOf(station, another, wiernik, dread, beyond, episode, second) + samples, null)
            }
            ArchiveRepository(context, database).use { runBlocking { it.synchronize(source, RefreshMode.OBSERVATIONAL) } }
            val owner = PlaybackFixtureOwner(context)
            owner.install(LocalPlaybackFixture.Configuration(server.source, database))
            try { test(server) } finally {
                try { owner.closeAndDelete(database) } finally { appearance.set(previous) }
            }
        }
    }

    private fun id(key: String) = ArchiveId(PublicRadioArchive.NAMESPACE, key)
}
