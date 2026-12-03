package pl.prplus.archive

import android.content.Context
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry

/** Actual emulator pixels for synthetic app states only, not upstream pages or audio. */
internal fun saveUiScreenshot(name: String) {
    check(saveUiScreenshotIf(name) { true })
}

/** Save only the accepted raw compositor frame, not a second screenshot. */
internal fun saveUiScreenshotIf(name: String, accept: (Bitmap) -> Boolean): Boolean {
    val prp15 = setOf("home", "trojka", "czworka", "programme", "episode", "player", "navigation-cache")
        .flatMap { scene -> listOf("prp15-before-$scene", "prp15-after-$scene") }
    require(name in prp15 || name in setOf(
        "home", "startup-directory-index", "startup-home-episode-index", "link-preview", "programme-complete", "selected-programme-source", "player", "mini-player",
        "redesign-home-active", "redesign-catalogue", "redesign-catalogue-restored", "redesign-search-initial", "redesign-search-results",
        "redesign-programme", "redesign-favourites", "redesign-history", "redesign-full-player", "redesign-partial", "redesign-light",
        "artwork-home", "artwork-catalogue", "artwork-mini", "artwork-full", "artwork-dread-full", "artwork-fallback", "artwork-light", "station-logo-home",
        "artwork-display-diagnostic", "mini-touch-diagnostic",
        "prp14-episode-list", "prp14-episode-detail", "prp14-full-player",
    ))
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        if (!accept(screenshot)) return false
        instrumentation.targetContext.openFileOutput("prplus-ui-$name.png", Context.MODE_PRIVATE).use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        return true
    } finally {
        screenshot.recycle()
    }
}
