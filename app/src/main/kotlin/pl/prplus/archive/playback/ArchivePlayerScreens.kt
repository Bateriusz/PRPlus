package pl.prplus.archive.playback

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R
import pl.prplus.archive.library.ResumeNotice
import pl.prplus.archive.ui.ArchiveArtwork
import pl.prplus.archive.ui.ArchiveCoverViewport
import pl.prplus.archive.ui.LocalArchiveCoverSize
import pl.prplus.archive.ui.ArchiveGlyph
import java.util.Locale

@Composable
internal fun ArchiveMiniPlayer(state: ArchivePlayerState, playback: ArchivePlayerController, open: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).testTag("archive-mini-player"),
    ) {
        Column {
            val track = Modifier.fillMaxWidth().height(3.dp).testTag("archive-mini-progress")
            val progressRed = MaterialTheme.colorScheme.primary
            if (state.connected && state.phase == PlayerPhase.BUFFERING) {
                LinearProgressIndicator(track, color = progressRed, trackColor = MaterialTheme.colorScheme.outlineVariant)
            } else {
                val progress = state.progressFraction()
                val idle = MaterialTheme.colorScheme.outlineVariant
                Canvas(if (progress == null) track else track.progressSemantics(progress)) {
                    drawRect(idle)
                    if (progress != null) drawRect(progressRed, size = Size(size.width * progress, size.height))
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 4.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val openDescription = stringResource(R.string.player_open)
                Row(
                    Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(14.dp))
                        .clickable(onClick = open, role = Role.Button)
                        .semantics { contentDescription = openDescription }.testTag("archive-mini-open")
                        .padding(horizontal = 5.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    ArchiveArtwork(state.programme.ifBlank { state.title }, Modifier.size(43.dp).testTag("archive-mini-art"), state.programmeId, state.programmeArtworkRef)
                    Column(Modifier.weight(1f)) {
                        Text(
                            state.title.ifBlank { stringResource(R.string.player_title) },
                            fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(playerPosition(state), Modifier.testTag("archive-mini-time"),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val secondary = when {
                            !state.connected -> stringResource(R.string.player_disconnected)
                            state.phase in listOf(PlayerPhase.BUFFERING, PlayerPhase.ERROR, PlayerPhase.ENDED) -> stringResource(state.statusLabel())
                            else -> state.programme
                        }
                        if (secondary.isNotBlank()) Text(
                            secondary, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.testTag("archive-mini-status"),
                            color = if (state.phase == PlayerPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val enabled = state.connected
                val buttonColor = MaterialTheme.colorScheme.inverseSurface
                val buttonTint = MaterialTheme.colorScheme.inverseOnSurface
                IconButton(
                    onClick = playback::toggle, enabled = enabled,
                    modifier = Modifier.size(48.dp).clip(CircleShape)
                        .background(if (enabled) buttonColor else buttonColor.copy(alpha = .25f)).testTag("archive-mini-toggle"),
                ) {
                    ArchiveGlyph(state.toggleIcon(), state.toggleLabel(), if (enabled) buttonTint else buttonTint.copy(alpha = .55f))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullArchivePlayer(state: ArchivePlayerState, playback: ArchivePlayerController, close: () -> Unit) {
    Scaffold(
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.player_title), Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = close, modifier = Modifier.testTag("archive-back")) {
                        ArchiveGlyph(R.drawable.prp_back, R.string.archive_back)
                    }
                },
            )
        },
    ) { padding ->
        ArchiveCoverViewport {
            Column(
                Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp)
                    .testTag("archive-full-player"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.connectionFailed) {
                    Text(stringResource(R.string.player_connection_error), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = playback::connect, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.archive_retry))
                    }
                }
                if (state.selectionFailed) {
                    Text(
                        stringResource(R.string.player_selection_error),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.episodeId == null) {
                    Text(stringResource(if (state.connected) R.string.player_empty else R.string.player_connecting))
                    return@Column
                }
                ArchiveArtwork(state.programme.ifBlank { state.title }, Modifier.size(LocalArchiveCoverSize.current).align(Alignment.CenterHorizontally).testTag("archive-full-art"), state.programmeId, state.programmeArtworkRef)
                Text(state.title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
                if (state.programme.isNotBlank()) Text(state.programme, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (state.station.isNotBlank() && state.station != state.programme) Text(state.station, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(if (state.connected) state.statusLabel() else R.string.player_disconnected),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (state.phase == PlayerPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                state.resumeNotice?.let {
                    val label = if (it == ResumeNotice.RESTARTED_NO_SEEK) R.string.library_restart_no_seek else R.string.library_restart_changed
                    Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                if (state.connected && state.phase == PlayerPhase.BUFFERING) LinearProgressIndicator(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary)
                val duration = state.durationMs?.takeIf { it > 0 }
                if (state.canSeek && duration != null) {
                    var slide by remember(state.episodeId, duration) { mutableStateOf<Float?>(null) }
                    val seekLabel = stringResource(R.string.player_seek)
                    Slider(
                        value = slide ?: state.progressFraction() ?: 0f,
                        onValueChange = { slide = it },
                        onValueChangeFinished = {
                            slide?.let { playback.seek((it * duration).toLong()) }
                            slide = null
                        },
                        modifier = Modifier.testTag("archive-player-seek").semantics { contentDescription = seekLabel },
                        enabled = state.connected && state.phase != PlayerPhase.ERROR,
                    )
                } else if (state.connected && state.phase in listOf(PlayerPhase.PLAYING, PlayerPhase.PAUSED, PlayerPhase.ENDED)) {
                    Text(stringResource(R.string.player_non_seekable))
                }
                Text(playerPosition(state), Modifier.testTag("archive-full-time"), style = MaterialTheme.typography.labelLarge)
                Button(
                    onClick = playback::toggle, enabled = state.connected,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive-player-toggle"),
                ) {
                    ArchiveGlyph(state.toggleIcon(), tint = MaterialTheme.colorScheme.onPrimary)
                    Text(stringResource(state.toggleLabel()), Modifier.padding(start = 8.dp))
                }
                TextButton(onClick = { playback.stop(); close() }, enabled = state.connected, modifier = Modifier.heightIn(min = 48.dp)) {
                    ArchiveGlyph(R.drawable.prp_stop, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.player_stop), Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

private fun ArchivePlayerState.toggleLabel(): Int = when {
    phase == PlayerPhase.ERROR -> R.string.archive_retry
    phase == PlayerPhase.ENDED -> R.string.player_replay
    playRequested -> R.string.player_pause
    else -> R.string.archive_play
}

private fun ArchivePlayerState.toggleIcon(): Int = when {
    phase == PlayerPhase.ERROR || phase == PlayerPhase.ENDED -> R.drawable.prp_replay
    playRequested -> R.drawable.prp_pause
    else -> R.drawable.prp_play
}

private fun ArchivePlayerState.statusLabel(): Int = when (phase) {
    PlayerPhase.EMPTY -> R.string.player_empty
    PlayerPhase.BUFFERING -> R.string.player_buffering
    PlayerPhase.PLAYING -> R.string.player_playing
    PlayerPhase.PAUSED -> R.string.player_paused
    PlayerPhase.ENDED -> R.string.player_ended
    PlayerPhase.ERROR -> when (issue) {
        PlaybackIssue.CONNECTION -> R.string.player_network_error
        PlaybackIssue.TIMEOUT -> R.string.player_timeout
        PlaybackIssue.UNAVAILABLE -> R.string.player_unavailable
        PlaybackIssue.UNSUPPORTED -> R.string.player_unsupported
        PlaybackIssue.BLOCKED -> R.string.player_blocked
        PlaybackIssue.NO_SEEK -> R.string.player_shift_failed
        else -> R.string.player_unknown_error
    }
}

internal fun ArchivePlayerState.progressFraction(): Float? {
    val total = durationMs?.takeIf { it > 0 } ?: return null
    return (positionMs.coerceIn(0L, total).toDouble() / total.toDouble()).toFloat()
}

@Composable
private fun playerPosition(state: ArchivePlayerState): String {
    val known = state.durationMs?.takeIf { it > 0 }
    val position = state.positionMs.coerceIn(0L, known ?: Long.MAX_VALUE)
    return stringResource(
        R.string.player_position,
        playbackTime(position), known?.let(::playbackTime) ?: stringResource(R.string.player_duration_unknown),
    )
}

private fun playbackTime(ms: Long): String {
    val seconds = ms / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
