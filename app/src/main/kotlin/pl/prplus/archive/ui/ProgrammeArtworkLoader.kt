package pl.prplus.archive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pl.prplus.archive.catalog.PublicStationBranding
import pl.prplus.archive.catalog.StationLogoSource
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
internal class ProgrammeArtworkCache(
    private val stationFetch: (suspend (String) -> Bitmap?)? = null,
    private val fetch: suspend (String) -> Bitmap?,
) {
    private val pictures = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failures = LruCache<String, Long>(256)
    private val stations = Mutex()
    private val programmes = Mutex()
    suspend fun load(reference: String): Bitmap? {
        val url = PublicStationLogos.url(reference) ?: PublicArtwork.url(reference) ?: return null
        // A composed station brand is not a raw programme image. Separate
        // cache identities even when a programme references the old logo URL.
        val brand = PublicStationLogos.brandingKey(reference).takeIf { stationFetch != null }
        val key = if (brand != null) reference else url
        // LruCache operations are synchronized internally. Hits never wait on HTTP;
        // a miss shares one of two bounded lanes and rechecks once it acquires it.
        // In the legacy/raw-only cache aliases coalesce by URL; in the branded
        // cache a programme alias stays in the programme lane.
        pictures.get(key)?.let { return it }
        if (coolingDown(key)) return null
        val lane = if (PublicStationLogos.url(reference) != null ||
            (stationFetch == null && PublicStationLogos.isAssetUrl(url))) stations else programmes
        return lane.withLock {
            pictures.get(key)?.let { return@withLock it }
            if (coolingDown(key)) return@withLock null
            val branded = if (brand != null) try {
                stationFetch?.invoke(brand)
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: IOException) { null }
              catch (_: RuntimeException) { null }
            else null
            val bitmap = branded ?: try { fetch(url) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
            if (bitmap != null) {
                pictures.put(key, bitmap)
                failures.remove(key)
            } else failures.put(key, SystemClock.elapsedRealtime() + 60_000L)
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

    private const val PAGE_BYTES = 4 * 1024 * 1024
    private const val CSS_BYTES = 2 * 1024 * 1024
    private const val SVG_BYTES = 256 * 1024
    private val rasterMimes = setOf("image/jpeg", "image/png", "image/webp", "application/octet-stream")
    private val svgMimes = setOf("image/svg+xml", "application/xml", "text/xml", "application/octet-stream")
    private val cache = ProgrammeArtworkCache(stationFetch = ::downloadBrand, fetch = ::download)
    suspend fun load(reference: String): Bitmap? = cache.load(reference)

    private data class Payload(val mime: String, val bytes: ByteArray)

    private suspend fun downloadBrand(key: String): Bitmap? = withTimeoutOrNull(12_000L) {
        withContext(Dispatchers.Default) {
            val brand = PublicStationBranding.resolve(key) { url, css ->
                val allowed = if (css) setOf("text/css") else setOf("text/html", "application/xhtml+xml")
                // An unavailable stylesheet must not use the whole station
                // budget before the known primary image can be fetched.
                withTimeoutOrNull(if (css) 2_500L else 5_000L) {
                    get(url, if (css) "text/css" else "text/html", if (css) CSS_BYTES else PAGE_BYTES, allowed)
                        ?.bytes?.toString(Charsets.UTF_8)
                }
            } ?: return@withContext null
            val bitmap = when (val logo = brand.logo) {
                is StationLogoSource.InlineSvg -> SafeStationSvg.render(logo.xml)
                is StationLogoSource.ImageUrl -> {
                    val svg = logo.url.substringBefore('?').endsWith(".svg", ignoreCase = true)
                    val payload = get(logo.url, "image/svg+xml, image/jpeg, image/png, image/webp",
                        if (svg) SVG_BYTES else MAX_BYTES, rasterMimes + svgMimes) ?: return@withContext null
                    if (svg || payload.mime in (svgMimes - "application/octet-stream") ||
                        (payload.mime == "application/octet-stream" && payload.bytes.firstOrNull { (it.toInt() and 0xff) > 32 } == '<'.code.toByte())) {
                        if (payload.bytes.size <= SVG_BYTES) SafeStationSvg.render(payload.bytes.toString(Charsets.UTF_8)) else null
                    } else decodeRaster(payload.bytes)
                }
            } ?: return@withContext null
            try { composeStationBrand(bitmap, brand.backgroundArgb) }
            finally { bitmap.recycle() }
        }
    }

    private suspend fun download(url: String): Bitmap? {
        val payload = get(url, "image/jpeg, image/png, image/webp", MAX_BYTES, rasterMimes) ?: return null
        return withContext(Dispatchers.Default) { decodeRaster(payload.bytes) }
    }

    /** Only callers with admitted artwork references or scoped station resources reach this transport. */
    private suspend fun get(url: String, accept: String, limit: Int, mimes: Set<String>): Payload? =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("Accept", accept).build()
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val payload = response.use {
                        if (!continuation.isActive) null else try { read(it, limit, mimes) }
                        catch (_: IOException) { null }
                        catch (_: IllegalArgumentException) { null }
                    }
                    if (continuation.isActive) continuation.resume(payload)
                }
            })
        }

    private fun read(response: Response, limit: Int, mimes: Set<String>): Payload? {
        if (response.code != 200) return null
        val body = response.body ?: return null
        val mime = body.contentType()?.toString()?.substringBefore(';')?.lowercase() ?: return null
        if (mime !in mimes || body.contentLength() > limit) return null
        val bytes = ByteArrayOutputStream()
        body.byteStream().use { stream ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > limit) return null
                bytes.write(buffer, 0, count)
            }
        }
        return Payload(mime, bytes.toByteArray())
    }

    private fun decodeRaster(encoded: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong() * bounds.outHeight > 40_000_000L ||
            bounds.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        return BitmapFactory.decodeByteArray(encoded, 0, encoded.size,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/** Cache the actual mark and its resolved background together. Only station art
 * is composed; programme images keep their original transparent Fit frame. */
internal fun composeStationBrand(logo: Bitmap, backgroundArgb: Int): Bitmap {
    val result = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(backgroundArgb)
    val scale = 440f / maxOf(logo.width, logo.height)
    val width = logo.width * scale
    val height = logo.height * scale
    val rect = RectF((512f - width) / 2, (512f - height) / 2, (512f + width) / 2, (512f + height) / 2)
    canvas.drawBitmap(logo, null, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return result
}
