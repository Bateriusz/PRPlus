package pl.prplus.archive.artwork

import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import pl.prplus.archive.R
import pl.prplus.archive.catalog.ArchiveId

internal val LocalArchiveArtwork = compositionLocalOf<ArtworkController?> { null }

@Composable
internal fun PublisherArtwork(programme: ArchiveId, pixels: Int, visible: Boolean, modifier: Modifier, fit: Boolean, showCredit: Boolean) {
    val controller = LocalArchiveArtwork.current ?: return
    val state by controller.state.collectAsState()
    var bitmap by remember(programme, state.revision) { mutableStateOf<RenderedArtwork?>(null) }
    LaunchedEffect(programme, pixels, visible, state.enabled, state.foreground, state.revision, state.clearing) {
        if (visible && pixels > 0 && state.enabled && !state.clearing) bitmap = controller.bitmap(programme, pixels)
    }
    if (state.enabled && !state.clearing) bitmap?.let { art ->
        Box(modifier) {
            Image(
                art.bitmap.asImageBitmap(), contentDescription = null,
                modifier = Modifier.matchParentSize().testTag("publisher-art:${programme.sourceKey}"),
                contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
            )
            if (showCredit) art.credit?.let { credit ->
                Surface(
                    modifier = Modifier.align(Alignment.BottomCenter).padding(3.dp),
                    color = Color.Black.copy(alpha = .82f), shape = RoundedCornerShape(4.dp),
                ) {
                    Text(stringResource(R.string.artwork_credit, credit), color = Color.White,
                        style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp))
                }
            }
        }
    }
}

@Composable
internal fun ArtworkSettings() {
    val controller = LocalArchiveArtwork.current ?: return
    val state by controller.state.collectAsState()
    var consent by remember { mutableStateOf(false) }
    if (consent) AlertDialog(
        onDismissRequest = { consent = false },
        title = { Text(stringResource(R.string.artwork_settings)) },
        text = { Text(stringResource(R.string.artwork_consent)) },
        confirmButton = { TextButton(onClick = { consent = false; controller.enabled(true) }) { Text(stringResource(R.string.artwork_enable)) } },
        dismissButton = { TextButton(onClick = { consent = false }) { Text(stringResource(R.string.library_cancel)) } },
    )
    Text(stringResource(R.string.artwork_settings), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(if (state.sourceAvailable) R.string.artwork_setting_help else R.string.artwork_no_permission))
    if (state.sourceAvailable) {
        val switchLabel = stringResource(R.string.artwork_settings)
        Switch(
            checked = state.enabled, enabled = state.consentReady,
            onCheckedChange = { if (it) consent = true else controller.enabled(false) },
            modifier = Modifier.testTag("artwork-consent").semantics { contentDescription = switchLabel },
        )
        TextButton(
            onClick = controller::refresh, enabled = state.enabled && state.foreground && !state.scanning && !state.clearing,
            modifier = Modifier.heightIn(min = 48.dp).testTag("artwork-refresh"),
        ) { Text(stringResource(R.string.artwork_refresh)) }
        if (state.scanning) {
            LinearProgressIndicator()
            TextButton(onClick = controller::cancelScan, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.archive_stop)) }
        }
        state.scan?.takeIf { it.checked > 0 || it.failure != null }?.let { scan ->
            Text(
                stringResource(R.string.artwork_progress, scan.checked, scan.located, scan.missing, scan.rejected),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (scan.failure != null) Text(stringResource(R.string.artwork_refresh_issue))
            else if (!scan.complete) Text(stringResource(R.string.artwork_resume))
        }
    }
    TextButton(
        onClick = controller::clear, enabled = !state.clearing,
        modifier = Modifier.heightIn(min = 48.dp).testTag("artwork-clear"),
    ) { Text(stringResource(R.string.artwork_clear)) }
    if (state.localFailure) Text(stringResource(R.string.artwork_refresh_issue))
}

@Composable
internal fun ArtworkSource(programme: ArchiveId?) {
    if (programme == null) return
    val controller = LocalArchiveArtwork.current ?: return
    val context = LocalContext.current
    var link by remember(programme) { mutableStateOf<String?>(null) }
    var launchFailed by remember(programme) { mutableStateOf(false) }
    LaunchedEffect(programme) { link = controller.officialProgramme(programme) }
    link?.let { url ->
        TextButton(
            onClick = {
                launchFailed = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }.isFailure
            },
            modifier = Modifier.heightIn(min = 48.dp).testTag("artwork-programme-source"),
        ) { Text(stringResource(R.string.artwork_source)) }
    }
    if (launchFailed) Text(stringResource(R.string.artwork_source_error))
}
