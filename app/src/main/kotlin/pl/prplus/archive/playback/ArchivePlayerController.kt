package pl.prplus.archive.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.library.ResumeNotice

internal data class PlayerPanelRequest(val revision: Int = 0, val show: Boolean = false)

internal enum class PlayerPhase { EMPTY, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

internal data class ArchivePlayerState(
    val connected: Boolean = false,
    val episodeId: String? = null,
    val title: String = "",
    val programme: String = "",
    val programmeId: ArchiveId? = null,
    val station: String = "",
    val positionMs: Long = 0,
    val durationMs: Long? = null,
    val canSeek: Boolean = false,
    val playRequested: Boolean = false,
    val phase: PlayerPhase = PlayerPhase.EMPTY,
    val issue: PlaybackIssue? = null,
    val selectionFailed: Boolean = false,
    val connectionFailed: Boolean = false,
    val resumeNotice: ResumeNotice? = null,
    val programmeArtworkRef: String? = null,
    val episodeArtworkRef: String? = null,
    val stationId: ArchiveId? = null,
    val broadcastLocal: String? = null,
    val listedDurationSeconds: Long? = null,
    val description: String? = null,
)

/** Foreground activity control only; the Service owns the player and audio lifetime. */
@OptIn(UnstableApi::class)
internal class ArchivePlayerController(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(ArchivePlayerState())
    val state = _state.asStateFlow()
    private var connection: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var commandGeneration = 0L
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            publish()
            schedulePosition()
        }
    }
    private val pollPosition = object : Runnable {
        override fun run() {
            publish()
            schedulePosition()
        }
    }

    fun connect() {
        if (connection != null) return
        _state.value = _state.value.copy(connectionFailed = false)
        val pending = MediaController.Builder(app, SessionToken(app, ComponentName(app, ArchivePlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                    if (this@ArchivePlayerController.controller === controller) publish()
                }

                override fun onDisconnected(controller: MediaController) {
                    if (this@ArchivePlayerController.controller === controller) {
                        disconnect()
                        _state.value = _state.value.copy(connectionFailed = true)
                    }
                }
            })
            .buildAsync()
        connection = pending
        pending.addListener({
            if (connection === pending) {
                try {
                    val connected = pending.get()
                    controller = connected
                    connected.addListener(listener)
                    publish()
                    schedulePosition()
                } catch (_: Exception) {
                    connection = null
                    _state.value = _state.value.copy(connectionFailed = true)
                }
            }
        }, ContextCompat.getMainExecutor(app))
    }

    fun disconnect() {
        val flush = controller?.sendCustomCommand(FLUSH_LISTENING, Bundle.EMPTY)
        commandGeneration++
        handler.removeCallbacks(pollPosition)
        controller?.removeListener(listener)
        controller = null
        val pending = connection
        connection = null
        if (pending != null) {
            var released = false
            val release = Runnable {
                if (!released) {
                    released = true
                    MediaController.releaseFuture(pending)
                }
            }
            if (flush == null) release.run()
            else {
                // Give the service a bounded opportunity to capture the lifecycle
                // position before disposing the old Activity's connection.
                handler.postDelayed(release, 1_000L)
                flush.addListener({
                    handler.removeCallbacks(release)
                    release.run()
                }, ContextCompat.getMainExecutor(app))
            }
        }
        _state.value = _state.value.copy(connected = false)
    }

    fun play(episodeId: String) = command(PLAY_EPISODE, Bundle().apply { putString(EPISODE_KEY, episodeId) })
    fun retry() = command(RETRY_PLAYBACK)
    fun stop() = command(STOP_PLAYBACK)

    fun toggle() {
        val player = controller ?: return
        if (player.playerError != null) {
            retry()
        } else if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                player.currentMediaItem?.mediaId?.let(::play)
            } else player.play()
        }
    }

    fun seek(position: Long) {
        val player = controller ?: return
        if (player.isCurrentMediaItemSeekable && player.duration != C.TIME_UNSET &&
            player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        ) {
            player.seekTo(position.coerceIn(0, player.duration))
        }
    }

    private fun schedulePosition() {
        handler.removeCallbacks(pollPosition)
        if (controller?.isPlaying == true) handler.postDelayed(pollPosition, 350L)
    }

    private fun command(command: SessionCommand, args: Bundle = Bundle.EMPTY) {
        val active = controller ?: return
        val generation = ++commandGeneration
        _state.value = _state.value.copy(selectionFailed = false)
        val future = active.sendCustomCommand(command, args)
        future.addListener({
            if (controller === active && generation == commandGeneration) {
                val succeeded = runCatching { future.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                _state.value = _state.value.copy(selectionFailed = !succeeded)
                publish()
            }
        }, ContextCompat.getMainExecutor(app))
    }

    private fun publish() {
        val player = controller ?: return
        val playbackError = player.playerError
        val item = player.currentMediaItem
        val catalogue = item?.mediaMetadata?.extras
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 }
        _state.value = ArchivePlayerState(
            connected = true,
            episodeId = item?.mediaId,
            title = player.mediaMetadata.title?.toString().orEmpty(),
            programme = player.mediaMetadata.artist?.toString().orEmpty(),
            programmeId = catalogue?.getString(COVER_PROGRAMME_KEY)
                ?.let { runCatching { ArchiveId(PublicRadioArchive.NAMESPACE, it) }.getOrNull() },
            station = player.mediaMetadata.albumTitle?.toString().orEmpty(),
            stationId = catalogue?.getString(STATION_ID_KEY)
                ?.let { runCatching { ArchiveId(PublicRadioArchive.NAMESPACE, it) }.getOrNull() },
            programmeArtworkRef = catalogue?.getString(COVER_ARTWORK_KEY),
            episodeArtworkRef = catalogue?.getString(EPISODE_ARTWORK_KEY),
            broadcastLocal = catalogue?.getString(BROADCAST_LOCAL_KEY),
            listedDurationSeconds = catalogue?.getLong(LISTED_DURATION_KEY, -1L)?.takeIf { it >= 0 },
            description = item?.mediaMetadata?.description?.toString(),
            positionMs = player.currentPosition.coerceAtLeast(0),
            durationMs = duration,
            canSeek = item != null && duration != null && player.isCurrentMediaItemSeekable &&
                player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            playRequested = player.playWhenReady,
            phase = when {
                item == null -> PlayerPhase.EMPTY
                playbackError != null -> PlayerPhase.ERROR
                player.playbackState == Player.STATE_BUFFERING -> PlayerPhase.BUFFERING
                player.playbackState == Player.STATE_ENDED -> PlayerPhase.ENDED
                player.isPlaying -> PlayerPhase.PLAYING
                else -> PlayerPhase.PAUSED
            },
            issue = playbackError?.playbackIssue(),
            selectionFailed = _state.value.selectionFailed,
            resumeNotice = player.sessionExtras.getString(RESUME_NOTICE)?.let { value ->
                ResumeNotice.entries.firstOrNull { it.name == value }
            },
        )
    }
}

internal fun PlaybackException.playbackIssue(): PlaybackIssue {
    // A MediaController receives a serialized PlaybackException, without its original cause on some APIs.
    // Service-created typed causes are handled where available, and standard player error codes have a fallback.
    var detail: Throwable? = cause
    repeat(8) {
        val current = detail ?: return@repeat
        if (current is Mp3Fault) return current.issue
        detail = current.cause
    }
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> PlaybackIssue.TIMEOUT
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> PlaybackIssue.CONNECTION
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> PlaybackIssue.UNAVAILABLE
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> PlaybackIssue.BLOCKED
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> PlaybackIssue.NO_SEEK
        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> PlaybackIssue.UNSUPPORTED
        else -> PlaybackIssue.OTHER
    }
}
