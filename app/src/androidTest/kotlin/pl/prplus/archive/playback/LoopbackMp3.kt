package pl.prplus.archive.playback

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/** All redirects/ranges pass the real archive interceptor and TLS validation; physical TCP is loopback only. */
internal class LoopbackMp3 : Closeable {
    enum class Mode {
        RANGE, NO_RANGE, UNKNOWN_DURATION, IGNORES_NONZERO, WRONG_OFFSET, SHORT_SPAN, LENGTH_MISMATCH, DISCONNECT, GONE,
        REDIRECT, TWO_REDIRECTS, THREE_REDIRECTS, REDIRECT_BODY, REDIRECT_CHUNKED, ESCAPE,
        CHANGED_LOCATION, CHANGED_TOTAL, CHANGED_ETAG, MISSING_ETAG, WEAK_ETAG,
        INTERRUPT_TWICE, NON_RANGE_INTERRUPT, RETRY_AFTER_ONCE,
    }

    private val fixture = InstrumentationRegistry.getInstrumentation().context.assets.open("archive-tone.mp3").use { it.readBytes() }
    private val server = MockWebServer()
    private val local = InetAddress.getByName("127.0.0.1")
    private val certificate = HeldCertificate.Builder().commonName(HOST).addSubjectAlternativeName(HOST).build()
    private val trust = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
    val requests = CopyOnWriteArrayList<Pair<String?, Long>>()
    val rangeHeaders = CopyOnWriteArrayList<String>()
    val requestTimes = CopyOnWriteArrayList<Long>()
    private val injectedFaults = AtomicInteger()
    val ifRangeHeaders = CopyOnWriteArrayList<String>()
    val bytesRead = CopyOnWriteArrayList<Pair<Long, Long>>()
    val cancelled = CopyOnWriteArrayList<Long>()

    @Volatile
    var mode = Mode.RANGE

    @Volatile
    var firstResponseGate: CountDownLatch? = null

    val source: ArchiveMp3Source

    init {
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val header = request.getHeader("Range")
                rangeHeaders += header.orEmpty()
                ifRangeHeaders += request.getHeader("If-Range").orEmpty()
                val range = header?.substringAfter("bytes=")?.substringBefore("-")?.toLongOrNull() ?: 0
                requestTimes += SystemClock.elapsedRealtime()
                requests += request.path to range
                if (range == 0L) firstResponseGate?.await(10, TimeUnit.SECONDS)
                return when (mode) {
                    Mode.GONE -> MockResponse().setResponseCode(410)
                    Mode.UNKNOWN_DURATION -> MockResponse().setHeader("Content-Type", "audio/mpeg")
                        .setHeader("Accept-Ranges", "none")
                        .setChunkedBody(Buffer().write(fixture), 768)
                        .throttleBody(768, 140, TimeUnit.MILLISECONDS)
                    Mode.DISCONNECT -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    Mode.RETRY_AFTER_ONCE -> if (injectedFaults.getAndIncrement() == 0)
                        MockResponse().setResponseCode(503).setHeader("Retry-After", "1")
                    else media(range, header != null)
                    Mode.REDIRECT -> if (request.path == PATH) redirect(REDIRECT_PATH) else media(range, header != null)
                    Mode.TWO_REDIRECTS, Mode.THREE_REDIRECTS -> when (request.path) {
                        PATH -> redirect(REDIRECT_PATH)
                        REDIRECT_PATH -> redirect(SECOND_PATH)
                        SECOND_PATH -> if (mode == Mode.THREE_REDIRECTS) redirect(THIRD_PATH) else media(range, header != null)
                        else -> media(range, header != null)
                    }
                    Mode.REDIRECT_BODY -> redirect(REDIRECT_PATH).setBody("Ordinary redirect text")
                    Mode.REDIRECT_CHUNKED -> redirect(REDIRECT_PATH).setChunkedBody("Ordinary redirect text", 10)
                    Mode.ESCAPE -> redirect("http://127.0.0.1:${server.port}$PATH")
                    Mode.CHANGED_LOCATION -> if (range > 0 && request.path == PATH) redirect(REDIRECT_PATH)
                    else media(range, header != null)
                    else -> media(range, header != null)
                }
            }
        }
        server.start(local, 0)
        val client = ArchiveMp3Source.httpBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    check(hostname == HOST)
                    return listOf(local)
                }
            })
            .proxy(Proxy.NO_PROXY)
            .socketFactory(object : SocketFactory() {
                override fun createSocket(): Socket = object : Socket() {
                    override fun connect(endpoint: SocketAddress, timeout: Int) {
                        val address = endpoint as InetSocketAddress
                        check(address.address == local && address.port == 443)
                        super.connect(InetSocketAddress(local, server.port), timeout)
                    }
                }

                override fun createSocket(host: String, port: Int): Socket = error("Only checked sockets")
                override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = error("Only checked sockets")
                override fun createSocket(host: InetAddress, port: Int): Socket = error("Only checked sockets")
                override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
                    error("Only checked sockets")
            })
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager)
            .protocols(listOf(Protocol.HTTP_1_1))
            .eventListener(object : EventListener() {
                override fun responseBodyEnd(call: Call, byteCount: Long) {
                    bytesRead += call.rangeOffset() to byteCount
                }

                override fun canceled(call: Call) {
                    cancelled += call.rangeOffset()
                }

                // The zero-offset default header is added after Call creation.
                private fun Call.rangeOffset() = request().header("Range")?.substringAfter("bytes=")
                    ?.substringBefore("-")?.toLongOrNull() ?: 0L
            })
            .build()
        source = ArchiveMp3Source(client)
    }

    private fun redirect(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location).setBody("")

    private fun media(offset: Long, askedForRange: Boolean): MockResponse {
        if (offset !in 0L..fixture.lastIndex.toLong()) return MockResponse().setResponseCode(416)
        val ignored = offset != 0L && mode == Mode.IGNORES_NONZERO
        val wrong = offset != 0L && mode == Mode.WRONG_OFFSET
        val short = offset != 0L && mode == Mode.SHORT_SPAN
        val mismatch = offset != 0L && mode == Mode.LENGTH_MISMATCH
        val sequential = mode == Mode.NO_RANGE || mode == Mode.NON_RANGE_INTERRUPT
        val ranged = askedForRange && !sequential && !ignored
        val start = if (ranged && !wrong) offset.toInt() else 0
        val end = fixture.lastIndex - if (short || mismatch) 512 else 0
        val extra = if (offset != 0L && mode == Mode.CHANGED_TOTAL) 240 else 0
        val body = Buffer().write(fixture, start, end - start + 1).write(ByteArray(extra))
        return MockResponse().setHeader("Content-Type", "audio/mpeg")
            // Advertise honestly for ranged and deliberately overclaim for the broken modes.
            .setHeader("Accept-Ranges", if (sequential) "none" else "bytes")
            .setBody(body).apply {
                if (ranged) {
                    setResponseCode(206)
                    val declaredEnd = if (mismatch) fixture.lastIndex else end + extra
                    setHeader("Content-Range", "bytes $start-$declaredEnd/${fixture.size + extra}")
                    when {
                        offset == 0L -> setHeader("ETag", FIXTURE_ETAG)
                        mode == Mode.CHANGED_ETAG -> setHeader("ETag", "\"fixture-v2\"")
                        mode == Mode.WEAK_ETAG -> setHeader("ETag", "W/$FIXTURE_ETAG")
                        mode != Mode.MISSING_ETAG -> setHeader("ETag", FIXTURE_ETAG)
                    }
                }
                if (offset == 0L && mode != Mode.NO_RANGE) throttleBody(768, 150, TimeUnit.MILLISECONDS)
                val interrupt = mode == Mode.INTERRUPT_TWICE && injectedFaults.getAndIncrement() < 2 ||
                    mode == Mode.NON_RANGE_INTERRUPT
                if (interrupt) {
                    throttleBody(768, 150, TimeUnit.MILLISECONDS)
                    setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                }
                if (ignored || wrong || short || mismatch) throttleBody(40, 200, TimeUnit.MILLISECONDS)
            }
    }

    override fun close() = server.close()

    companion object {
        const val HOST = "static.prsa.pl"
        const val FIXTURE_ETAG = "\"fixture-v1\""
        const val ID = "f14f2800-ec58-4223-bae0-dab39be57ac2"
        const val PATH = "/$ID.mp3"
        const val REDIRECT_PATH = "/1195a527-a037-459d-a34e-541dca0bd73e.mp3"
        const val SECOND_PATH = "/c2284ab9-3a8d-442b-a40f-c876f826a7f2.mp3"
        private const val THIRD_PATH = "/a11382ec-98bd-4452-9765-556fa5360289.mp3"
        const val URL = "https://$HOST$PATH"
    }
}
