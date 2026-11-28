package pl.prplus.archive

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import pl.prplus.archive.playback.ArchivePlayerController
import pl.prplus.archive.playback.PlayerPanelRequest
import pl.prplus.archive.playback.SHOW_PLAYER
import pl.prplus.archive.playback.openAppLibrary
import pl.prplus.archive.ui.ArchiveBrowserModel
import pl.prplus.archive.ui.ArchiveBrowserScreen
import pl.prplus.archive.ui.LocalArchiveBrowserData
import pl.prplus.archive.ui.theme.PRPlusTheme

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

    private val playback by lazy { ArchivePlayerController(applicationContext) }
    private var playerPanel by mutableStateOf(PlayerPanelRequest())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        playerPanel = PlayerPanelRequest(
            savedInstanceState?.getInt(PANEL_REVISION) ?: 0,
            savedInstanceState?.getBoolean(PANEL_SHOW) ?: false,
        )
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            PRPlusTheme { ArchiveBrowserScreen(browser, playback, playerPanel) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        playback.connect()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(PANEL_REVISION, playerPanel.revision)
        outState.putBoolean(PANEL_SHOW, playerPanel.show)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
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
