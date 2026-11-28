package pl.prplus.archive.playback

import okhttp3.Headers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveByteRangeTest {
    @Test
    fun openAndBoundedRequestsRequireTheExactSpanAndLength() {
        val open = checkNotNull(ArchiveByteRange.parse("bytes=30-"))
        val bounded = checkNotNull(ArchiveByteRange.parse("bytes=30-47"))
        assertTrue(open.matches(response("bytes 30-99/100", "70")))
        assertTrue(bounded.matches(response("bytes 30-47/100", "18")))
        assertTrue(bounded.matches(response("bytes 30-39/40", "10")))
        assertFalse(open.matches(response("bytes 30-47/100", "18")))
        assertFalse(bounded.matches(response("bytes 30-99/100", "70")))
        assertFalse(open.matches(response("bytes 0-99/100", "100")))
        assertFalse(open.matches(response("bytes 30-99/100", "69")))
        assertFalse(open.matches(response("bytes 30-99/100", null)))
        assertFalse(open.matches(response("bytes 30-99/100", "70").newBuilder().add("Transfer-Encoding", "chunked").build()))
        assertFalse(open.matches(response("bytes 30-99/100", "70").newBuilder().add("Content-Length", "70").build()))
        assertFalse(open.matches(response("bytes 30-99/100", "70").newBuilder().add("Content-Range", "bytes 30-99/100").build()))
    }

    @Test
    fun malformedAndOverflowingRangesNeverBecomeSeekable() {
        listOf("bytes=10-5", "bytes=1-2,4-5", "bytes=-5", "bytes=9223372036854775808-",
            "bytes=1-9223372036854775808", "bytes=1-+2").forEach {
            assertNull(ArchiveByteRange.parse(it))
        }
        val zero = checkNotNull(ArchiveByteRange.parse("bytes=0-"))
        assertTrue(zero.matches(response("bytes 0-9223372036854775806/9223372036854775807", "9223372036854775807")))
        assertFalse(zero.matches(response("bytes 0-9223372036854775807/9223372036854775808", "9223372036854775808")))
        assertFalse(zero.matches(response("bytes 0-9/*", "10")))
        assertFalse(zero.matches(response("bytes 0-9/10", "+10")))
    }

    private fun response(range: String, length: String?): Headers = Headers.Builder()
        .add("Content-Range", range).apply { if (length != null) add("Content-Length", length) }.build()
}
