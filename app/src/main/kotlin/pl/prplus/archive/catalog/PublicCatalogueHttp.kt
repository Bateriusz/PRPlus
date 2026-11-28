package pl.prplus.archive.catalog

import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Clock
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.GZIPInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal fun interface PublicCatalogueTransport {
    suspend fun read(path: String, clock: Clock): String
}

internal class PublicCatalogueRejection(
    val failure: SourceFailure,
    val retryNotBefore: Instant? = null,
    val localListingFailure: Boolean = false,
) : Exception()

internal fun malformedPublicCatalogue(): Nothing = throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA)

/**
 * No cookies/auth headers, HTTP redirect following, media requests or persistent HTTP cache.
 * The sole production origin is used for ordinary, user-triggered directory/page GETs.
 */
internal class PublicCatalogueHttp(
    private val origin: URI = PRODUCTION_ORIGIN,
    private val intervalMillis: Long = 1_250,
) : PublicCatalogueTransport {
    private val gate = if (origin == PRODUCTION_ORIGIN) PRODUCTION_GATE else QuotaGate()

    override suspend fun read(path: String, clock: Clock): String {
        if (!CATALOGUE_PATH.matches(path)) malformedPublicCatalogue()
        return gate.serial.withLock {
            gate.retryAt.get()?.takeIf { it.isAfter(clock.instant()) }?.let {
                throw PublicCatalogueRejection(SourceFailure.RATE_LIMITED, it)
            }
            delay(intervalMillis)
            readAsync(path, clock)
        }
    }

    private suspend fun readAsync(path: String, clock: Clock): String =
        suspendCancellableCoroutine { continuation ->
            val retryCapture = RetryAfterCapture()
            val request = Request.Builder()
                .url(origin.resolve(path).toString())
                .tag(RetryAfterCapture::class.java, retryCapture)
                .header("Accept", "text/html")
                .header("Accept-Encoding", "gzip")
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "PRPlus/0.1 (catalogue metadata)")
                .build()
            val call = CLIENT.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e.asSourceRejection())
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use { readMarkup(it, clock, retryCapture.forServiceUnavailable) { continuation.isActive } }
                        if (result != null && continuation.isActive) continuation.resume(result)
                    } catch (e: PublicCatalogueRejection) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(e.asSourceRejection())
                    }
                }
            })
        }

    private fun IOException.asSourceRejection(): PublicCatalogueRejection =
        PublicCatalogueRejection(
            when (this) {
                is UnknownHostException -> SourceFailure.OFFLINE
                is InterruptedIOException -> SourceFailure.TIMEOUT
                is CharacterCodingException -> SourceFailure.INVALID_METADATA
                else -> SourceFailure.TEMPORARILY_UNAVAILABLE
            },
        )

    private fun readMarkup(
        response: Response,
        clock: Clock,
        retryAfter503: String?,
        active: () -> Boolean,
    ): String? {
        when (response.code) {
            200 -> Unit
            401, 403, 451 -> throw PublicCatalogueRejection(SourceFailure.NOT_AUTHORIZED)
            429 -> {
                val retryAt = maxOf(
                    clock.instant().plusSeconds(30),
                    retryAfter(response.header("Retry-After"), clock) ?: Instant.MIN,
                )
                gate.retryAt.updateAndGet { prior -> maxOf(prior ?: retryAt, retryAt) }
                throw PublicCatalogueRejection(SourceFailure.RATE_LIMITED, retryAt)
            }
            503 -> throw PublicCatalogueRejection(
                SourceFailure.TEMPORARILY_UNAVAILABLE, retryAfter(retryAfter503, clock),
            )
            in 500..599 -> throw PublicCatalogueRejection(SourceFailure.TEMPORARILY_UNAVAILABLE)
            // Never follow a redirect. Only a single listing, not the archive, may have moved.
            in 300..399, 404, 410 -> throw PublicCatalogueRejection(
                SourceFailure.INVALID_METADATA, localListingFailure = true,
            )
            else -> malformedPublicCatalogue()
        }
        val body = response.body ?: malformedPublicCatalogue()
        if (body.contentType()?.let { it.type == "text" && it.subtype == "html" } != true ||
            body.contentLength() > MAX_BYTES
        ) throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA, localListingFailure = true)
        val coding = response.header("Content-Encoding").orEmpty().trim().lowercase()
        if (coding !in setOf("", "identity", "gzip")) malformedPublicCatalogue()
        val output = ByteArrayOutputStream()
        body.byteStream().use { stream ->
            val input = if (coding == "gzip") GZIPInputStream(stream) else stream
            input.use {
                val buffer = ByteArray(8_192)
                while (active()) {
                    val size = input.read(buffer)
                    if (size == -1) {
                        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString()
                    }
                    if (size > MAX_BYTES - output.size()) malformedPublicCatalogue()
                    output.write(buffer, 0, size)
                }
            }
        }
        return null
    }

    private fun retryAfter(value: String?, clock: Clock): Instant? {
        val text = value?.takeIf { it.length <= 64 }?.trim() ?: return null
        text.toLongOrNull()?.takeIf { it >= 0 }?.let {
            val latest = Instant.ofEpochMilli(Long.MAX_VALUE)
            return runCatching { clock.instant().plusSeconds(it).coerceAtMost(latest) }.getOrNull() ?: latest
        }
        return runCatching { ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull()
    }

    private class RetryAfterCapture {
        var forServiceUnavailable: String? = null
    }

    private class QuotaGate {
        val serial = Mutex()
        val retryAt = AtomicReference<Instant?>(null)
    }

    companion object {
        private val PRODUCTION_ORIGIN = URI.create("https://www.polskieradio.pl")
        private val PRODUCTION_GATE = QuotaGate()
        private const val MAX_BYTES = 2_000_000L
        private val CLIENT = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // The repository, not OkHttp's follow-up policy, owns 503
                // retry deadlines. Do not expose upstream header text to that
                // policy; keep it separately for the bounded app decoder.
                if (response.code == 503) {
                    chain.request().tag(RetryAfterCapture::class.java)?.forServiceUnavailable =
                        response.header("Retry-After")?.takeIf { it.length <= 64 }
                    response.newBuilder().removeHeader("Retry-After").build()
                } else response
            }
            .callTimeout(13, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
        private val CATALOGUE_PATH = Regex(
            """/[a-z0-9-]+/audycje(?:/[a-z0-9-]{1,180},[1-9][0-9]{0,8}""" +
                """(?:\?page=[1-9][0-9]{0,4}|/odcinek/[a-z0-9-]{1,180},$UUID_PATTERN)?)?""",
        )
    }
}
