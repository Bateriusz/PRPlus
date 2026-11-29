package pl.prplus.archive

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsNode
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** Geometry for raw compositor pixels and InputDispatcher (display coordinates, not window coordinates). */
internal data class UiDisplayGeometry(
    val safe: Rect,
    val rootOrigin: Offset,
    val imeVisible: Boolean,
    val diagnostics: String,
) {
    fun onScreen(rootBounds: Rect) = rootBounds.translate(rootOrigin)

    companion object {
        /** Read with the activity on its UI thread, after fetching the Compose node. */
        fun read(activity: Activity, node: SemanticsNode): UiDisplayGeometry? {
            val decor = activity.window.decorView
            val root = node.root as? View ?: return null
            if (!root.isAttachedToWindow || !root.isLaidOut || !root.hasWindowFocus() ||
                root.rootView !== decor || !node.layoutInfo.isPlaced
            ) return null
            val viewInsets = ViewCompat.getRootWindowInsets(root) ?: return null
            val mask = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            val window: android.graphics.Rect
            if (Build.VERSION.SDK_INT >= 30) {
                // Decor measurements can already exclude a system inset, particularly across a
                // nav/IME configuration change. WindowMetrics describes the whole window once.
                val metrics = activity.windowManager.currentWindowMetrics
                window = metrics.bounds
                val currentInsets = WindowInsetsCompat.toWindowInsetsCompat(metrics.windowInsets)
                val navigation = WindowInsetsCompat.Type.navigationBars()
                // Wait for this window's actual nav dispatch after a settings-overlay change.
                if (currentInsets.getInsets(navigation) != viewInsets.getInsets(navigation)) return null
            } else {
                val (x, y) = IntArray(2).also(decor::getLocationOnScreen)
                window = android.graphics.Rect(x, y, x + decor.width, y + decor.height)
            }
            // IME is window-token dependent; use insets actually dispatched to this root.
            val system = viewInsets.getInsets(mask)
            val origin = IntArray(2).also(root::getLocationOnScreen).let { Offset(it[0].toFloat(), it[1].toFloat()) }
            val safe = Rect(
                (window.left + system.left).toFloat(), (window.top + system.top).toFloat(),
                (window.right - system.right).toFloat(), (window.bottom - system.bottom).toFloat(),
            )
            return UiDisplayGeometry(safe, origin, viewInsets.isVisible(WindowInsetsCompat.Type.ime()),
                "window=$window; decor=${decor.width}x${decor.height}; root=${root.width}x${root.height}@$origin; insets=$system")
        }
    }
}
