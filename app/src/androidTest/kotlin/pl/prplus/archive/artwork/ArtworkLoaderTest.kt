package pl.prplus.archive.artwork

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArtworkFinding
import pl.prplus.archive.catalog.ProgrammeArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

@RunWith(AndroidJUnit4::class)
class ArtworkLoaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val first = testArt(801, "51454000-0000-4000-8000-000000000001")
    private val next = testArt(802, "51454000-0000-4000-8000-000000000002")
    private val grant = ArtworkGrant(first, "synthetic-test-only", true)

    @Test fun boundedDecodeCoalescesSizesAndLoadsAuthorizedDiskCacheOffline() = runBlocking {
        withFolder { folder ->
            val image = syntheticImage(720, 270)
            val fetches = AtomicInteger()
            val release = CompletableDeferred<Unit>()
            val response = ArtworkTransport {
                fetches.incrementAndGet()
                release.await()
                ArtworkFetch(ArtworkPayload(image, "image/png"))
            }
            ArtworkLoader({ folder }, response, requestPacingMs = 0).use { loader ->
                loader.setForeground(true)
                assertNull(loader.load(first, grant, 96))
                assertEquals(0, fetches.get())
                loader.setEnabled(true)
                val loads = listOf(async { loader.load(first, grant, 96) }, async { loader.load(first, grant, 600) }, async { loader.load(first, grant, 96) })
                release.complete(Unit)
                val pictures = loads.awaitAll()
                assertEquals(1, fetches.get())
                assertTrue(pictures.all { it != null })
                assertTrue(checkNotNull(pictures[0]).width <= 96)
                assertTrue(checkNotNull(pictures[1]).width > checkNotNull(pictures[0]).width)
                assertTrue(folder.listFiles().orEmpty().any { it.extension == "art" })
            }
            val absentNetwork = ArtworkTransport { error("A fresh loader must use permitted offline disk data") }
            ArtworkLoader({ folder }, absentNetwork, requestPacingMs = 0).use { reopened ->
                reopened.setEnabled(true)
                assertNotNull(reopened.load(first, grant, 192))
                assertNull("An asset grant cannot authorize another programme", reopened.load(next, grant, 192))
                assertNull(reopened.load(next, grant.copy(artwork = next), 192))
                reopened.setEnabled(false)
                assertNull(reopened.load(first, grant, 192))
                reopened.clear()
                assertTrue(folder.listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun corruptionDimensionsPolicyEvictionAndExplicitClearAreBounded() = runBlocking {
        withFolder { folder ->
            val image = syntheticImage(620, 230)
            val wide = syntheticImage(4_120, 4)
            val fetches = AtomicInteger()
            var bytes = image
            var mime = "image/png"
            val transport = ArtworkTransport { fetches.incrementAndGet(); ArtworkFetch(ArtworkPayload(bytes, mime)) }
            ArtworkLoader({ folder }, transport, diskLimit = image.size.toLong(), requestPacingMs = 0).use { loader ->
                loader.setEnabled(true)
                loader.setForeground(true)
                assertNotNull(loader.load(first, grant, 320))
                assertNotNull(loader.load(next, grant.copy(artwork = next), 320))
                assertEquals("Disk budget holds only one of the two original files", 1, folder.listFiles().orEmpty().size)
                assertTrue(folder.listFiles().orEmpty().sumOf(File::length) <= image.size)
                loader.clear()
                bytes = wide
                assertNull(loader.load(first, grant, 192))
                bytes = image
                assertNull("Negative cache avoids repeated bad-request churn", loader.load(first, grant, 192))
                assertEquals(3, fetches.get())
                loader.clear()
                mime = "image/jpeg"
                assertNull("Returned MIME must match the raster signature", loader.load(first, grant, 192))
                loader.clear()
                bytes = "not a picture".toByteArray()
                mime = "image/png"
                assertNull(loader.load(first, grant, 192))
                assertTrue(folder.listFiles().orEmpty().isEmpty())
                loader.clear()
                bytes = image
                assertNotNull(loader.load(first, grant.copy(diskAllowed = false), 192))
                assertFalse(folder.listFiles().orEmpty().any { it.extension == "art" })
            }
        }
    }

    @Test fun expiredDiskCacheIsNotShownOrReadFromNetworkWhileBackgrounded() = runBlocking {
        withFolder { folder ->
            val image = syntheticImage()
            var now = System.currentTimeMillis()
            ArtworkLoader({ folder }, ArtworkTransport { ArtworkFetch(ArtworkPayload(image)) }, { now },
                diskAgeMs = 1_000, requestPacingMs = 0).use {
                it.setEnabled(true)
                it.setForeground(true)
                assertNotNull(it.load(first, grant, 192))
                assertTrue(folder.listFiles().orEmpty().isNotEmpty())
            }
            now += 2_000
            ArtworkLoader({ folder }, ArtworkTransport { error("Background network is forbidden") }, { now },
                diskAgeMs = 1_000).use {
                it.setEnabled(true)
                assertNull(it.load(first, grant, 192))
                assertTrue(folder.listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun lastCancelledVisibleConsumerStopsWithoutWritingAndNextOpRecovers() = runBlocking {
        withFolder { folder ->
            val occupied = CompletableDeferred<Unit>()
            val released = CompletableDeferred<Unit>()
            val blocked = AtomicBoolean(true)
            val image = syntheticImage(360, 145)
            val transport = ArtworkTransport {
                if (blocked.getAndSet(false)) {
                    occupied.complete(Unit)
                    try { CompletableDeferred<Unit>().await() }
                    finally { released.complete(Unit) }
                }
                ArtworkFetch(ArtworkPayload(image))
            }
            ArtworkLoader({ folder }, transport, requestPacingMs = 0).use { loader ->
                loader.setEnabled(true)
                loader.setForeground(true)
                val job = async { loader.load(first, grant, 192) }
                withTimeout(5_000) { occupied.await(); job.cancelAndJoin(); released.await() }
                assertTrue(folder.listFiles().orEmpty().isEmpty())
                assertNotNull(loader.load(first, grant, 192))
            }
        }
    }

    @Test fun actualPinnedHttpsClientRejectsRedirectWrongTypeAndOversizedOrSlowBodies() = runBlocking {
        ArtworkLoopback().use { local ->
            val result = local.transport
            val image = syntheticImage(165, 110)
            local.server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(image)))
            assertTrue(checkNotNull(result.read(first).payload).bytes.contentEquals(image))
            assertEquals("/images/${first.publisherImageId}.file?format=700", local.server.takeRequest(3, TimeUnit.SECONDS)?.path)
            for (target in listOf("https://static.prsa.pl/images/${next.publisherImageId}.file?format=700", "http://example.invalid/art.jpg")) {
                local.server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", target).setBody("ordinary redirect"))
                assertNull(result.read(first).payload)
            }
            local.server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<h1>Not media</h1>"))
            assertNull(result.read(first).payload)
            local.server.enqueue(MockResponse().setHeader("Content-Type", "image/png")
                .setChunkedBody(Buffer().write(ByteArray(ArtworkHttp.MAX_IMAGE_BYTES + 1)), 16_384))
            assertNull(result.read(first).payload)
            local.server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            val unavailable = result.read(first)
            assertNull(unavailable.payload)
            assertTrue(unavailable.retryAfterMs >= 30_000)
            assertEquals("No redirect/retry request", 6, local.server.requestCount)
            local.server.enqueue(MockResponse().setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(image)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            assertNull(result.read(first).payload)
            assertEquals(7, local.server.requestCount)
            local.server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val before = android.os.SystemClock.elapsedRealtime()
            assertNull(result.read(first).payload)
            assertTrue("Pinned client must time out without an endless body read", android.os.SystemClock.elapsedRealtime() - before < 8_500)
            assertEquals(8, local.server.requestCount)
        }
    }

    private suspend fun withFolder(block: suspend (File) -> Unit) {
        val dir = withContext(Dispatchers.IO) { File(context.cacheDir, "test-art-${UUID.randomUUID()}") }
        try { block(dir) } finally { withContext(Dispatchers.IO) { dir.deleteRecursively() } }
    }
}

internal fun testArt(category: Int, uuid: String) = ProgrammeArtwork(
    ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:$category"), "/trojka/audycje/studio,$category", ArtworkFinding.LOCATED, uuid,
)

internal val fixtureBlue = Color.rgb(31, 87, 171)
internal val fixtureGold = Color.rgb(240, 179, 60)
internal val fixtureInk = Color.rgb(26, 37, 57)

internal fun syntheticImage(width: Int = 720, height: Int = 340, base: Int = fixtureBlue): ByteArray {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(base)
        paint.color = fixtureGold
        canvas.drawCircle(width * .4f, height * .5f, height * .35f, paint)
        paint.color = fixtureInk
        for (line in 0..6) {
            val y = height * (.15f + line * .11f)
            canvas.drawRect(width * .57f, y, width * .93f, y + height * .06f, paint)
        }
        return ByteArrayOutputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.toByteArray() }
    } finally { bitmap.recycle() }
}

private class ArtworkLoopback : Closeable {
    val server = MockWebServer()
    val transport: ArtworkHttp

    init {
        val address = InetAddress.getByName("127.0.0.1")
        val host = "static.prsa.pl"
        val cert = HeldCertificate.Builder().commonName(host).addSubjectAlternativeName(host).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.protocols = listOf(Protocol.HTTP_1_1)
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.start(address, 0)
        val client = ArtworkHttp.clientBuilder().dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> { check(hostname == host); return listOf(address) }
        }).proxy(Proxy.NO_PROXY).socketFactory(object : SocketFactory() {
            override fun createSocket(): Socket = object : Socket() {
                override fun connect(endpoint: java.net.SocketAddress, timeout: Int) {
                    val remote = endpoint as InetSocketAddress
                    check(remote.address == address && remote.port == 443)
                    super.connect(InetSocketAddress(address, server.port), timeout)
                }
            }
            override fun createSocket(host: String, port: Int): Socket = error("Expected checked loopback")
            override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket = error("Expected checked loopback")
            override fun createSocket(host: InetAddress, port: Int): Socket = error("Expected checked loopback")
            override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket = error("Expected checked loopback")
        }).sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).protocols(listOf(Protocol.HTTP_1_1)).build()
        transport = ArtworkHttp(client)
    }

    override fun close() = server.close()
}
