package pl.prplus.archive.playback

import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.random.Random

/** Do not propagate raw URLs, header values, TLS details or exception messages. */
internal fun archiveNetworkFault(error: IOException): Mp3Fault {
    var cause: Throwable? = error
    repeat(8) {
        val current = cause ?: return@repeat
        when (current) {
            is Mp3Fault -> return current
            is SocketTimeoutException -> return Mp3Fault(PlaybackIssue.TIMEOUT)
            is SSLHandshakeException, is SSLPeerUnverifiedException, is CertificateException ->
                return Mp3Fault(PlaybackIssue.BLOCKED)
        }
        cause = current.cause
    }
    return Mp3Fault(PlaybackIssue.CONNECTION)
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

/**
 * The progressive extractor sees one contiguous stream even if an HTTP socket
 * dies. Re-open only the not-yet-delivered range through the same validated
 * interceptor/representation, never reset the extractor or playback position.
 * Media3 owns this load's lifetime, interrupting its loader on cancellation.
 */
@OptIn(UnstableApi::class)
internal class RecoveringArchiveDataSource(
    private val delegate: DataSource,
    private val canResume: () -> Boolean,
    private val retryAllowed: () -> Boolean,
) : DataSource by delegate {
    private var original: DataSpec? = null
    private var delivered = 0L
    private var expected = -1L
    private var budget = ArchiveRecoveryBudget()
    private var recoveringSince: Long? = null

    override fun open(dataSpec: DataSpec): Long {
        original = dataSpec
        delivered = 0L
        expected = -1L
        budget = ArchiveRecoveryBudget()
        recoveringSince = null
        while (true) {
            checkCancelled()
            try {
                expected = delegate.open(dataSpec)
                return expected
            } catch (error: IOException) {
                recover(error, "open")
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (expected >= 0L && delivered == expected) return C.RESULT_END_OF_INPUT
        while (true) {
            checkCancelled()
            try {
                val count = delegate.read(buffer, offset, length)
                if (count == C.RESULT_END_OF_INPUT && expected >= 0L && delivered < expected)
                    throw Mp3Fault(PlaybackIssue.CONNECTION)
                if (count > 0) {
                    delivered += count.toLong()
                    val now = SystemClock.elapsedRealtime()
                    budget.recordProgress(count, now)
                    recoveringSince?.let {
                        Log.i(TAG, "recovery_progress elapsedMs=${now - it} bytesDelivered=$delivered")
                        recoveringSince = null
                    }
                }
                return count
            } catch (error: IOException) {
                recover(error, "read")
                // Failed reopen is subject to the same budget, not a nested retry loop.
                while (true) {
                    checkCancelled()
                    try {
                        val remaining = delegate.open(checkNotNull(original).subrange(delivered))
                        if (expected >= 0L && remaining != expected - delivered)
                            throw Mp3Fault(PlaybackIssue.NO_SEEK)
                        break
                    } catch (reopen: IOException) {
                        recover(reopen, "reopen")
                    }
                }
            }
        }
    }

    override fun close() {
        original = null
        try {
            delegate.close()
        } catch (error: IOException) {
            throw archiveNetworkFault(error)
        }
    }

    private fun recover(error: IOException, stage: String) {
        checkCancelled()
        val fault = archiveNetworkFault(error)
        // Close on every failed exchange before any wait or new Call.
        try { delegate.close() } catch (_: IOException) { /* already failed */ }
        if (fault.issue != PlaybackIssue.CONNECTION && fault.issue != PlaybackIssue.TIMEOUT) {
            Log.i(TAG, "load_failed stage=$stage issue=${fault.issue} status=${fault.httpCode} bytesDelivered=$delivered")
            throw fault
        }
        // No known range representation: an initial open is safe to retry, but
        // after any delivered bytes a sequential GET would repeat audio.
        if (delivered > 0L && !canResume()) {
            Log.i(TAG, "recovery_unavailable stage=$stage bytesDelivered=$delivered")
            throw Mp3Fault(PlaybackIssue.NO_SEEK)
        }
        awaitPermission()
        val now = SystemClock.elapsedRealtime()
        val delay = budget.nextDelayMs(now, fault.retryAfterMs, Random.nextLong(0L, 251L))
        if (delay == null) {
            Log.i(TAG, "recovery_exhausted stage=$stage issue=${fault.issue} status=${fault.httpCode} attempts=${budget.attempts} bytesDelivered=$delivered")
            throw fault
        }
        if (recoveringSince == null) recoveringSince = now
        Log.i(TAG, "recovery_retry stage=$stage issue=${fault.issue} status=${fault.httpCode} attempt=${budget.attempts} delayMs=$delay bytesDelivered=$delivered")
        var remaining = delay
        while (remaining > 0L) {
            awaitPermission()
            val step = minOf(remaining, 100L)
            sleep(step)
            remaining -= step
        }
        awaitPermission()
        checkCancelled()
        if (!budget.mayAttempt(SystemClock.elapsedRealtime())) throw fault
    }

    private fun awaitPermission() {
        checkCancelled()
        if (retryAllowed()) return
        val start = SystemClock.elapsedRealtime()
        while (!retryAllowed()) sleep(100L)
        budget.suspendFor(SystemClock.elapsedRealtime() - start)
        checkCancelled()
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("archive load cancelled")
        }
        checkCancelled()
    }

    private fun checkCancelled() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("archive load cancelled")
    }

    private companion object { const val TAG = "PRPlusPlayback" }
}
