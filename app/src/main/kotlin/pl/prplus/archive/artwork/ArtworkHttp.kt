package pl.prplus.archive.artwork

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import pl.prplus.archive.catalog.ProgrammeArtwork
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

internal data class ArtworkPayload(val bytes: ByteArray, val mimeType: String? = null)
internal data class ArtworkFetch(val payload: ArtworkPayload?, val retryAfterMs: Long = 0)

internal fun interface ArtworkTransport {
    suspend fun read(art: ProgrammeArtwork): ArtworkFetch
}

/** A separate credentials-free channel. The observed exact endpoint requires no redirects. */
internal class ArtworkHttp(private val client: Call.Factory = clientBuilder().build()) : ArtworkTransport {
    override suspend fun read(art: ProgrammeArtwork): ArtworkFetch {
        val url = art.publisherUri ?: return ArtworkFetch(null)
        return suspendCancellableCoroutine { result ->
            val retryAfter = RetryAfter()
            val requested = Request.Builder().url(url.toString())
                .tag(RetryAfter::class.java, retryAfter)
                .header("Accept", "image/webp, image/jpeg, image/png")
                .header("Accept-Encoding", "identity")
                .header("User-Agent", "PRPlus/0.1 (programme artwork)")
                .build()
            val call = client.newCall(requested)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (result.isActive) result.resume(ArtworkFetch(null))
                }

                override fun onResponse(call: Call, response: Response) {
                    val fetched = try {
                        response.use { read(it, call, retryAfter.serviceUnavailable) { result.isActive } }
                    } catch (_: IOException) {
                        call.cancel()
                        ArtworkFetch(null)
                    }
                    if (result.isActive) result.resume(fetched)
                }
            })
        }
    }

    private fun read(response: Response, call: Call, retryAfter503: String?, active: () -> Boolean): ArtworkFetch {
        val body = response.body
        val type = body?.contentType()
        val coding = response.header("Content-Encoding").orEmpty().lowercase()
        val size = body?.contentLength() ?: -1
        if (response.code != 200 || body == null || type == null || "${type.type}/${type.subtype}" !in RASTER_TYPES ||
            coding !in setOf("", "identity") || size > MAX_IMAGE_BYTES || size == 0L
        ) {
            // Closing an unread OkHttp HTTP/1 body may otherwise drain it.
            call.cancel()
            val header = if (response.code == 503) retryAfter503 else response.header("Retry-After")
            val seconds = header?.takeIf { it.length <= 10 }?.toLongOrNull()?.coerceIn(30, 900) ?: 30L
            return ArtworkFetch(null, if (response.code == 429 || response.code == 503) seconds * 1_000 else 0)
        }
        val output = ByteArrayOutputStream(if (size >= 0) size.toInt() else 8_192)
        val stream = body.byteStream()
        val buffer = ByteArray(8_192)
        while (active()) {
            val count = stream.read(buffer, 0, minOf(buffer.size, MAX_IMAGE_BYTES - output.size() + 1))
            if (count == -1) {
                if (output.size() == 0 || size >= 0 && size != output.size().toLong()) return ArtworkFetch(null)
                return ArtworkFetch(ArtworkPayload(output.toByteArray(), "${type.type}/${type.subtype}"))
            }
            if (count > MAX_IMAGE_BYTES - output.size()) break
            output.write(buffer, 0, count)
        }
        call.cancel()
        return ArtworkFetch(null)
    }

    private class RetryAfter { var serviceUnavailable: String? = null }

    companion object {
        internal const val MAX_IMAGE_BYTES = 1_500_000
        internal val RASTER_TYPES = setOf("image/png", "image/jpeg", "image/webp")
        internal fun clientBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(7, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // Disable OkHttp's implicit 503 Retry-After replay, including "0".
                if (response.code == 503) {
                    chain.request().tag(RetryAfter::class.java)?.serviceUnavailable = response.header("Retry-After")
                    response.newBuilder().removeHeader("Retry-After").build()
                } else response
            }
    }
}
