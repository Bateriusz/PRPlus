package pl.prplus.archive

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import pl.prplus.archive.ui.ArchiveBrowserModel
import pl.prplus.archive.ui.ArchiveBrowserScreen
import pl.prplus.archive.ui.LocalArchiveBrowserData
import pl.prplus.archive.ui.theme.PRPlusTheme

class MainActivity : ComponentActivity() {
    private val browser by lazy {
        ViewModelProvider(this, viewModelFactory {
            initializer { ArchiveBrowserModel(LocalArchiveBrowserData(applicationContext), createSavedStateHandle()) }
        })[ArchiveBrowserModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) readShare(intent)
        setContent {
            PRPlusTheme { ArchiveBrowserScreen(browser) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readShare(intent)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) browser.pauseNetworkWork()
    }

    private fun readShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val text = try {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        } catch (_: RuntimeException) {
            // An exported Activity can receive malformed extras. Do not read any URI,
            // authentication or attached content, and never start a fetch here.
            null
        }
        text?.let(browser::openLink)
    }
}
