package pl.prplus.archive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Preserve the original carousel's visible cover (outer tile minus 2 x 8 dp).
// Compact shelf/row covers use this size from the same inset-adjusted viewport.
// The second cap only affects exceptionally narrow multi-window layouts.
internal fun archiveCoverSize(viewport: Dp): Dp =
    ((viewport * .43f).coerceIn(118.dp, 180.dp) - 16.dp)
        .coerceAtMost((viewport - 72.dp).coerceAtLeast(24.dp))

internal val LocalArchiveCoverSize = staticCompositionLocalOf { 148.dp }
internal val LocalArchiveHeroSize = staticCompositionLocalOf { 245.dp }

@Composable
internal fun ArchiveCoverViewport(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalArchiveCoverSize provides archiveCoverSize(maxWidth),
            LocalArchiveHeroSize provides archiveHeroSize((maxWidth - 40.dp).coerceAtLeast(1.dp)),
        ) {
            content()
        }
    }
}

/** Keep the artwork fixed; stack instead of squeezing it or the title in narrow layouts. */
@Composable
internal fun ArchiveCoverRow(
    coverSize: Dp = LocalArchiveCoverSize.current,
    gap: Dp = 12.dp,
    artwork: @Composable (Modifier) -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minTextWidth = 96.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth < coverSize + gap + minTextWidth) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                artwork(Modifier.size(coverSize).align(Alignment.CenterHorizontally))
                content()
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                artwork(Modifier.size(coverSize))
                Column(Modifier.weight(1f)) { content() }
            }
        }
    }
}
