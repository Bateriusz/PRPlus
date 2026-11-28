package pl.prplus.archive.playback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R
import pl.prplus.archive.library.ResumeNotice
import java.util.Locale

@Composable
internal fun ArchiveMiniPlayer(state: ArchivePlayerState, playback: ArchivePlayerController, open: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth().testTag("archive-mini-player"),
    ) {
        // The custom bottom bar must include its own system navigation inset.
        // Scaffold will account for its full measured height only while it is present.
        Column(Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Text(
                state.title.ifBlank { stringResource(R.string.player_title) },
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                TextButton(onClick = open, modifier = Modifier.heightIn(min = 48.dp).testTag("archive-mini-open")) {
                    Text(stringResource(R.string.player_open))
                }
                TextButton(
                    onClick = playback::toggle, enabled = state.connected,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("archive-mini-toggle"),
                ) {
                    Text(stringResource(state.toggleLabel()))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullArchivePlayer(state: ArchivePlayerState, playback: ArchivePlayerController, close: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.player_title), Modifier.semantics { heading() }) },
                navigationIcon = {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.archive_back))
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp)
                .testTag("archive-full-player"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.connectionFailed) {
                Text(stringResource(R.string.player_connection_error), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = playback::connect) { Text(stringResource(R.string.archive_retry)) }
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
            Text(state.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (state.programme.isNotBlank()) Text(state.programme)
            if (state.station.isNotBlank() && state.station != state.programme) Text(state.station)
            Text(
                stringResource(state.statusLabel()),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = if (state.phase == PlayerPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            state.resumeNotice?.let {
                val label = if (it == ResumeNotice.RESTARTED_NO_SEEK) R.string.library_restart_no_seek else R.string.library_restart_changed
                Text(stringResource(label), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            if (state.phase == PlayerPhase.BUFFERING) LinearProgressIndicator(Modifier.fillMaxWidth())
            val duration = state.durationMs?.takeIf { it > 0 }
            if (state.canSeek && duration != null) {
                var slide by remember(state.episodeId, duration) { mutableStateOf<Float?>(null) }
                val seekLabel = stringResource(R.string.player_seek)
                Slider(
                    value = slide ?: (state.positionMs.toDouble() / duration).toFloat().coerceIn(0f, 1f),
                    onValueChange = { slide = it },
                    onValueChangeFinished = {
                        slide?.let { playback.seek((it * duration).toLong()) }
                        slide = null
                    },
                    modifier = Modifier.testTag("archive-player-seek").semantics { contentDescription = seekLabel },
                    enabled = state.connected && state.phase != PlayerPhase.ERROR,
                )
            } else if (state.phase in setOf(PlayerPhase.PLAYING, PlayerPhase.PAUSED, PlayerPhase.ENDED)) {
                Text(stringResource(R.string.player_non_seekable))
            }
            Text(
                stringResource(
                    R.string.player_position,
                    playbackTime(state.positionMs),
                    duration?.let(::playbackTime) ?: stringResource(R.string.player_duration_unknown),
                ),
            )
            Spacer(Modifier.size(4.dp))
            Button(
                onClick = playback::toggle, enabled = state.connected,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive-player-toggle"),
            ) { Text(stringResource(state.toggleLabel())) }
            TextButton(onClick = { playback.stop(); close() }, enabled = state.connected, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.player_stop))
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

private fun playbackTime(ms: Long): String {
    val seconds = ms / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
