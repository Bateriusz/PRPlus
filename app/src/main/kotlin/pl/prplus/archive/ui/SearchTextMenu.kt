package pl.prplus.archive.ui

import android.view.ActionMode
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalSearchTextMenu = staticCompositionLocalOf<SearchTextMenu?> { null }

/** Owns only the floating action mode created while this Activity's search editor is attached. */
internal class SearchTextMenu {
    private var attached = false
    private var focused = false
    private var active: ActionMode? = null

    fun attach() { attached = true }

    fun detach() {
        attached = false
        focusChanged(false)
    }

    fun focusChanged(value: Boolean) {
        focused = value
        if (!value) dismiss()
    }

    fun modeStarted(mode: ActionMode) {
        if (!attached || mode.type != ActionMode.TYPE_FLOATING) return
        if (!focused) {
            // A platform request may have been posted just before submission.
            mode.finish()
            return
        }
        if (active === mode) return
        val previous = active
        active = mode
        previous?.finish()
    }

    fun modeFinished(mode: ActionMode) {
        if (active === mode) active = null
    }

    private fun dismiss() {
        val mode = active
        active = null
        mode?.finish()
    }
}
