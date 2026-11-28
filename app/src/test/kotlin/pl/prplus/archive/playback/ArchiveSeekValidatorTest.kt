package pl.prplus.archive.playback

import okhttp3.Call
import okhttp3.Connection
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ArchiveSeekValidatorTest {
    @Test
    fun validNonAsciiResponseTagIsNotSentAsAnOkHttpRequestHeader() {
        val source = ArchiveMediaRequests(requestRanges = true) {}
        val initial = Load(0, etag("café"))
        val later = Load(2, etag("été"))
        assertEquals(8, source.intercept(initial).use { it.body!!.bytes().size })
        assertEquals(6, source.intercept(later).use { it.body!!.bytes().size })
        assertNull(initial.outgoing.header("If-Range"))
        assertNull(later.outgoing.header("If-Range"))
        assertFalse(later.call().isCanceled())
    }

    @Test
    fun firstLaterStrongValidatorIsPinnedWithoutReadingMismatchedPayloads() {
        val source = ArchiveMediaRequests(requestRanges = true) {}
        val pinned = etag("version-1")
        val initial = Load(0, null)
        val firstStrong = Load(2, pinned)
        source.intercept(initial).close()
        source.intercept(firstStrong).close()
        assertNull(initial.outgoing.header("If-Range"))
        assertNull(firstStrong.outgoing.header("If-Range"))

        for (mismatch in listOf(null, etag("version-2"))) {
            val load = Load(4, mismatch)
            val rejected = assertThrows(Mp3Fault::class.java) { source.intercept(load) }
            assertEquals(PlaybackIssue.NO_SEEK, rejected.issue)
            assertEquals(pinned, load.outgoing.header("If-Range"))
            assertTrue(load.call().isCanceled())
            assertTrue(load.closed)
            assertEquals(0L, load.bytesRead)
        }

        val stable = Load(4, pinned)
        assertEquals(4, source.intercept(stable).use { it.body!!.bytes().size })
        assertEquals(pinned, stable.outgoing.header("If-Range"))
    }

    private class Load(private val offset: Int, tag: String?) : Interceptor.Chain {
        private val input = Request.Builder().url("https://static.prsa.pl/f14f2800-ec58-4223-bae0-dab39be57ac2.mp3")
            .apply { if (offset != 0) header("Range", "bytes=$offset-") }.build()
        private val call = OkHttpClient().newCall(input) // marker only; no network is executed
        private val count = 8 - offset
        private val headers = Headers.Builder().add("Content-Length", count.toString())
            .add("Content-Range", "bytes $offset-7/8").add("Content-Type", "audio/mpeg")
            .apply { if (tag != null) addUnsafeNonAscii("ETag", tag) }.build()

        lateinit var outgoing: Request
        var bytesRead = 0L
            private set
        var closed = false
            private set

        override fun request(): Request = input
        override fun call(): Call = call
        override fun connection(): Connection? = null
        override fun connectTimeoutMillis() = 1000
        override fun readTimeoutMillis() = 1000
        override fun writeTimeoutMillis() = 1000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
        override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this

        override fun proceed(request: Request): Response {
            outgoing = request
            val payload = object : ResponseBody() {
                private val input = object : ForwardingSource(Buffer().write(ByteArray(count))) {
                    override fun read(sink: Buffer, byteCount: Long): Long =
                        super.read(sink, byteCount).also { if (it > 0) bytesRead += it }
                    override fun close() { closed = true; super.close() }
                }.buffer()
                override fun contentType(): MediaType? = null
                override fun contentLength() = count.toLong()
                override fun source(): BufferedSource = input
            }
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(206).message("Partial Content").headers(headers).body(payload).build()
        }
    }

    private fun etag(text: String) = '"' + text + '"'
}
