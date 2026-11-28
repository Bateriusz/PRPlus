package pl.prplus.archive.artwork

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import pl.prplus.archive.catalog.ProgrammeArtwork
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Granted for this exact artwork by trusted build policy, not by the publisher page or the user switch. */
internal data class ArtworkGrant(
    val artwork: ProgrammeArtwork,
    val policyVersion: String,
    val diskAllowed: Boolean,
    val attribution: String? = null,
) {
    init {
        require(artwork.publisherImageId != null && policyVersion.isNotBlank())
    }
}

internal interface ArtworkAccess {
    val sourceAvailable: Boolean
    fun authorize(art: ProgrammeArtwork): ArtworkGrant?

    // Publisher terms and asset-specific display/caching approval have not been established.
    data object Disabled : ArtworkAccess {
        override val sourceAvailable = false
        override fun authorize(art: ProgrammeArtwork): ArtworkGrant? = null
    }
}

/**
 * Coalesced reads keyed by policy and exact publisher revision identity. The
 * first/last visible consumers start/cancel an exchange; no background pool
 * traverses the archive. All disk access, parsing of image bounds, and decode
 * run on IO. Successful disk data contains no catalogue/episode information.
 */
internal class ArtworkLoader(
    directory: () -> File,
    private val transport: ArtworkTransport = ArtworkHttp(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val diskLimit: Long = 20L * 1024 * 1024,
    private val diskAgeMs: Long = 7L * 24 * 60 * 60 * 1_000,
    private val requestPacingMs: Long = 180L,
) : Closeable {
    private val folder by lazy(directory)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private val fileLock = Mutex()
    private val paceLock = Mutex()
    private val slots = Semaphore(2)
    private val decodeSlots = Semaphore(2)
    private val inFlight = mutableMapOf<String, Flight>()
    private val negative = LruCache<String, Long>(128)
    private val bitmaps = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    // A few small wire bodies avoid reopening the same non-persistable photo at
    // different UI bucket sizes; never display them after the access gate closes.
    private val payloads = object : LruCache<String, ArtworkPayload>(3 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ArtworkPayload) = value.bytes.size
    }
    private val enabled = AtomicBoolean()
    private val foreground = AtomicBoolean()
    private val epoch = AtomicLong()
    private val blockedUntil = AtomicLong()
    private var lastStart = 0L

    fun setEnabled(allow: Boolean) {
        if (enabled.getAndSet(allow) && !allow) epoch.incrementAndGet()
    }
    fun setForeground(allow: Boolean) { foreground.set(allow) }

    suspend fun cancelPending() = lock.withLock {
        inFlight.values.forEach { it.bytes.cancel() }
        inFlight.clear()
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        epoch.incrementAndGet()
        cancelPending()
        lock.withLock {
            bitmaps.evictAll()
            payloads.evictAll()
            negative.evictAll()
        }
        fileLock.withLock {
            if (folder.listFiles().orEmpty().filter(File::isFile).map(File::delete).any { !it }) throw IOException("Artwork cache clear failed")
        }
    }

    suspend fun load(art: ProgrammeArtwork, grant: ArtworkGrant, size: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (!enabled.get() || grant.artwork != art) return@withContext null
        val locator = art.publisherUri ?: return@withContext null
        val generation = epoch.get()
        val asset = "${grant.policyVersion}:${grant.diskAllowed}:$locator".digest()
        val bucket = listOf(96, 192, 384, 768).firstOrNull { it >= size } ?: 768
        val key = "$asset:$bucket"
        lock.withLock { bitmaps.get(key) }?.let { return@withContext it.takeIf { active(generation) } }
        val job = lock.withLock {
            if (!active(generation)) return@withContext null
            inFlight.getOrPut(asset) {
                Flight(scope.async { read(asset, art, grant, generation) })
            }.also { it.consumers++ }
        }
        try {
            val data = job.bytes.await() ?: return@withContext null
            currentCoroutineContext().ensureActive()
            if (!active(generation)) return@withContext null
            val image = decodeSlots.withPermit {
                if (active(generation)) decode(data.bytes, bucket) else null
            }
            if (image == null) {
                if (active(generation)) rejectCorrupt(asset, generation)
                return@withContext null
            }
            currentCoroutineContext().ensureActive()
            lock.withLock {
                if (active(generation)) image.also { bitmaps.put(key, it) } else null
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            currentCoroutineContext().ensureActive()
            null // a shared flight was explicitly canceled by disable or lifecycle
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (--job.consumers == 0 && inFlight[asset] === job) {
                        inFlight.remove(asset)
                        if (!job.bytes.isCompleted) job.bytes.cancel()
                    }
                }
            }
        }
    }

    private suspend fun read(asset: String, art: ProgrammeArtwork, grant: ArtworkGrant, generation: Long): ArtworkPayload? {
        if (!active(generation)) return null
        lock.withLock { payloads.get(asset) }?.let { return it }
        val file = File(folder, "$asset.art")
        if (grant.diskAllowed) {
            val cached = fileLock.withLock { diskRead(file) }
            if (cached != null && dimensions(cached.bytes) != null) {
                lock.withLock { if (active(generation)) payloads.put(asset, cached) }
                return cached
            }
            if (cached != null) fileLock.withLock { file.delete() }
        }
        if (!networkAllowed(generation) || lock.withLock { (negative.get(asset) ?: 0L) > nowMs() }) return null
        return slots.withPermit {
            if (!pace(generation)) return@withPermit null
            val fetched = transport.read(art)
            currentCoroutineContext().ensureActive()
            if (!active(generation)) return@withPermit null
            val data = fetched.payload?.takeIf {
                if (dimensions(it.bytes, it.mimeType) == null) false else decodeSlots.withPermit {
                    decode(it.bytes, 96)?.let { sample -> sample.recycle(); true } ?: false
                }
            }
            if (data == null) {
                val until = nowMs() + fetched.retryAfterMs.coerceIn(30_000, 900_000)
                if (fetched.retryAfterMs > 0) blockedUntil.updateAndGet { maxOf(it, until) }
                lock.withLock { if (active(generation)) negative.put(asset, until) }
                return@withPermit null
            }
            if (grant.diskAllowed) fileLock.withLock {
                if (active(generation)) diskWrite(file, data.bytes)
            }
            lock.withLock { if (active(generation)) payloads.put(asset, data) }
            data
        }
    }

    private suspend fun rejectCorrupt(asset: String, generation: Long) {
        lock.withLock {
            if (!active(generation)) return@withLock
            payloads.remove(asset)
            negative.put(asset, nowMs() + 30_000)
        }
        fileLock.withLock { if (active(generation)) File(folder, "$asset.art").delete() }
    }

    private suspend fun pace(generation: Long): Boolean = paceLock.withLock {
        val elapsed = android.os.SystemClock.elapsedRealtime()
        if (lastStart != 0L) delay((lastStart + requestPacingMs - elapsed).coerceAtLeast(0))
        if (!networkAllowed(generation) || nowMs() < blockedUntil.get()) return@withLock false
        lastStart = android.os.SystemClock.elapsedRealtime()
        true
    }

    private fun active(generation: Long) = enabled.get() && epoch.get() == generation
    private fun networkAllowed(generation: Long) = active(generation) && foreground.get()

    private fun diskRead(file: File): ArtworkPayload? {
        return try {
            if (!file.isFile) null
            else if (file.length() !in 1..ArtworkHttp.MAX_IMAGE_BYTES.toLong() || nowMs() - file.lastModified() !in 0..diskAgeMs) {
                file.delete()
                null
            } else {
                val n = file.length().toInt()
                val bytes = ByteArray(n)
                file.inputStream().use { stream ->
                    var read = 0
                    while (read < n) {
                        val count = stream.read(bytes, read, n - read)
                        if (count < 0) return null
                        read += count
                    }
                    if (stream.read() != -1) return null
                }
                ArtworkPayload(bytes)
            }
        } catch (_: IOException) { null }
    }

    private fun diskWrite(file: File, bytes: ByteArray) {
        if (bytes.size > diskLimit) return
        try {
            if (!folder.exists() && !folder.mkdirs()) return
            val old = folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".art") && it != file }
                .sortedBy { it.lastModified() }
            var stored = old.sumOf { it.length() }
            for (entry in old) {
                val size = entry.length()
                if (nowMs() - entry.lastModified() !in 0..diskAgeMs || stored + bytes.size > diskLimit) {
                    if (entry.delete()) stored -= size
                }
            }
            if (stored + bytes.size > diskLimit) return
            val temp = File(folder, "${file.name}.tmp")
            try {
                temp.writeBytes(bytes)
                temp.setLastModified(nowMs())
                temp.renameTo(file)
            } finally { temp.delete() }
        } catch (_: IOException) {
            // An eviction/low-storage failure never interrupts the UI or audio.
        }
    }

    private fun dimensions(bytes: ByteArray, advertised: String? = null): Pair<Int, Int>? {
        // Signature and decoded type must agree: BitmapFactory can also
        // recognise other platform formats, which are outside this contract.
        if (bytes.size !in 1..ArtworkHttp.MAX_IMAGE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        return (width to height).takeIf {
            bounds.outMimeType in ArtworkHttp.RASTER_TYPES && (advertised == null || bounds.outMimeType == advertised) && width in 1..4_096 && height in 1..4_096 &&
                width.toLong() * height <= 10_000_000L
        }
    }

    private fun decode(bytes: ByteArray, bucket: Int): Bitmap? {
        val (width, height) = dimensions(bytes) ?: return null
        var down = 1
        while (maxOf(width, height) / down > bucket) down *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = down })
    }

    private fun String.digest() = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        .joinToString("") { "%02x".format(it) }

    override fun close() { enabled.set(false); foreground.set(false); scope.cancel() }

    private class Flight(val bytes: Deferred<ArtworkPayload?>, var consumers: Int = 0)
}
