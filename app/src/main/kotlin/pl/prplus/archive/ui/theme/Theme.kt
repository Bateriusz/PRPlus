package pl.prplus.archive.ui.theme

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.core.content.edit

internal enum class Appearance {
    SYSTEM, DARK, LIGHT;

    fun useDarkPalette(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        DARK -> true
        LIGHT -> false
    }

    @Composable fun dark(): Boolean = useDarkPalette(isSystemInDarkTheme())
}

private const val LIGHT_SURFACE_ARGB = 0xFFF9F6F5.toInt()
private const val DARK_SURFACE_ARGB = 0xFF191919.toInt()

/** Android 8/9 use an explicit navigation scrim, unlike the auto contrast on Android 10+. */
internal fun legacyNavigationBackground(dark: Boolean) = if (dark) DARK_SURFACE_ARGB else LIGHT_SURFACE_ARGB

internal class AppearanceSettings(context: Context) {
    private val store = context.applicationContext.getSharedPreferences("prplus-appearance", Context.MODE_PRIVATE)
    fun read(): Appearance = Appearance.entries.firstOrNull { it.name == store.getString("mode", null) } ?: Appearance.DARK
    fun set(mode: Appearance) { store.edit { putString("mode", mode.name) } }
}

internal val SignalRed = Color(0xFFED1C24)

private val LightColors = lightColorScheme(
    primary = Color(0xFFAB1523), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDADD), onPrimaryContainer = Color(0xFF47000A),
    secondary = Color(0xFF75474B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDFE0), onSecondaryContainer = Color(0xFF342023),
    background = Color(LIGHT_SURFACE_ARGB), onBackground = Color(0xFF1C1919),
    surface = Color(LIGHT_SURFACE_ARGB), onSurface = Color(0xFF1C1919),
    surfaceVariant = Color(0xFFE9DEDE), onSurfaceVariant = Color(0xFF534849),
    surfaceContainer = Color(0xFFF0E9E8), surfaceContainerHigh = Color(0xFFEAE2E1),
    outline = Color(0xFF796A6B), outlineVariant = Color(0xFFCCBDBD),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF777C), onPrimary = Color(0xFF380006),
    primaryContainer = Color(0xFF51191E), onPrimaryContainer = Color(0xFFFFDADB),
    secondary = Color(0xFFE6B9BC), onSecondary = Color(0xFF401D22),
    secondaryContainer = Color(0xFF4C3033), onSecondaryContainer = Color(0xFFFADADD),
    background = Color(DARK_SURFACE_ARGB), onBackground = Color(0xFFF7F3F3),
    surface = Color(DARK_SURFACE_ARGB), onSurface = Color(0xFFF7F3F3),
    surfaceVariant = Color(0xFF363031), onSurfaceVariant = Color(0xFFD4C7C8),
    surfaceContainer = Color(0xFF252323), surfaceContainerHigh = Color(0xFF302D2D),
    outline = Color(0xFFAA989A), outlineVariant = Color(0xFF504748),
    inverseSurface = Color(0xFFF5F1EF), inverseOnSurface = Color(0xFF262122),
)

@Composable
internal fun PRPlusTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}
