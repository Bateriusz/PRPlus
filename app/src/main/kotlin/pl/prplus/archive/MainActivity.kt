package pl.prplus.archive

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.ActionMode
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import pl.prplus.archive.artwork.ArtworkController
import pl.prplus.archive.artwork.LocalArchiveArtwork
import pl.prplus.archive.artwork.artworkConfiguration
import pl.prplus.archive.playback.ArchivePlayerController
import pl.prplus.archive.playback.PlayerPanelRequest
import pl.prplus.archive.playback.SHOW_PLAYER
import pl.prplus.archive.playback.openAppArchive
import pl.prplus.archive.playback.openAppLibrary
import pl.prplus.archive.ui.ArchiveBrowserModel
import pl.prplus.archive.ui.ArchiveBrowserScreen
import pl.prplus.archive.ui.LocalArchiveBrowserData
import pl.prplus.archive.ui.LocalSearchTextMenu
import pl.prplus.archive.ui.SearchTextMenu
import pl.prplus.archive.ui.theme.AppearanceSettings
import pl.prplus.archive.ui.theme.PRPlusTheme
import pl.prplus.archive.ui.theme.legacyNavigationBackground

class MainActivity : ComponentActivity() {
    private val browser by lazy {
        ViewModelProvider(this, viewModelFactory {
            initializer {
                val personal = try { openAppLibrary(applicationContext) } catch (_: Exception) { null }
                ArchiveBrowserModel(
                    LocalArchiveBrowserData(applicationContext), createSavedStateHandle(), personal, hasLibrary = true,
                )
            }
        })[ArchiveBrowserModel::class.java]
    }

    private val artwork by lazy {
        ViewModelProvider(this, viewModelFactory {
            initializer { ArtworkController(applicationContext, openAppArchive(applicationContext), artworkConfiguration()) }
        })[ArtworkController::class.java]
    }

    private val playback by lazy { ArchivePlayerController(applicationContext) }
    private val searchTextMenu = SearchTextMenu()
    private var playerPanel by mutableStateOf(PlayerPanelRequest())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        playerPanel = PlayerPanelRequest(
            savedInstanceState?.getInt(PANEL_REVISION) ?: 0,
            savedInstanceState?.getBoolean(PANEL_SHOW) ?: false,
        )
        if (savedInstanceState == null) handleIntent(intent)
        val preferences = AppearanceSettings(applicationContext)
        val initial = preferences.read()
        val systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        updateSystemBars(initial.useDarkPalette(systemDark))
        setContent {
            var appearance by remember { mutableStateOf(initial) }
            val dark = appearance.dark()
            SideEffect { updateSystemBars(dark) }
            PRPlusTheme(dark) {
                CompositionLocalProvider(LocalSearchTextMenu provides searchTextMenu, LocalArchiveArtwork provides artwork) {
                    ArchiveBrowserScreen(browser, playback, playerPanel, appearance) { choice ->
                        preferences.set(choice)
                        appearance = choice
                    }
                }
            }
        }
    }

    override fun onActionModeStarted(mode: ActionMode) {
        super.onActionModeStarted(mode)
        searchTextMenu.modeStarted(mode)
    }

    override fun onActionModeFinished(mode: ActionMode) {
        searchTextMenu.modeFinished(mode)
        super.onActionModeFinished(mode)
    }

    @Suppress("DEPRECATION")
    private fun updateSystemBars(dark: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Activity's default old-API scrim was chosen using the OS mode.
            // Pair the PRPlus icon mode with the actual scrim on those devices.
            window.navigationBarColor = legacyNavigationBackground(dark)
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) window.navigationBarDividerColor = window.navigationBarColor
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        artwork.foreground(true)
        playback.connect()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(PANEL_REVISION, playerPanel.revision)
        outState.putBoolean(PANEL_SHOW, playerPanel.show)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        artwork.foreground(false)
        playback.disconnect()
        super.onStop()
        if (!isChangingConfigurations) browser.pauseNetworkWork()
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == SHOW_PLAYER) {
            playerPanel = PlayerPanelRequest(playerPanel.revision + 1, show = true)
            return
        }
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = try {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        } catch (_: RuntimeException) {
            // An exported Activity can receive malformed extras. Do not read any URI,
            // authentication or attached content, and never start a fetch here.
            null
        }
        if (text != null) {
            browser.openLink(text)
            playerPanel = PlayerPanelRequest(playerPanel.revision + 1, show = false)
        }
    }
    private companion object {
        const val PANEL_REVISION = "player-panel-revision"
        const val PANEL_SHOW = "player-panel-show"
    }
}
