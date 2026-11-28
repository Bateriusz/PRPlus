package pl.prplus.archive.library

import kotlin.math.abs

internal enum class ResumeNotice { RESTARTED_NO_SEEK, RESTARTED_CHANGED }
internal data class ResumeDecision(val seekMs: Long? = null, val notice: ResumeNotice? = null)

internal object ListeningPolicy {
    const val INTERVAL_MS = 15_000L
    const val AUDIBLE_ADVANCE_MS = 250L
    private const val MIN_RESUME_MS = 1_000L

    fun progress(positionMs: Long, durationMs: Long?, ended: Boolean): ListeningProgress {
        val duration = durationMs?.takeIf { it > 0 }
        val position = positionMs.coerceIn(0L, duration ?: Long.MAX_VALUE)
        val complete = ended || (duration != null && position > 0 && duration - position <= endWindow(duration))
        return ListeningProgress(position, duration, complete)
    }

    fun resume(saved: ListeningHistory, durationMs: Long?, seekable: Boolean): ResumeDecision {
        if (saved.completed || saved.positionMs < MIN_RESUME_MS) return ResumeDecision()
        if (!seekable || durationMs == null || durationMs <= 0) return ResumeDecision(notice = ResumeNotice.RESTARTED_NO_SEEK)
        val previousDuration = saved.durationMs
        if (saved.positionMs >= durationMs || durationMs - saved.positionMs <= endWindow(durationMs) ||
            (previousDuration != null && abs(previousDuration - durationMs) > (previousDuration / 20).coerceIn(2_000, 30_000))
        ) return ResumeDecision(notice = ResumeNotice.RESTARTED_CHANGED)
        return ResumeDecision(seekMs = saved.positionMs)
    }

    private fun endWindow(duration: Long) = (duration / 20).coerceIn(1_000, 30_000).coerceAtMost(duration / 3)
}

internal class ListeningCadence {
    var last: ListeningProgress? = null
        private set
    private var lastWriteMs = 0L

    fun shouldSave(progress: ListeningProgress, elapsedMs: Long, force: Boolean): Boolean {
        if (progress == last || (!force && last != null && elapsedMs - lastWriteMs < ListeningPolicy.INTERVAL_MS)) return false
        last = progress
        lastWriteMs = elapsedMs
        return true
    }
}
