package pl.prplus.archive.ui

import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job

/** Owns the platform menu only while the search field owns focus. */
internal class SearchTextMenu {
    private var focused = false
    private var active: Job? = null

    fun focusChanged(value: Boolean) {
        focused = value
        if (!value) active?.cancel()
    }

    fun scoped(delegate: TextContextMenuProvider): TextContextMenuProvider = object : TextContextMenuProvider {
        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) = coroutineScope {
            // A queued selection request may arrive after IME submission or navigation.
            if (!focused) return@coroutineScope
            val session = coroutineContext.job
            active?.cancel()
            active = session
            try {
                // The public provider contract closes the actual menu on cancellation.
                delegate.showTextContextMenu(dataProvider)
            } finally {
                if (active === session) active = null
            }
        }
    }
}
