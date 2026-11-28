package pl.prplus.archive.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF275B52),
    onPrimary = Color.White,
    background = Color(0xFFF8FAF8),
    onBackground = Color(0xFF14231E),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA4DACB),
    onPrimary = Color(0xFF08372E),
    background = Color(0xFF141D1B),
    onBackground = Color(0xFFE2EEE8),
)

@Composable
internal fun PRPlusTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
