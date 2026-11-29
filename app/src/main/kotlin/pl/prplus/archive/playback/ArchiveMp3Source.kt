package pl.prplus.archive.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.mp3.Mp3Extractor
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicReference

internal enum class PlaybackIssue { CONNECTION, TIMEOUT, UNAVAILABLE, UNSUPPORTED, BLOCKED, NO_SEEK, OTHER }

@OptIn(UnstableApi::class)
internal class Mp3Fault(
    val issue: PlaybackIssue,
    httpCode: Int? = null,
    // Only caller-controlled buckets, never raw headers, redirect targets or URLs.
    mime: String? = null,
) : DataSourceException(
    if (httpCode == null) issue.name else "${issue.name} http=$httpCode mime=$mime",
    when (issue) {
        PlaybackIssue.CONNECTION -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        PlaybackIssue.TIMEOUT -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        PlaybackIssue.UNAVAILABLE -> PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
        PlaybackIssue.UNSUPPORTED -> PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
        PlaybackIssue.BLOCKED -> PlaybackException.ERROR_CODE_IO_NO_PERMISSION
        PlaybackIssue.NO_SEEK -> PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        PlaybackIssue.OTHER -> PlaybackException.ERROR_CODE_IO_UNSPECIFIED
    },
)

internal object ArchiveMediaOrigin {
    private val mp3Path = Regex("/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.mp3")

    fun allows(url: HttpUrl): Boolean =
        url.isHttps && url.host == "static.prsa.pl" && url.port == 443 &&
            url.username.isEmpty() && url.password.isEmpty() && url.encodedQuery == null &&
            url.encodedFragment == null && mp3Path.matches(url.encodedPath)
}

/** Each ProgressiveMediaSource owns independent seek capability for its exact HTTP representation. */
@OptIn(UnstableApi::class)
internal class ArchiveMp3Source(private val client: OkHttpClient = productionHttp) {
    fun create(item: MediaItem, allowSeek: Boolean = true): ProgressiveMediaSource {
        // Opening at byte zero with a Range request proves real server support.
        var seekableResponse = false
        val sourceClient = client.newBuilder()
            .addInterceptor(ArchiveMediaRequests(requestRanges = allowSeek) { seekableResponse = it })
            .build()
        val http = OkHttpDataSource.Factory(sourceClient).setUserAgent("PRPlus/0.1 (Android archive player)")
        return ProgressiveMediaSource.Factory(
            DataSource.Factory { checkedMediaStream(http.createDataSource()) },
            ExtractorsFactory {
                val mp3 = Mp3Extractor(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
                arrayOf(object : Extractor by mp3 {
                    override fun init(output: ExtractorOutput) {
                        mp3.init(object : ExtractorOutput by output {
                            override fun seekMap(seekMap: SeekMap) {
                                output.seekMap(if (allowSeek && seekableResponse) seekMap else SeekMap.Unseekable(seekMap.durationUs))
                            }
                        })
                    }
                })
            },
        ).setLoadErrorHandlingPolicy(explicitRetryOnly)
            .setContinueLoadingCheckIntervalBytes(64 * 1024)
            .createMediaSource(item)
    }

    private fun checkedMediaStream(delegate: DataSource): DataSource = object : DataSource by delegate {
        override fun open(dataSpec: DataSpec): Long = sanitized { delegate.open(dataSpec) }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            sanitized { delegate.read(buffer, offset, length) }

        override fun close() = sanitized { delegate.close() }

        private inline fun <T> sanitized(block: () -> T): T = try {
            block()
        } catch (error: IOException) {
            // ExoPlayer serializes the top-level DataSource error code across the session.
            // Never forward a network exception with an origin URL or raw response.
            var detail: Throwable? = error
            repeat(8) {
                val current = detail ?: return@repeat
                if (current is Mp3Fault) throw current
                if (current is SocketTimeoutException) throw Mp3Fault(PlaybackIssue.TIMEOUT)
                detail = current.cause
            }
            throw Mp3Fault(PlaybackIssue.CONNECTION)
        }
    }

    companion object {
        // A minimum retry count of zero alone only controls when errors surface.
        // TIME_UNSET prevents the progressive loader from starting another request.
        private val explicitRetryOnly = object : DefaultLoadErrorHandlingPolicy(0) {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
        }

        internal fun httpBuilder(): OkHttpClient.Builder = OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            // Stop OkHttp's special implicit `503 Retry-After: 0` replay.
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build()
                else response
            }

        private val productionHttp by lazy { httpBuilder().build() }
    }
}

/** Only the typed public archive origin can receive requests, including redirects and byte seeks. */
internal class ArchiveMediaRequests(
    private val requestRanges: Boolean,
    private val rangeObserved: (Boolean) -> Unit,
) : Interceptor {
    private val seekIdentity = AtomicReference<ArchiveRepresentation?>(null)

    override fun intercept(chain: Interceptor.Chain): Response {
        val incoming = chain.request()
        if (incoming.method != "GET" || !ArchiveMediaOrigin.allows(incoming.url)) throw Mp3Fault(PlaybackIssue.BLOCKED)
        val declared = incoming.header("Range")
        val range = ArchiveByteRange.parse(declared ?: "bytes=0-") ?: throw Mp3Fault(PlaybackIssue.BLOCKED)
        val initial = seekIdentity.get()
        if (range.first != 0L && (!requestRanges || initial == null)) throw Mp3Fault(PlaybackIssue.NO_SEEK)
        var request = incoming.newBuilder()
            .apply {
                if (requestRanges) header("Range", declared ?: "bytes=0-") else removeHeader("Range")
                removeHeader("If-Range")
                if (range.first != 0L) initial?.strongTag?.let { header("If-Range", it) }
            }
            .header("Accept-Encoding", "identity")
            .header("Accept", "audio/mpeg, application/octet-stream")
            .removeHeader("Authorization").removeHeader("Cookie").removeHeader("Referer")
            .build()
        repeat(MAX_REDIRECTS + 1) { hop ->
            val response = try {
                chain.proceed(request)
            } catch (_: SocketTimeoutException) {
                throw Mp3Fault(PlaybackIssue.TIMEOUT)
            } catch (_: IOException) {
                throw Mp3Fault(PlaybackIssue.CONNECTION)
            }
            if (response.code in redirectCodes) {
                val location = response.headers.values("Location").singleOrNull()
                val target = location?.takeIf { it.length <= 512 && '@' !in it }?.let(request.url::resolve)
                if (hop == MAX_REDIRECTS || target == null || !ArchiveMediaOrigin.allows(target) ||
                    !response.hasProvenEmptyBody()
                ) {
                    reject(chain, response, PlaybackIssue.BLOCKED)
                }
                response.close()
                request = request.newBuilder().url(target).build()
            } else {
                val length = if (response.code == 206) range.totalIfValid(response.headers) else null
                val variant = length?.let { ArchiveRepresentation(request.url, it, response.headers.strongEtag()) }
                val type = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
                val encoding = response.header("Content-Encoding")
                val fault = when {
                    response.code == 404 || response.code == 410 -> PlaybackIssue.UNAVAILABLE
                    response.code in setOf(401, 403) -> PlaybackIssue.BLOCKED
                    response.code == 416 -> PlaybackIssue.NO_SEEK
                    response.code !in setOf(200, 206) -> PlaybackIssue.CONNECTION
                    response.code == 206 && variant == null -> PlaybackIssue.NO_SEEK
                    range.first > 0 && response.code != 206 -> PlaybackIssue.NO_SEEK
                    type != null && type !in mp3Types -> PlaybackIssue.UNSUPPORTED
                    encoding != null && !encoding.equals("identity", ignoreCase = true) -> PlaybackIssue.UNSUPPORTED
                    else -> null
                }
                if (fault != null) reject(chain, response, fault)
                // Keep all byte loads tied to the first known representation.
                // A later zero-offset reload must not overwrite that baseline.
                if (!acceptRepresentation(range.first, variant)) reject(chain, response, PlaybackIssue.NO_SEEK)
                rangeObserved(response.code == 206)
                return response
            }
        }
        throw Mp3Fault(PlaybackIssue.BLOCKED)
    }

    private fun acceptRepresentation(offset: Long, variant: ArchiveRepresentation?): Boolean {
        while (true) {
            val previous = seekIdentity.get()
            if (previous == null) {
                if (offset != 0L) return false
                if (variant == null || seekIdentity.compareAndSet(null, variant)) return true
            } else {
                if (variant == null || !previous.matches(variant)) return false
                if (previous.strongTag != null || variant.strongTag == null) return true
                // The first later usable validator strengthens this same URL/size.
                if (seekIdentity.compareAndSet(previous, variant)) return true
            }
        }
    }

    // A normal close of an unread HTTP/1.1 body can consume bytes to reuse the socket.
    // Only a conclusively empty redirect is safe to close and follow on this Call.
    private fun Response.hasProvenEmptyBody(): Boolean =
        headers.values("Transfer-Encoding").isEmpty() &&
            headers.values("Content-Length").singleOrNull() == "0" &&
            body?.contentLength() == 0L

    private fun reject(chain: Interceptor.Chain, response: Response, issue: PlaybackIssue): Nothing {
        // Closing an unread HTTP/1 response can make OkHttp drain its prefix for
        // reuse. Abort the exchange before close; a rejected seek is never a download.
        chain.call().cancel()
        try {
            response.close()
        } catch (_: IOException) {
            // The rejected exchange is already cancelled; keep the typed reason.
        }
        val declared = response.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        val bucket = when (declared) {
            null -> "missing"
            in mp3Types -> declared
            "text/html", "application/json" -> declared
            else -> "other"
        }
        throw Mp3Fault(issue, response.code, bucket)
    }

    private companion object {
        const val MAX_REDIRECTS = 2
        val redirectCodes = setOf(301, 302, 303, 307, 308)
        val mp3Types = setOf("audio/mpeg", "audio/mp3", "audio/x-mp3", "application/octet-stream")
    }
}

private data class ArchiveRepresentation(val url: HttpUrl, val length: Long, val strongTag: String?) {
    fun matches(other: ArchiveRepresentation?): Boolean =
        other != null && url == other.url && length == other.length &&
            (strongTag == null || strongTag == other.strongTag)
}

// Forward only strong tags that pinned OkHttp can safely put in If-Range.
// RFC obs-text is valid on receipt, but not in Request.Builder.header().
private fun Headers.strongEtag(): String? = values("ETag").singleOrNull()?.takeIf { tag ->
    tag.length >= 2 && tag.first() == '"' && tag.last() == '"' &&
        (1 until tag.lastIndex).all { i ->
            val ch = tag[i].code
            ch == 0x21 || ch in 0x23..0x7e
        }
}

/** The progressive reader needs the exact bounded representation, not a best-effort prefix. */
internal data class ArchiveByteRange(val first: Long, private val last: Long?) {
    fun matches(headers: Headers): Boolean = totalIfValid(headers) != null

    fun totalIfValid(headers: Headers): Long? {
        val value = headers.values("Content-Range").singleOrNull() ?: return null
        val range = responseSyntax.matchEntire(value) ?: return null
        val from = range.groupValues[1].toLongOrNull() ?: return null
        val to = range.groupValues[2].toLongOrNull() ?: return null
        val total = range.groupValues[3].toLongOrNull() ?: return null
        if (from != first || to < from || to >= total || to != minOf(last ?: Long.MAX_VALUE, total - 1)) {
            return null
        }
        // A declared range needs an unambiguous known body span. If an origin
        // can't supply this evidence, the user can retry with a sequential GET.
        if (headers.values("Transfer-Encoding").isNotEmpty()) return null
        val size = headers.values("Content-Length").singleOrNull()
            ?.takeIf { decimal.matches(it) }?.toLongOrNull()
        return total.takeIf { size == to - from + 1 }
    }

    companion object {
        private val requestSyntax = Regex("bytes=([0-9]{1,19})-([0-9]{0,19})")
        private val responseSyntax = Regex("bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19})")
        private val decimal = Regex("[0-9]{1,19}")

        fun parse(header: String): ArchiveByteRange? {
            val range = requestSyntax.matchEntire(header) ?: return null
            val first = range.groupValues[1].toLongOrNull() ?: return null
            val end = range.groupValues[2]
            val last = if (end.isEmpty()) null else end.toLongOrNull()?.takeIf { it >= first } ?: return null
            return ArchiveByteRange(first, last)
        }
    }
}
