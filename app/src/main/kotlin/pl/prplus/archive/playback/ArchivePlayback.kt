package pl.prplus.archive.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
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
import androidx.media3.exoplayer.DefaultLoadControl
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
import pl.prplus.archive.library.ListeningLease
import pl.prplus.archive.library.PersonalLibrary

@OptIn(UnstableApi::class)
class ArchivePlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var repository: ArchiveRepository? = null
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private var library: PersonalLibrary? = null
    private var recorder: ListeningRecorder? = null
    private val source by lazy(::createArchiveMp3Source)
    private var pendingSelection: PlaySelection? = null
    private var beforeCatalogueLookup: suspend (ArchiveId) -> Unit = {}
    private var tryRanges = true
    @Volatile private var recoverPlayback = false
    private var onServiceDestroyed: () -> Unit = {}

    override fun onCreate() {
        super.onCreate()
        onServiceDestroyed = capturePlaybackServiceDestroyObserver()
        beforeCatalogueLookup = captureCatalogueLookupBarrier()
        setForegroundServiceTimeoutMs(30_000L)
        repository = openAppArchive(applicationContext)
        player = ExoPlayer.Builder(this)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(60_000, 120_000, 1_500, 3_500)
                .setTargetBufferBytes(8 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                // Loader-thread recovery never issues play/prepare commands. Pause
                // and focus suppression suspend new reconnects until play is intended.
                recoverPlayback = player.playWhenReady &&
                    player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) || events.contains(Player.EVENT_PLAYER_ERROR)) {
                    Log.i("PRPlusPlayback", "state=${player.playbackState} positionMs=${player.currentPosition} " +
                        "bufferedMs=${player.totalBufferedDuration} error=${player.playerError?.errorCode}")
                }
            }
        })
        library = try { openAppLibrary(applicationContext) } catch (_: Exception) { null }
        recorder = library?.let { store ->
            ListeningRecorder(player, store) { notice ->
                this.session?.setSessionExtras(Bundle().apply { if (notice != null) putString(RESUME_NOTICE, notice.name) })
            }
        }
        observeFixturePlayer(player)
        val activity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).setAction(SHOW_PLAYER).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun stop() = endPlayback()
            override fun play() {
                recorder?.explicitPlay()
                player.play()
            }
            override fun setPlayWhenReady(playWhenReady: Boolean) {
                if (playWhenReady) recorder?.explicitPlay()
                player.playWhenReady = playWhenReady
            }
        }
        session = MediaSession.Builder(this, sessionPlayer).setSessionActivity(activity).setCallback(Commands()).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        recoverPlayback = false
        scope.cancel()
        cancelPendingSelection()
        recorder?.release()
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
            val commands = if (own) SessionCommands.Builder().add(PLAY_EPISODE).add(RETRY_PLAYBACK).add(STOP_PLAYBACK).add(FLUSH_LISTENING).build()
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
            if (customCommand.customAction == FLUSH_LISTENING.customAction) {
                recorder?.flush()
                return result(SessionResult.RESULT_SUCCESS)
            }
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
            cancelPendingSelection()
            val store = library
            val done = SettableFuture.create<SessionResult>()
            // Reserve on the accepting command's turn, before any archive I/O.
            val selection = PlaySelection(done, store?.reserveListening(key))
            pendingSelection = selection
            scope.launch {
                try {
                    beforeCatalogueLookup(key)
                    if (done.isCancelled) return@launch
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
                    val sameItem = current?.mediaId == episode.id.sourceKey && current.localConfiguration?.uri == mediaUri
                    val ended = player.playbackState == Player.STATE_ENDED
                    val ticket = selection.ticket
                    if (ticket != null && store != null && (!sameItem || ended || recorder?.currentLeaseRevoked() == true)) {
                        recorder?.flush()
                        val saved = store.bindListening(ticket, episode.title, restore = !sameItem)
                        if (done.isCancelled) return@launch
                        // This ticket may already be revoked. Keep its non-writing
                        // identity so only a later explicit Play can re-arm it.
                        recorder?.begin(ticket, episode.title, saved)
                        selection.ticket = null
                    }
                    if (!sameItem) {
                        tryRanges = true
                        val item = MediaItem.Builder().setMediaId(episode.id.sourceKey).setUri(mediaUri)
                            .setMimeType(MimeTypes.AUDIO_MPEG)
                            .setMediaMetadata(
                                MediaMetadata.Builder().setTitle(episode.title)
                                    .setArtist(programme?.title ?: station?.title)
                                    .setAlbumTitle(station?.title)
                                    .setDescription(episode.description)
                                    // Carry catalogue metadata with the selected item, including on reconnect.
                                    // Media3 itself receives no artwork URL and performs no image fetch.
                                    .setExtras(Bundle().apply {
                                        putString(COVER_PROGRAMME_KEY, episode.programme.sourceKey)
                                        putString(COVER_ARTWORK_KEY, programme?.provenance?.artworkRef)
                                        putString(EPISODE_ARTWORK_KEY, episode.provenance?.artworkRef)
                                        putString(STATION_ID_KEY, programme?.station?.sourceKey)
                                        putString(BROADCAST_LOCAL_KEY, episode.broadcastTime?.local?.toString())
                                        episode.durationSeconds?.let { putLong(LISTED_DURATION_KEY, it) }
                                    })
                                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                                    .setIsPlayable(true).build(),
                            ).build()
                        player.setMediaSource(source.create(item, retryAllowed = { recoverPlayback }))
                        player.prepare()
                    } else if (ended || ticket?.revoked == true) {
                        player.setMediaSource(source.create(checkNotNull(current), allowSeek = tryRanges, retryAllowed = { recoverPlayback }))
                        player.prepare()
                    } else if (player.playerError != null) {
                        restartFailedItem()
                    }
                    player.play()
                    done.set(SessionResult(SessionResult.RESULT_SUCCESS))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    done.cancel(false)
                    throw cancelled
                } catch (_: Exception) {
                    done.set(SessionResult(SessionError.ERROR_UNKNOWN))
                } finally {
                    selection.ticket?.let { store?.cancelReservation(it) }
                    selection.ticket = null
                    if (pendingSelection === selection) pendingSelection = null
                }
            }
            return done
        }
    }

    private class PlaySelection(val result: SettableFuture<SessionResult>, var ticket: ListeningLease?)

    private fun cancelPendingSelection() {
        val previous = pendingSelection ?: return
        pendingSelection = null
        previous.result.cancel(false)
        previous.ticket?.let { library?.cancelReservation(it) }
        previous.ticket = null
    }

    private fun endPlayback() {
        cancelPendingSelection()
        // Snapshot the active ID and position before stop resets the raw player.
        recorder?.finish()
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
            recorder?.restartSequential()
            player.setMediaSource(source.create(current, allowSeek = tryRanges, retryAllowed = { recoverPlayback }))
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
internal const val COVER_PROGRAMME_KEY = "pl.prplus.archive.coverProgrammeId"
internal const val COVER_ARTWORK_KEY = "pl.prplus.archive.coverArtworkRef"
internal const val EPISODE_ARTWORK_KEY = "pl.prplus.archive.episodeArtworkRef"
internal const val STATION_ID_KEY = "pl.prplus.archive.stationId"
internal const val BROADCAST_LOCAL_KEY = "pl.prplus.archive.broadcastLocal"
internal const val LISTED_DURATION_KEY = "pl.prplus.archive.listedDurationSeconds"
internal val PLAY_EPISODE = SessionCommand("pl.prplus.archive.PLAY_INDEXED_EPISODE", Bundle.EMPTY)
internal val RETRY_PLAYBACK = SessionCommand("pl.prplus.archive.RETRY_PLAYBACK", Bundle.EMPTY)
internal val STOP_PLAYBACK = SessionCommand("pl.prplus.archive.STOP_PLAYBACK", Bundle.EMPTY)
internal val FLUSH_LISTENING = SessionCommand("pl.prplus.archive.FLUSH_LISTENING", Bundle.EMPTY)

private fun result(code: Int): ListenableFuture<SessionResult> = Futures.immediateFuture(SessionResult(code))
