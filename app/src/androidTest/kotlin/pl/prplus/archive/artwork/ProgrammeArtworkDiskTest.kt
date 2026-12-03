package pl.prplus.archive.artwork

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.ui.ArtworkDiskStore
import pl.prplus.archive.ui.ArtworkHttp
import pl.prplus.archive.ui.ArtworkState
import pl.prplus.archive.ui.resolveArchiveArtwork
import pl.prplus.archive.ui.ProgrammeArtworkCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

/** Real TLS loopback GET/304, decoder, cache and disk format; never resolves a publisher host. */
@RunWith(AndroidJUnit4::class)
class ProgrammeArtworkDiskTest {
    private val server = MockWebServer()
    private val offline = AtomicBoolean()
    private val attempts = AtomicInteger()
    private lateinit var client: OkHttpClient
    private lateinit var dir: File
    private var now = System.currentTimeMillis()
    private val a = "pr-art:/00000000-0000-4000-8000-000000000001.png"
    private val b = "pr-art:/00000000-0000-4000-8000-000000000002.png"

    @Before fun start() {
        dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "test-art-" + UUID.randomUUID())
        val cert = HeldCertificate.Builder().commonName("127.0.0.1").addSubjectAlternativeName("127.0.0.1").build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.useHttps(HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(), false)
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val endpoint = server.url("/").newBuilder().host("127.0.0.1").build()
        client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).retryOnConnectionFailure(false)
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).callTimeout(12, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request()
                check(req.url.scheme == "https" && req.url.host == "static.prsa.pl")
                attempts.incrementAndGet()
                if (offline.get()) throw IOException("Synthetic offline transport")
                chain.proceed(req.newBuilder().url(endpoint.newBuilder().encodedPath(req.url.encodedPath)
                    .encodedQuery(req.url.encodedQuery).build()).build())
            }.build()
    }

    @After fun finish() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        server.shutdown()
        dir.deleteRecursively()
    }

    private fun cold(files: Int = 256, bytes: Long = 48L * 1024 * 1024) =
        ArtworkHttp(client) { now }.cache(ArtworkDiskStore(dir, bytes, files))
    private fun fixtureDate(): String = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("GMT") }.format(java.util.Date(now))

    private fun picture(color: Int, tag: String, control: String = "max-age=60"): MockResponse {
        val bitmap = Bitmap.createBitmap(60, 20, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        val encoded = ByteArrayOutputStream().use { bytes ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)); bytes.toByteArray()
        }
        bitmap.recycle()
        return MockResponse().setHeader("Date", fixtureDate()).setHeader("Content-Type", "image/png").setHeader("Cache-Control", control)
            .setHeader("ETag", tag).setBody(Buffer().write(encoded))
    }

    @Test fun ramAndDiskAcrossColdOfflineRestartAndConditionalSourceRefresh() = runBlocking {
        val home = cold()
        server.enqueue(picture(Color.RED, "\"v1\""))
        val first = requireNotNull(home.load(a))
        assertSame(first, home.peek(a))
        // Scrolling, rebinding to another route, or requesting a different frame
        // size uses precisely the same decoded master; no second transport call.
        repeat(5) { assertSame(first, home.load(a)) }
        assertEquals(1, server.requestCount)
        assertEquals("/" + a.substringAfterLast("/"), server.takeRequest().path)

        offline.set(true)
        val reopened = cold()
        val retained = requireNotNull(reopened.load(a))
        assertEquals(Color.RED, retained.getPixel(0, 0))
        assertEquals(60, retained.width)
        assertEquals(20, retained.height)
        assertEquals(1, server.requestCount)
        assertEquals(1, attempts.get()) // not even a failed/offline network attempt
        now += 62_000
        offline.set(false)
        server.enqueue(MockResponse().setResponseCode(304).setHeader("Date", fixtureDate()).setHeader("Cache-Control", "max-age=30"))
        assertSame(retained, reopened.load(a))
        assertEquals("\"v1\"", server.takeRequest().getHeader("If-None-Match"))
        assertEquals(2, server.requestCount)
        assertSame(retained, reopened.load(a))
        now += 31_000
        server.enqueue(picture(Color.BLUE, "\"v2\""))
        assertEquals(Color.BLUE, requireNotNull(reopened.load(a)).getPixel(0, 0))
        assertEquals("\"v1\"", server.takeRequest().getHeader("If-None-Match"))
        offline.set(true)
        assertEquals(Color.BLUE, requireNotNull(cold().load(a)).getPixel(0, 0))
        assertEquals(3, server.requestCount)
        assertEquals(3, attempts.get())
    }

    @Test fun retainedWhenTemporarilyOfflineButNotIndefinitelyOrAfterRemoval() = runBlocking {
        server.enqueue(picture(Color.RED, "\"one\"", "max-age=1"))
        assertNotNull(cold().load(a))
        now += 2_000
        offline.set(true)
        assertNotNull(cold().load(a))
        now += 8L * 86_400_000
        assertNull(cold().load(a))
        offline.set(false)
        server.enqueue(MockResponse().setResponseCode(404))
        assertNull(cold().load(a))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".art") })
        assertEquals(2, server.requestCount)
    }

    @Test fun failuresUnsafeReferencesAndNoStoreNeverProduceDiskSuccess() = runBlocking {
        val cache = cold()
        for (bad in listOf("https://static.prsa.pl/track.mp3", "file:///x.png", "pr-station-logo:unknown")) {
            assertNull(cache.load(bad))
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("not an image"))
        assertNull(cache.load(a))
        assertNull(cache.load(a)) // short in-memory error cooldown, not persisted
        assertEquals(1, server.requestCount)
        server.enqueue(picture(Color.GREEN, "\"two\"", "no-store"))
        val restarted = cold()
        assertNotNull(restarted.load(a))
        assertNull(restarted.peek(a))
        offline.set(true)
        assertNull(cold().load(a))
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".art") })
        assertEquals(2, server.requestCount)
    }

    @Test fun freshColdDiskHitDoesNotWaitForAnUnrelatedStalledProgrammeRequest() = runBlocking {
        server.enqueue(picture(Color.RED, "\"resident\""))
        requireNotNull(cold().load(a))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val restarted = ProgrammeArtworkCache(disk = ArtworkDiskStore(dir)) {
            started.complete(Unit)
            release.await()
            null
        }
        val blocked = async { restarted.load(b) }
        try {
            withTimeout(5_000) {
                started.await()
                assertEquals(Color.RED, requireNotNull(restarted.load(a)).getPixel(0, 0))
            }
        } finally { release.complete(Unit) }
        assertNull(blocked.await())
        assertEquals(1, attempts.get())
    }

    private class BlockValidation(
        server: MockWebServer, private val response: MockResponse = MockResponse().setResponseCode(404),
    ) {
        val started = CompletableDeferred<String?>()
        val path = CompletableDeferred<String?>()
        val release = CountDownLatch(1)

        init {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    path.complete(request.path)
                    started.complete(request.getHeader("If-None-Match"))
                    check(release.await(10, TimeUnit.SECONDS)) { "Test did not release artwork validation" }
                    return response
                }
            }
        }
    }

    @Test fun coldProgrammeDiskFallbackIsVisibleDuringPrimaryRequestAndThenYieldsToEpisode() = runBlocking {
        assertColdProgrammeStandIn("max-age=60", true)
    }

    @Test fun coldProgrammeFallbackRequiringValidationDoesNotDisplayOrFetchWhilePrimaryIsPending() = runBlocking {
        assertColdProgrammeStandIn("no-cache", false)
    }

    private suspend fun assertColdProgrammeStandIn(programmeControl: String, expectedStandIn: Boolean) =
        kotlinx.coroutines.coroutineScope {
            server.enqueue(picture(Color.BLUE, "\"programme\"", programmeControl))
            requireNotNull(cold().load(b))
            if (!expectedStandIn) assertNull(cold().readRetained(b))
            val episodeRequest = BlockValidation(server, picture(Color.RED, "\"episode\""))
            val restarted = cold()
            assertNull(restarted.peek(b)) // genuinely cold RAM, programme only on disk
            val updates = mutableListOf<ArtworkState>()
            val standIn = CompletableDeferred<ArtworkState>()
            val binding = async {
                resolveArchiveArtwork(restarted, a, b) {
                    updates += it
                    if (it.sourceRef == b) standIn.complete(it)
                }
            }
            try {
                withTimeout(5_000) {
                    assertEquals("/" + a.substringAfterLast("/"), episodeRequest.path.await())
                    assertNull(episodeRequest.started.await())
                    if (expectedStandIn) assertEquals(Color.BLUE, standIn.await().bitmap?.getPixel(0, 0))
                    assertFalse(binding.isCompleted)
                    assertTrue(updates.none { it.sourceRef == a })
                    assertEquals(2, attempts.get()) // programme seed + pending episode request
                }
            } finally { episodeRequest.release.countDown() }

            binding.await()
            assertEquals(a, updates.last().sourceRef)
            assertEquals(Color.RED, updates.last().bitmap?.getPixel(0, 0))
            assertEquals(expectedStandIn, updates.any { it.sourceRef == b })
            assertEquals(2, attempts.get()) // no programme revalidation or duplicate fetch
        }

    @Test fun uiPublishesColdRetainedPixelsForConcurrentConsumersBeforeBlockedValidationThenSwitchesToProgramme() = runBlocking {
        val warm = cold()
        server.enqueue(picture(Color.RED, "\"old-episode\"", "max-age=1"))
        server.enqueue(picture(Color.BLUE, "\"programme\"", "max-age=100"))
        assertNotNull(warm.load(a))
        assertNotNull(warm.load(b))
        now += 2_000

        val validation = BlockValidation(server)
        val restarted = cold()
        val first = mutableListOf<ArtworkState>()
        val second = mutableListOf<ArtworkState>()
        val firstVisible = CompletableDeferred<Unit>()
        val secondVisible = CompletableDeferred<Unit>()
        val one = async {
            resolveArchiveArtwork(restarted, a, b) { first += it; firstVisible.complete(Unit) }
        }
        val two = async {
            resolveArchiveArtwork(restarted, a, b) { second += it; secondVisible.complete(Unit) }
        }
        try {
            withTimeout(5_000) {
                assertEquals("\"old-episode\"", validation.started.await())
                firstVisible.await()
                secondVisible.await()
                // Neither resolve call has returned, but each real UI state sees the
                // local file before the origin can choose whether it's still current.
                assertFalse(one.isCompleted)
                assertFalse(two.isCompleted)
                for (updates in listOf(first, second)) {
                    assertEquals(a, updates.single().sourceRef)
                    assertEquals(Color.RED, updates.single().bitmap?.getPixel(0, 0))
                }
            }
        } finally { validation.release.countDown() }
        one.await()
        two.await()
        for (updates in listOf(first, second)) {
            assertTrue(updates.drop(1).none { it.sourceRef == a })
            assertEquals(b, updates.last().sourceRef)
            assertEquals(Color.BLUE, updates.last().bitmap?.getPixel(0, 0))
        }
        assertNull(restarted.peek(a))
        assertEquals(3, server.requestCount) // one shared conditional, no fallback request
        offline.set(true)
        assertNull(cold().load(a)) // permanent negative cannot resurrect pixels from disk
    }

    @Test fun uiWithholdsNoCacheMustRevalidateAndPastDeadlinePixelsUntilValidation() = runBlocking {
        val refs = listOf("$a:100", "$a:200", "$a:300")
        val warm = cold()
        for ((ref, directive) in refs.zip(listOf("no-cache", "max-age=1, must-revalidate", "max-age=1"))) {
            server.enqueue(picture(Color.RED, "\"held\"", directive))
            assertNotNull(warm.load(ref))
        }
        now += 2_000
        for ((index, ref) in refs.withIndex()) {
            if (index == refs.lastIndex) now += 8L * 86_400_000
            val validation = BlockValidation(server)
            val restarted = cold()
            val updates = mutableListOf<ArtworkState>()
            val load = async { resolveArchiveArtwork(restarted, ref, null) { updates += it } }
            try {
                assertEquals("\"held\"", withTimeout(5_000) { validation.started.await() })
                assertTrue("No retained UI state for $ref before validation", updates.isEmpty())
            } finally { validation.release.countDown() }
            load.await()
            assertEquals(ArtworkState(null), updates.single())
        }
        assertEquals(6, server.requestCount)
    }

    @Test fun noCacheValidatesEvenOnWarmHitAndNeverServesOffline() = runBlocking {
        val cache = cold()
        server.enqueue(picture(Color.BLUE, "\"one\"", "no-cache"))
        requireNotNull(cache.load(a))
        assertNull(cache.peek(a))
        server.enqueue(MockResponse().setResponseCode(304))
        requireNotNull(cache.load(a))
        server.takeRequest()
        assertEquals("\"one\"", server.takeRequest().getHeader("If-None-Match"))
        offline.set(true)
        assertNull(cold().load(a))
        assertEquals(3, attempts.get())
    }

    @Test fun byteAndEntryBoundsEvictCleanlyWithoutAliasingPublishedVariants() = runBlocking {
        val cache = cold(files = 1)
        server.enqueue(picture(Color.RED, "\"one\""))
        requireNotNull(cache.load(a))
        // Make relative usage ordering deterministic even on coarse filesystems.
        dir.listFiles()!!.single().let { check(it.setLastModified(1_000L)) }
        server.enqueue(picture(Color.BLUE, "\"two\""))
        val variant = "$a:800"
        assertEquals(Color.BLUE, requireNotNull(cache.load(variant)).getPixel(0, 0))
        assertEquals(1, dir.listFiles()!!.count { it.name.endsWith(".art") })
        offline.set(true)
        assertNotNull(cold().load(variant))
        assertNull(cold().load(a))
        offline.set(false)
        server.enqueue(picture(Color.GREEN, "\"three\""))
        assertNotNull(cold(bytes = 24).load(b))
        assertFalse(dir.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        offline.set(true)
        assertNull(cold().load(b))
    }
}
