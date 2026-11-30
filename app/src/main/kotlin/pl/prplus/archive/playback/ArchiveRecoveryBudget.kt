package pl.prplus.archive.playback

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * One finite retry window per active load. Neither a successful open nor a tiny
 * read resets it: another failure is independent only after sustained progress.
 * All timestamps are monotonic milliseconds supplied by the caller.
 */
internal class ArchiveRecoveryBudget(
    private val maxAttempts: Int = 4,
    private val maxWindowMs: Long = 60_000L,
    private val healthyBytes: Long = 64 * 1024L,
    private val healthyMs: Long = 5_000L,
) {
    var attempts: Int = 0
        private set
    private var firstFailureMs: Long? = null
    private var lastFailureMs: Long? = null
    private var progressBytes = 0L

    fun nextDelayMs(nowMs: Long, retryAfterMs: Long?, jitterMs: Long): Long? {
        val start = firstFailureMs ?: nowMs.also { firstFailureMs = it }
        lastFailureMs = nowMs
        progressBytes = 0
        if (attempts >= maxAttempts) return null
        val backoff = (500L shl attempts.coerceAtMost(4)) + jitterMs.coerceIn(0L, 250L)
        val delay = maxOf(backoff, retryAfterMs ?: 0L)
        if (delay >= maxWindowMs - (nowMs - start)) return null
        attempts++
        return delay
    }

    fun mayAttempt(nowMs: Long): Boolean =
        firstFailureMs?.let { nowMs - it < maxWindowMs } ?: true

    fun recordProgress(bytes: Int, nowMs: Long) {
        val last = lastFailureMs ?: return
        if (bytes <= 0) return
        progressBytes += bytes.toLong()
        if (progressBytes >= healthyBytes && nowMs - last >= healthyMs) {
            firstFailureMs = null
            lastFailureMs = null
            progressBytes = 0
            attempts = 0
        }
    }

    // A user pause or temporary audio-focus suppression does not spend the
    // reconnect window. A cancelled load discards the entire instance.
    fun suspendFor(durationMs: Long) {
        if (durationMs <= 0L) return
        firstFailureMs = firstFailureMs?.plus(durationMs)
        lastFailureMs = lastFailureMs?.plus(durationMs)
    }
}

/** A server delay exceeding the local budget is not shortened into a request storm. */
internal fun retryAfterDelayMs(value: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val text = value?.trim()?.takeIf { it.length in 1..128 } ?: return null
    if (text.all { it in '0'..'9' }) return (text.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(61L) * 1_000L
    return runCatching {
        (ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs)
            .coerceIn(0L, 61_000L)
    }.getOrNull()
}
