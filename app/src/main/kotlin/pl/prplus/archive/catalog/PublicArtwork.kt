package pl.prplus.archive.catalog

import java.net.URI
import java.net.URLDecoder

/**
 * One opaque artwork reference per stable programme. Only ordinary image
 * declarations on the publisher's known static origin are eligible. Never
 * execute arbitrary URLs, Next image-proxy parameters or unrelated metadata.
 */
internal object PublicArtwork {
    private val pathPattern = Regex("""/(?:images/)?$UUID_PATTERN\.(?:jpg|jpeg|png|webp|file)""")
    private val formatPattern = Regex("""format=([1-9][0-9]{0,3})""")
    private val tokenPattern = Regex("""pr-art:((?:/images)?/$UUID_PATTERN\.(?:jpg|jpeg|png|webp|file))(?::([1-9][0-9]{0,3}))?""")
    private val imageTag = Regex("""<img\b[^<>]{1,8192}>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""\b([a-zA-Z][a-zA-Z0-9_-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")

    fun reference(declaration: String?): String? {
        val raw = declaration?.takeIf { it.length in 1..2048 && it.none(Char::isISOControl) } ?: return null
        val decoded = raw.unescape()
        val absolute = when {
            decoded.startsWith("//") -> "https:$decoded"
            decoded.startsWith("/_next/image?") -> "https://www.polskieradio.pl$decoded"
            else -> decoded
        }
        val uri = runCatching { URI(absolute) }.getOrNull() ?: return null
        if (uri.host == "www.polskieradio.pl" && uri.scheme == "https" &&
            uri.rawPath == "/_next/image" && uri.port == -1 && uri.rawUserInfo == null && uri.rawFragment == null
        ) {
            val parameters = uri.rawQuery?.split('&') ?: return null
            if (parameters.any { it.substringBefore('=') !in setOf("url", "w", "q") }) return null
            val target = parameters.filter { it.startsWith("url=") }.singleOrNull() ?: return null
            val url = runCatching { URLDecoder.decode(target.substringAfter('='), "UTF-8") }.getOrNull() ?: return null
            // No recursive proxy resolution. Only the exact validated static origin below.
            return directReference(url)
        }
        return directReference(absolute)
    }

    private fun directReference(value: String): String? {
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme != "https" && uri.scheme != "http") return null
        if (uri.host != "static.prsa.pl" || uri.port != -1 || uri.rawUserInfo != null ||
            uri.rawFragment != null || !pathPattern.matches(uri.rawPath.orEmpty())) return null
        val format = uri.rawQuery?.let {
            formatPattern.matchEntire(it)?.groupValues?.get(1) ?: return null
        }
        // Persist only the admitted path and numeric image variant, never a request URL.
        return "pr-art:" + uri.rawPath + (format?.let { ":$it" } ?: "")
    }

    fun url(reference: String?): String? {
        val token = tokenPattern.matchEntire(reference ?: return null) ?: return null
        val format = token.groupValues[2]
        return "https://static.prsa.pl" + token.groupValues[1] +
            if (format.isEmpty()) "" else "?format=$format"
    }

    /** Canonical path identity across publisher-declared format numbers. */
    fun identity(reference: String?): String? =
        tokenPattern.matchEntire(reference.orEmpty())?.groupValues?.get(1)?.let { "pr-art:$it" }

    // Different sizes of the same publisher asset are not competing artwork.
    fun unique(references: Iterable<String?>): String? {
        val valid = references.filterNotNull().filter { url(it) != null }.distinct()
        val assets = valid.groupBy { tokenPattern.matchEntire(it)?.groupValues?.get(1) }
        return assets.values.singleOrNull()?.firstOrNull()
    }

    /** Exact programme title in alt text, not the first image/logo on a page. */
    fun images(html: String): Map<String, List<String>> {
        return imageTag.findAll(html).mapNotNull { match ->
            val attrs = attribute.findAll(match.value).associate { m ->
                m.groupValues[1].lowercase() to m.groupValues[2].ifEmpty { m.groupValues[3] }
            }
            val title = attrs["alt"]?.unescape()?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val ref = reference(attrs["src"]) ?: reference(attrs["data-src"]) ?:
                unique(attrs["srcset"].orEmpty().split(',').map { reference(it.trim().substringBefore(' ')) })
                ?: return@mapNotNull null
            title to ref
        }.groupBy({ it.first }, { it.second })
    }

    private fun String.unescape(): String = replace("&quot;", "\"").replace("&apos;", "'")
        .replace("&#39;", "'").replace("&#x27;", "'").replace("&amp;", "&")
}
