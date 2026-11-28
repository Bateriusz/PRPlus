package pl.prplus.archive.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import pl.prplus.archive.library.ListeningCadence
import pl.prplus.archive.library.ListeningHistory
import pl.prplus.archive.library.ListeningLease
import pl.prplus.archive.library.ListeningPolicy
import pl.prplus.archive.library.PersonalLibrary
import pl.prplus.archive.library.ResumeNotice

/** The raw player, not Activity UI, owns listening progress including background playback. */
@OptIn(UnstableApi::class)
internal class ListeningRecorder(
    private val player: Player,
    private val library: PersonalLibrary,
    private val setNotice: (ResumeNotice?) -> Unit,
) : Player.Listener {
    private val handler = Handler(Looper.getMainLooper())
    private val tick = Runnable { observe(); schedule() }
    private var track: Track? = null

    init { player.addListener(this) }

    fun begin(lease: ListeningLease, title: String, saved: ListeningHistory?) {
        finish()
        setNotice(null)
        track = Track(lease, title, saved)
    }

    fun currentLeaseRevoked(): Boolean = currentTrack()?.lease?.revoked == true

    fun explicitPlay() {
        val previous = currentTrack()?.takeIf { it.lease.revoked } ?: return
        // Only an explicit Play can begin a new lease after erasure. Never
        // restore the pre-erasure candidate, including on a paused same-ID item.
        begin(library.startListening(previous.lease.id, previous.title), previous.title, null)
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val item = currentTrack() ?: return
        if (player.playbackState == Player.STATE_READY) {
            item.resume?.let { saved ->
                item.resume = null
                var applied = false
                item.lease.whileValid {
                    val seekable = player.isCurrentMediaItemSeekable &&
                        player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    val decision = ListeningPolicy.resume(saved, duration(), seekable)
                    setNotice(decision.notice)
                    decision.seekMs?.let { position ->
                        item.start = null
                        player.seekTo(position)
                        applied = true
                    }
                }
                if (applied) return
            }
        }
        val ended = player.playbackState == Player.STATE_ENDED
        observe(force = ended || (item.wasPlaying && !player.isPlaying), ended = ended)
        schedule()
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        val item = currentTrack() ?: return
        if (oldPosition.mediaItem?.mediaId != item.lease.id.sourceKey || newPosition.mediaItem?.mediaId != item.lease.id.sourceKey) return
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            // A real user seek supersedes a pending automatic restore.
            item.resume = null
            sampleAdvance(item, oldPosition.positionMs)
            item.start = null
        }
    }

    fun flush() = observe(force = true, ended = player.playbackState == Player.STATE_ENDED)

    fun restartSequential() {
        track?.let { item ->
            item.resume = null
            item.start = null
        }
        setNotice(ResumeNotice.RESTARTED_NO_SEEK)
    }

    fun finish() {
        handler.removeCallbacks(tick)
        flush()
        track?.let { library.endListening(it.lease) }
        track = null
    }

    fun release() {
        finish()
        player.removeListener(this)
    }

    private fun currentTrack(): Track? = track?.takeIf { player.currentMediaItem?.mediaId == it.lease.id.sourceKey }
    private fun duration(): Long? = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    private fun observe(force: Boolean = false, ended: Boolean = false) {
        val item = currentTrack() ?: return
        val position = player.currentPosition.coerceAtLeast(0)
        val playable = player.playerError == null && (player.playbackState == Player.STATE_READY || ended)
        if (playable) {
            sampleAdvance(item, position)
            item.confirmed = position
        }
        item.start = if (player.isPlaying) item.start ?: position else null
        item.wasPlaying = player.isPlaying
        if (!item.listened) return
        val progress = ListeningPolicy.progress(item.confirmed, duration() ?: item.cadence.last?.durationMs, ended)
        if (item.cadence.shouldSave(progress, SystemClock.elapsedRealtime(), force)) library.record(item.lease, progress)
    }

    private fun sampleAdvance(item: Track, position: Long) {
        val from = item.start ?: return
        if (position - from >= ListeningPolicy.AUDIBLE_ADVANCE_MS) item.listened = true
    }

    private fun schedule() {
        handler.removeCallbacks(tick)
        if (track != null && player.isPlaying) handler.postDelayed(tick, 750L)
    }

    private class Track(val lease: ListeningLease, val title: String, var resume: ListeningHistory?) {
        var start: Long? = null
        var listened = false
        var wasPlaying = false
        var confirmed = 0L
        val cadence = ListeningCadence()
    }
}

internal const val RESUME_NOTICE = "pl.prplus.archive.resumeNotice"
