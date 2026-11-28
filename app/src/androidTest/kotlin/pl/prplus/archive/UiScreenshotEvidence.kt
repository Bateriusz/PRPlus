package pl.prplus.archive

import android.content.Context
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry

/** Actual emulator pixels for synthetic app states only, not upstream pages or audio. */
internal fun saveUiScreenshot(name: String) {
    require(name in setOf(
        "home", "link-preview", "programme-complete", "player", "mini-player",
        "redesign-home-active", "redesign-catalogue", "redesign-catalogue-restored", "redesign-search-initial", "redesign-search-results",
        "redesign-programme", "redesign-favourites", "redesign-history", "redesign-full-player", "redesign-partial", "redesign-light",
        "artwork-home", "artwork-mini", "artwork-full", "artwork-fallback",
    ))
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        instrumentation.targetContext.openFileOutput("prplus-ui-$name.png", Context.MODE_PRIVATE).use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        screenshot.recycle()
    }
}
