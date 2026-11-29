package pl.prplus.archive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicStationLogos
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Shared, bounded in-memory image cache. No episode-specific downloads or bundled photos. */
internal class ProgrammeArtworkCache(private val fetch: suspend (String) -> Bitmap?) {
    private val pictures = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failures = LruCache<String, Long>(256)
    private val stations = Mutex()
    private val programmes = Mutex()
    suspend fun load(reference: String): Bitmap? {
        val url = PublicStationLogos.url(reference) ?: PublicArtwork.url(reference) ?: return null
        // LruCache operations are synchronized internally. Hits never wait on HTTP;
        // a miss shares one of two bounded lanes and rechecks once it acquires it.
        // Classify the resolved URL, not the input token: aliases coalesce too.
        pictures.get(url)?.let { return it }
        if (coolingDown(url)) return null
        val lane = if (PublicStationLogos.isAssetUrl(url)) stations else programmes
        return lane.withLock {
            pictures.get(url)?.let { return@withLock it }
            if (coolingDown(url)) return@withLock null
            val bitmap = try { fetch(url) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
            if (bitmap != null) {
                pictures.put(url, bitmap)
                failures.remove(url)
            } else failures.put(url, SystemClock.elapsedRealtime() + 60_000L)
            bitmap
        }
    }

    private fun coolingDown(url: String): Boolean =
        (failures.get(url) ?: 0L) > SystemClock.elapsedRealtime()
}

internal object ProgrammeArtworkLoader {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES).retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS).build()

    private val cache = ProgrammeArtworkCache(::download)
    suspend fun load(reference: String): Bitmap? = cache.load(reference)

    private suspend fun download(url: String): Bitmap? = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).header("Accept", "image/jpeg, image/png, image/webp").build()
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val bitmap = response.use {
                    if (!continuation.isActive) null else try { decode(it) }
                    catch (_: IOException) { null }
                    catch (_: IllegalArgumentException) { null }
                }
                if (continuation.isActive) continuation.resume(bitmap)
            }
        })
    }

    private fun decode(response: Response): Bitmap? {
        return run responseUse@ {
            if (response.code != 200) return@responseUse null
            val body = response.body ?: return@responseUse null
            val mime = body.contentType()?.toString()?.substringBefore(';')?.lowercase()
            if (mime !in setOf("image/jpeg", "image/png", "image/webp", "application/octet-stream") ||
                body.contentLength() > MAX_BYTES) return@responseUse null
            val bytes = ByteArrayOutputStream()
            body.byteStream().use { stream ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (bytes.size() + count > MAX_BYTES) return@responseUse null
                    bytes.write(buffer, 0, count)
                }
            }
            val encoded = bytes.toByteArray()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
            if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
                bounds.outWidth.toLong() * bounds.outHeight > 40_000_000L ||
                bounds.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return@responseUse null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
            BitmapFactory.decodeByteArray(encoded, 0, encoded.size,
                BitmapFactory.Options().apply { inSampleSize = sample })
        }
    }
}
