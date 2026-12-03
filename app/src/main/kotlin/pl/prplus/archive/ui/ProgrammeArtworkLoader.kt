package pl.prplus.archive.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import android.content.Context
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Bounded decoded masters, shared by every display size. The store only receives
 * successfully decoded artwork, never a station HTML page, audio, or an arbitrary URL. */
internal class ProgrammeArtworkCache(
    private val stationFetch: (suspend (String) -> Bitmap?)? = null,
    private val disk: ArtworkDiskStore? = null,
    private val now: () -> Long = System::currentTimeMillis,
    private val resolve: (suspend (String, String?, ArtworkRecord?) -> ArtworkResult)? = null,
    memoryBytes: Int = 16 * 1024 * 1024,
    private val fetch: suspend (String) -> Bitmap?,
) {
    private val pictures = object : LruCache<String, ArtworkRecord>(memoryBytes) {
        override fun sizeOf(key: String, value: ArtworkRecord): Int = value.bitmap.allocationByteCount
    }
    private val failures = LruCache<String, Long>(256)
    private val stations = Mutex()
    private val programmes = Mutex()
    private class Pending(
        val pixels: Mutex = Mutex(), val refresh: Mutex = Mutex(),
        var users: Int = 0, var generation: Long = 0,
    )
    private val pending = mutableMapOf<String, Pending>()

    // Short pixel transactions are independent of validation. Same-source
    // waiters may publish retained pixels without triggering another request.
    private suspend fun <T> forSource(key: String, action: suspend (Pending) -> T): T {
        val slot = synchronized(pending) { pending.getOrPut(key) { Pending() }.also { it.users++ } }
        return try { action(slot) } finally {
            synchronized(pending) { if (--slot.users == 0) pending.remove(key) }
        }
    }
    private data class Source(val url: String, val brand: String?, val key: String, val stationLane: Boolean)
    private fun source(reference: String): Source? {
        val station = PublicStationLogos.url(reference)
        val url = station ?: PublicArtwork.url(reference) ?: return null
        val brand = PublicStationLogos.brandingKey(reference).takeIf { stationFetch != null || resolve != null }
        val key = if (brand == null) "raster-v1-1024:$url" else "station-v1-512:$reference"
        return Source(url, brand, key, station != null || (resolve == null && stationFetch == null && PublicStationLogos.isAssetUrl(url)))
    }

    fun admits(reference: String) = source(reference) != null

    // Main-thread safe: never reads disk or starts HTTP. A stale, still displayable
    // image can stay on screen while load() performs its independent refresh.
    fun peek(reference: String): Bitmap? = source(reference)?.let { retained(pictures.get(it.key)) }

    /** Resolve RAM or disk only, using the same admission and retained-age rules
     * as peek/load. In particular, this never enters a network/refresh lane. */
    suspend fun readRetained(reference: String): Bitmap? {
        val key = source(reference)?.key ?: return null
        pictures.get(key)?.let { return retained(it) }
        return forSource(key) { slot -> slot.pixels.withLock { retained(readRecord(key)) } }
    }

    private suspend fun readRecord(key: String) = pictures.get(key) ?: disk?.read(key)?.also { pictures.put(key, it) }

    /** Notify the caller before waiting on validation, with eligible prior pixels
     * or null after a local miss. The final result remains authoritative.
     * The callback runs on the caller's dispatcher and must not suspend. */
    suspend fun load(reference: String, beforeRefresh: (Bitmap?) -> Unit = {}): Bitmap? {
        val src = source(reference) ?: return null
        val key = src.key
        fun ready(record: ArtworkRecord?) = record?.takeIf { now() < it.policy.freshUntil }?.bitmap
        ready(pictures.get(key))?.let { return it }
        return forSource(key) { slot ->
            val (seen, generation, cached) = slot.pixels.withLock {
                val record = readRecord(key)
                val hit = ready(record)
                if (hit == null) beforeRefresh(retained(record))
                Triple(record, slot.generation, hit)
            }
            if (cached != null) return@forSource cached
            slot.refresh.withLock {
                // Another caller may already have refreshed or invalidated this source.
                val prior = slot.pixels.withLock {
                    if (slot.generation == generation) pictures.get(key) ?: seen else readRecord(key)
                }
                ready(prior)?.let { return@withLock it }
                if (coolingDown(key)) return@withLock retained(prior)
                val result = fetchSource(src, prior)
                // Once a completed result enters the storage transaction, lifecycle
                // cancellation must not leave a rejected prior record on disk.
                withContext(NonCancellable) { applyResult(slot, key, prior, result) }
            }
        }
    }

    private fun retained(record: ArtworkRecord?): Bitmap? {
        val current = now()
        return record?.takeIf {
            current < it.policy.freshUntil || (!it.policy.revalidate && current < it.policy.staleUntil)
        }?.bitmap
    }

    private suspend fun fetchSource(src: Source, prior: ArtworkRecord?): ArtworkResult {
        val networkLane = if (src.stationLane) stations else programmes
        return try {
            networkLane.withLock {
                resolve?.invoke(src.url, src.brand, prior) ?: run {
                    val branded = src.brand?.let {
                        try { stationFetch?.invoke(it) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: IOException) { null }
                        catch (_: RuntimeException) { null }
                    }
                    (branded ?: fetch(src.url))?.let {
                        ArtworkResult.Found(ArtworkRecord(it, ArtworkPolicy.default(now())))
                    } ?: ArtworkResult.Failed(false)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
          catch (_: IOException) { ArtworkResult.Failed(true) }
          catch (_: IllegalArgumentException) { ArtworkResult.Failed(false) }
          catch (_: SecurityException) { ArtworkResult.Failed(true) }
    }

    private suspend fun applyResult(slot: Pending, key: String, prior: ArtworkRecord?, result: ArtworkResult): Bitmap? =
        slot.pixels.withLock {
            slot.generation++
            when (result) {
                is ArtworkResult.Found -> {
                    failures.remove(key)
                    val entry = result.record
                    if (entry.policy.store) {
                        pictures.put(key, entry)
                        disk?.write(key, entry)
                    } else {
                        pictures.remove(key)
                        disk?.remove(key)
                    }
                    entry.bitmap
                }
                is ArtworkResult.Failed -> {
                    // Negative results never become positive/persistent cache entries.
                    failures.put(key, SystemClock.elapsedRealtime() + 60_000L)
                    if (result.transient) retained(prior) else {
                        pictures.remove(key)
                        disk?.remove(key)
                        null
                    }
                }
            }
        }

    private fun coolingDown(key: String): Boolean =
        (failures.get(key) ?: 0L) > SystemClock.elapsedRealtime()
}

private const val DAY = 86_400_000L
internal data class ArtworkPolicy(
    val freshUntil: Long, val staleUntil: Long, val store: Boolean = true,
    val etag: String? = null, val modified: String? = null,
    val maxAgeMs: Long = DAY, val revalidate: Boolean = false,
) {
    companion object {
        fun default(now: Long) = ArtworkPolicy(now + DAY, now + 7 * DAY)
    }
}
internal data class ArtworkRecord(val bitmap: Bitmap, val policy: ArtworkPolicy)
internal sealed interface ArtworkResult {
    data class Found(val record: ArtworkRecord) : ArtworkResult
    data class Failed(val transient: Boolean) : ArtworkResult
}

/** Private representation LRU. Disk access is always off Main. One atomic file
 * binds the validators/expiry and lossless pixels; filenames do not expose URLs. */
internal class ArtworkDiskStore(
    private val dir: File,
    private val maxBytes: Long = 48L * 1024 * 1024,
    private val maxFiles: Int = 256,
) {
    private val lock = Mutex()
    private fun file(key: String) = File(dir, MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) } + ".art")
    private fun trim() {
        val files = dir.listFiles()?.filter { it.name.endsWith(".art") }?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (size <= maxBytes && count <= maxFiles) break
            val len = file.length()
            if (file.delete()) { size -= len; count-- }
        }
    }

    suspend fun read(key: String): ArtworkRecord? = withContext(Dispatchers.IO) {
        lock.withLock {
            val f = file(key)
            try {
                if (!f.isFile) return@withLock null
                require(f.length() in 1..minOf(maxBytes, 6L * 1024 * 1024))
                val result = DataInputStream(f.inputStream().buffered()).use { input ->
                    require(input.readInt() == 1)
                    val policy = ArtworkPolicy(input.readLong(), input.readLong(), true,
                        input.readUTF().ifEmpty { null }, input.readUTF().ifEmpty { null }, input.readLong(), input.readBoolean())
                    val bytes = input.readBytes()
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..1024 && bounds.outHeight in 1..1024 && bounds.outMimeType == "image/png")
                    ArtworkRecord(requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)), policy)
                }
                f.setLastModified(System.currentTimeMillis())
                result
            } catch (_: IOException) { deleteBestEffort(f); null }
              catch (_: IllegalArgumentException) { deleteBestEffort(f); null }
              catch (_: SecurityException) { null }
        }
    }

    suspend fun write(key: String, value: ArtworkRecord) = withContext(Dispatchers.IO) {
        lock.withLock {
            val f = file(key)
            val tmp = File(dir, f.name + ".tmp")
            try {
                if (!dir.isDirectory && !dir.mkdirs()) return@withLock
                // Only known cache temporaries are removed. Serialize writes to keep the disk bound.
                dir.listFiles()?.filter { it.name.endsWith(".art.tmp") }?.forEach { it.delete() }
                DataOutputStream(tmp.outputStream().buffered()).use {
                    it.writeInt(1)
                    it.writeLong(value.policy.freshUntil)
                    it.writeLong(value.policy.staleUntil)
                    it.writeUTF(value.policy.etag.orEmpty()); it.writeUTF(value.policy.modified.orEmpty())
                    it.writeLong(value.policy.maxAgeMs); it.writeBoolean(value.policy.revalidate)
                    if (!value.bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoding failed")
                }
                if (tmp.length() <= maxBytes && tmp.renameTo(f)) trim() else f.delete()
            } catch (_: IOException) { deleteBestEffort(f) }
              catch (_: SecurityException) { /* disk is optional */ }
            finally { deleteBestEffort(tmp) }
        }
    }

    private fun deleteBestEffort(file: File) {
        try { file.delete() } catch (_: SecurityException) { /* app cache may be unavailable */ }
    }

    suspend fun remove(key: String) = withContext(Dispatchers.IO) { lock.withLock { deleteBestEffort(file(key)) } }
}

internal object ProgrammeArtworkLoader {
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
        .cookieJar(CookieJar.NO_COOKIES).retryOnConnectionFailure(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS).build()

    @Volatile private var shared: ProgrammeArtworkCache? = null
    fun cache(context: Context): ProgrammeArtworkCache = shared ?: synchronized(this) {
        shared ?: ArtworkHttp(http).cache(ArtworkDiskStore(File(context.applicationContext.cacheDir, "artwork-v1")))
            .also { shared = it }
    }
}

// Reuse the existing strict OkHttp transport. Its HTTP disk cache is deliberately
// not enabled: only validated, successfully decoded masters (also composite SVG
// station logos) are retained, not raw pages/error responses.
internal class ArtworkHttp(private val http: OkHttpClient, private val now: () -> Long = System::currentTimeMillis) {
    fun cache(disk: ArtworkDiskStore) = ProgrammeArtworkCache(disk = disk, now = now, resolve = ::resolve) {
        error("Production artwork requests use the validated resolver")
    }

    private val MAX_BYTES = 4 * 1024 * 1024
    private val PAGE_BYTES = 4 * 1024 * 1024
    private val CSS_BYTES = 2 * 1024 * 1024
    private val SVG_BYTES = 256 * 1024
    private val rasterMimes = setOf("image/jpeg", "image/png", "image/webp", "application/octet-stream")
    private val svgMimes = setOf("image/svg+xml", "application/xml", "text/xml", "application/octet-stream")
    private data class Payload(val mime: String, val bytes: ByteArray, val policy: ArtworkPolicy, val unchanged: Boolean = false)

    private suspend fun resolve(url: String, brand: String?, prior: ArtworkRecord?): ArtworkResult {
        if (brand != null) {
            val policies = mutableListOf<ArtworkPolicy>()
            val bitmap = try { downloadBrand(brand, policies) }
                catch (c: CancellationException) { throw c }
                catch (_: IOException) { null }
                catch (_: RuntimeException) { null }
            if (bitmap != null && policies.isNotEmpty()) {
                val policy = ArtworkPolicy(policies.minOf { it.freshUntil }, policies.minOf { it.staleUntil },
                    policies.all { it.store })
                return ArtworkResult.Found(ArtworkRecord(bitmap, policy))
            }
        }
        // Composite station masters never carry a raw asset validator.
        val conditional = prior?.policy?.takeIf { it.etag != null || it.modified != null }
        val payload = get(url, "image/jpeg, image/png, image/webp", MAX_BYTES, rasterMimes, conditional)
            ?: return ArtworkResult.Failed(false)
        val image = if (payload.unchanged) prior?.bitmap else withContext(Dispatchers.Default) { decodeRaster(payload.bytes) }
        if (image == null) return ArtworkResult.Failed(false)
        val policy = if (brand == null) payload.policy else payload.policy.copy(
            freshUntil = minOf(payload.policy.freshUntil, now() + 10 * 60_000L))
        return ArtworkResult.Found(ArtworkRecord(image, policy))
    }

    private suspend fun downloadBrand(key: String, policies: MutableList<ArtworkPolicy>): Bitmap? = withTimeoutOrNull(12_000L) {
        withContext(Dispatchers.Default) {
            val brand = PublicStationBranding.resolve(key) { url, css ->
                val allowed = if (css) setOf("text/css") else setOf("text/html", "application/xhtml+xml")
                // An unavailable stylesheet must not use the whole station
                // budget before the known primary image can be fetched.
                withTimeoutOrNull(if (css) 2_500L else 5_000L) {
                    try { get(url, if (css) "text/css" else "text/html", if (css) CSS_BYTES else PAGE_BYTES, allowed)
                        ?.also { policies.add(it.policy) }?.bytes?.toString(Charsets.UTF_8)
                    } catch (_: IOException) { null }
                }
            } ?: return@withContext null
            val bitmap = when (val logo = brand.logo) {
                is StationLogoSource.InlineSvg -> SafeStationSvg.render(logo.xml)
                is StationLogoSource.ImageUrl -> {
                    val svg = logo.url.substringBefore('?').endsWith(".svg", ignoreCase = true)
                    val payload = get(logo.url, "image/svg+xml, image/jpeg, image/png, image/webp",
                        if (svg) SVG_BYTES else MAX_BYTES, rasterMimes + svgMimes) ?: return@withContext null
                    policies.add(payload.policy)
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

    /** Only callers with admitted artwork references or scoped station resources reach this transport. */
    private suspend fun get(url: String, accept: String, limit: Int, mimes: Set<String>, prior: ArtworkPolicy? = null): Payload? =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("Accept", accept).apply {
                prior?.etag?.let { header("If-None-Match", it) }
                prior?.modified?.let { header("If-Modified-Since", it) }
            }.build()
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        Result.success(response.use { if (continuation.isActive) read(it, limit, mimes, prior) else null })
                    } catch (error: IOException) { Result.failure(error) }
                      catch (error: IllegalArgumentException) { Result.failure(error) }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            })
        }

    private fun read(response: Response, limit: Int, mimes: Set<String>, prior: ArtworkPolicy?): Payload? {
        if (response.code in 500..599 || response.code == 429 || response.code == 408)
            throw IOException("Artwork temporarily unavailable")
        val current = now()
        val cc = response.cacheControl
        val validated = response.code == 304 && prior != null
        val date = response.headers.getDate("Date")?.time ?: current
        val lifetime = when {
            cc.noCache -> 0L
            cc.maxAgeSeconds >= 0 -> cc.maxAgeSeconds * 1000L
            response.headers.getDate("Expires") != null -> response.headers.getDate("Expires")!!.time - date
            validated -> prior!!.maxAgeMs
            else -> DAY
        }.coerceIn(0L, DAY)
        val age = maxOf((current - date).coerceAtLeast(0),
            (response.header("Age")?.toLongOrNull() ?: 0L).coerceIn(0, Int.MAX_VALUE.toLong()) * 1000)
        val expires = current + (lifetime - age).coerceAtLeast(0L)
        val mustValidate = cc.mustRevalidate || cc.noCache ||
            (validated && response.header("Cache-Control") == null && prior!!.revalidate)
        val stale = if (mustValidate) expires else current + (7 * DAY - age).coerceAtLeast(0L)
        val policy = ArtworkPolicy(expires, stale, !cc.noStore && response.header("Vary")?.contains("*") != true,
            response.header("ETag")?.takeIf { it.length <= 1024 } ?: prior?.etag?.takeIf { validated },
            response.header("Last-Modified")?.takeIf { it.length <= 1024 } ?: prior?.modified?.takeIf { validated },
            lifetime, mustValidate)
        if (validated) return Payload("", byteArrayOf(), policy, true)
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
        return Payload(mime, bytes.toByteArray(), policy)
    }

    private fun decodeRaster(encoded: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(encoded, 0, encoded.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong() * bounds.outHeight > 40_000_000L ||
            bounds.outMimeType !in setOf("image/jpeg", "image/png", "image/webp")) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) > 1024 * sample) sample *= 2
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
