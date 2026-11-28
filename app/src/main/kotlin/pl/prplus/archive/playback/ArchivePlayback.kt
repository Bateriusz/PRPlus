package pl.prplus.archive.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import pl.prplus.archive.MainActivity
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.Station

@OptIn(UnstableApi::class)
class ArchivePlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var repository: ArchiveRepository? = null
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val source by lazy(::createArchiveMp3Source)
    private var pendingSelection: ListenableFuture<SessionResult>? = null
    private var tryRanges = true
    private var onServiceDestroyed: () -> Unit = {}

    override fun onCreate() {
        super.onCreate()
        onServiceDestroyed = capturePlaybackServiceDestroyObserver()
        setForegroundServiceTimeoutMs(30_000L)
        repository = openAppArchive(applicationContext)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        val activity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).setAction(SHOW_PLAYER).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun stop() = endPlayback()
        }
        session = MediaSession.Builder(this, sessionPlayer).setSessionActivity(activity).setCallback(Commands()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        scope.cancel()
        pendingSelection?.cancel(false)
        session?.release()
        session = null
        player.release()
        repository?.close()
        repository = null
        super.onDestroy()
        onServiceDestroyed()
    }

    private inner class Commands : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val own = controller.uid == applicationInfo.uid
            val system = controller.isTrusted || session.isMediaNotificationController(controller)
            if (!own && !system) return MediaSession.ConnectionResult.reject()
            val commands = if (own) SessionCommands.Builder().add(PLAY_EPISODE).add(RETRY_PLAYBACK).add(STOP_PLAYBACK).build()
            else SessionCommands.Builder().build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(commands)
                .setAvailablePlayerCommands(PLAYBACK_COMMANDS)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (controller.uid != applicationInfo.uid) return result(SessionError.ERROR_PERMISSION_DENIED)
            if (customCommand.customAction == STOP_PLAYBACK.customAction) {
                endPlayback()
                return result(SessionResult.RESULT_SUCCESS)
            }
            if (customCommand.customAction == RETRY_PLAYBACK.customAction) {
                if (player.playerError == null || player.currentMediaItem == null) return result(SessionError.ERROR_INVALID_STATE)
                restartFailedItem()
                player.play()
                return result(SessionResult.RESULT_SUCCESS)
            }
            if (customCommand.customAction != PLAY_EPISODE.customAction) return result(SessionError.ERROR_NOT_SUPPORTED)
            val key = args.getString(EPISODE_KEY)?.takeIf { it.length in 1..256 }
                ?.let { runCatching { ArchiveId(PublicRadioArchive.NAMESPACE, it) }.getOrNull() }
                ?: return result(SessionError.ERROR_BAD_VALUE)
            val activeRepo = repository ?: return result(SessionError.ERROR_INVALID_STATE)
            pendingSelection?.cancel(false)
            val done = SettableFuture.create<SessionResult>()
            pendingSelection = done
            scope.launch {
                try {
                    val episode = activeRepo.entry(EntryKey(EntryKind.EPISODE, key)) as? Episode
                    val uri = episode?.let(PublicRadioArchive::resolveMp3)
                    if (episode == null || uri == null) {
                        done.set(SessionResult(SessionError.ERROR_BAD_VALUE))
                        return@launch
                    }
                    val programme = activeRepo.entry(EntryKey(EntryKind.PROGRAMME, episode.programme)) as? Programme
                    val station = programme?.let { activeRepo.entry(EntryKey(EntryKind.STATION, it.station)) as? Station }
                    if (done.isCancelled) return@launch
                    val mediaUri = uri.toString().toUri()
                    val current = player.currentMediaItem
                    if (current?.mediaId == episode.id.sourceKey && current.localConfiguration?.uri == mediaUri) {
                        if (player.playerError != null) restartFailedItem()
                        else if (player.playbackState == Player.STATE_ENDED) {
                            player.setMediaSource(source.create(current, allowSeek = tryRanges))
                            player.prepare()
                        }
                    } else {
                        tryRanges = true
                        val item = MediaItem.Builder().setMediaId(episode.id.sourceKey).setUri(mediaUri)
                            .setMimeType(MimeTypes.AUDIO_MPEG)
                            .setMediaMetadata(
                                MediaMetadata.Builder().setTitle(episode.title)
                                    .setArtist(programme?.title ?: station?.title)
                                    .setAlbumTitle(station?.title)
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                                    .setIsPlayable(true).build(),
                            ).build()
                        player.setMediaSource(source.create(item))
                        player.prepare()
                    }
                    player.play()
                    done.set(SessionResult(SessionResult.RESULT_SUCCESS))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    done.cancel(false)
                    throw cancelled
                } catch (_: Exception) {
                    done.set(SessionResult(SessionError.ERROR_UNKNOWN))
                }
            }
            return done
        }
    }

    private fun endPlayback() {
        pendingSelection?.cancel(false)
        pendingSelection = null
        // Use the underlying player, not the session wrapper that invokes this method.
        player.stop()
        player.clearMediaItems()
        // A visible Activity can stay bound; it no longer leaves a started,
        // idle service behind after its next disconnect.
        stopSelf()
    }

    private fun restartFailedItem() {
        val current = player.currentMediaItem ?: return
        if (player.playerError?.playbackIssue() == PlaybackIssue.NO_SEEK) {
            tryRanges = false
            player.setMediaSource(source.create(current, allowSeek = tryRanges))
        }
        player.prepare()
    }

    private companion object {
        val PLAYBACK_COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
        ).build()
    }
}

internal const val SHOW_PLAYER = "pl.prplus.archive.SHOW_PLAYER"
internal const val EPISODE_KEY = "episodeId"
internal val PLAY_EPISODE = SessionCommand("pl.prplus.archive.PLAY_INDEXED_EPISODE", Bundle.EMPTY)
internal val RETRY_PLAYBACK = SessionCommand("pl.prplus.archive.RETRY_PLAYBACK", Bundle.EMPTY)
internal val STOP_PLAYBACK = SessionCommand("pl.prplus.archive.STOP_PLAYBACK", Bundle.EMPTY)

private fun result(code: Int): ListenableFuture<SessionResult> = Futures.immediateFuture(SessionResult(code))
