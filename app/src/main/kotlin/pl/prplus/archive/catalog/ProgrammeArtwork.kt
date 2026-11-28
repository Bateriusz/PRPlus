package pl.prplus.archive.catalog

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.net.URI
import java.util.Locale

enum class ArtworkFinding { MISSING, REJECTED, LOCATED }

/** A technical publisher locator, not authorization to contact or display it. */
@ConsistentCopyVisibility
data class ProgrammeArtwork internal constructor(
    val programme: ArchiveId,
    val programmePath: String,
    val finding: ArtworkFinding,
    val publisherImageId: String? = null,
    val credit: String? = null,
) {
    init {
        require(programme.namespace == PublicRadioArchive.NAMESPACE)
        require(programmeArtworkPath(programme, programmePath))
        require((finding == ArtworkFinding.LOCATED) == (publisherImageId != null))
        require(publisherImageId == null || ART_UUID.matches(publisherImageId))
        require(credit == null || credit.length in 1..256 && credit.none(Char::isISOControl))
    }

    internal val publisherUri: URI?
        get() = publisherImageId?.let { URI.create("https://static.prsa.pl/images/$it.file?format=700") }
}

internal fun programmeArtworkPath(programme: ArchiveId, path: String): Boolean {
    val match = PROGRAMME_LINK.matchEntire(path) ?: return false
    return programme.namespace == PublicRadioArchive.NAMESPACE &&
        programme.sourceKey == "${match.groupValues[1]}:${match.groupValues[3]}"
}

private val ART_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private val IMAGE_URL = Regex("""https://static\.prsa\.pl/images/([0-9a-f-]{36})\.file\?format=700""")

/** Closed observed shape: arbitrary opaque archive refs and arbitrary URL text never execute. */
internal fun publisherImageId(raw: String, page: URI): String? {
    if (raw.length !in 1..200 || raw.any { it <= ' ' || it >= '\u007f' } ||
        raw.any { it in "%\\#@" } || raw.startsWith("//") || ".." in raw) return null
    val url = runCatching { page.resolve(URI.create(raw)).toString() }.getOrNull() ?: return null
    return IMAGE_URL.matchEntire(url)?.groupValues?.get(1)?.takeIf(ART_UUID::matches)
}

/**
 * Optional extraction of the already fetched modern programme page. A tiny
 * inert lexer examines only head markers and the observed programme header,
 * never scripts, inline placeholder styles, navigation or episode images.
 */
internal object ProgrammeArtworkHtml {
    private val name = Regex("""^</?([a-z][a-z0-9:-]*)""", RegexOption.IGNORE_CASE)
    private val attributes = Regex("""\s++([a-z][a-z0-9:_-]*)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s<>"']+)))?""", RegexOption.IGNORE_CASE)
    private val void = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
    private val hiddenStyle = Regex("""(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse))\s*(?:!important\s*)?(?:;|$)""", RegexOption.IGNORE_CASE)
    private val htmlSpaces = charArrayOf(' ', '\t', '\n', '\r', '\u000c')
    private val widthDescriptor = Regex("""[0-9]{1,9}w""")
    private val densityDescriptor = Regex("""(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?x""")
    private val inactiveElements = setOf("noscript", "template", "nav", "footer", "aside")
    private val entity = Regex("""&(?:#([0-9]{1,7})|#x([0-9A-Fa-f]{1,6})|(amp|quot|apos|lt|gt|nbsp));""")

    fun inspect(html: String, id: ArchiveId, path: String, title: String): ProgrammeArtwork? {
        if (!programmeArtworkPath(id, path)) return null
        val page = URI.create("https://www.polskieradio.pl$path")
        val canonical = mutableSetOf<String>()
        val social = mutableSetOf<String>()
        val heroes = mutableSetOf<String>()
        val ancestors = mutableListOf<Frame>()
        val titleKey = label(title)
        var openedHeroes = 0
        var closedHeroes = 0
        var invalidHero = false
        var uncertainImage = false
        var credit: String? = null
        for (token in tags(html)) {
            if (ancestors.size > 256) return ProgrammeArtwork(id, path, ArtworkFinding.REJECTED)
            val match = name.find(token) ?: continue
            val tag = match.groupValues[1].lowercase(Locale.ROOT)
            if (tag in setOf("script", "style")) continue
            if (token.startsWith("</")) {
                val index = ancestors.indexOfLast { it.tag == tag }
                if (index >= 0) {
                    if (ancestors[index].hero) closedHeroes++
                    ancestors.subList(index, ancestors.size).clear()
                }
                continue
            }
            val inHead = ancestors.any { it.tag == "head" }
            val inMain = ancestors.any { it.tag == "main" }
            val inHeader = ancestors.any { it.hero }
            // Parse only inert markup attributes; shadowed/inactive ancestors
            // cannot promote an image to a visible authentic hero.
            val fields = setOf("class", "rel", "href", "property", "content", "alt", "src", "srcset", "data-src", "data-srcset",
                "data-credit", "data-programme-hero", "hidden", "aria-hidden", "style")
            val attrs = buildMap {
                for (attr in attributes.findAll(token.drop(match.value.length))) {
                    val key = attr.groupValues[1].lowercase(Locale.ROOT)
                    if (key in fields && key !in this) put(key, unescape(
                        attr.groups[2]?.value ?: attr.groups[3]?.value ?: attr.groupValues[4],
                    ))
                }
            }
            val classes = attrs["class"].orEmpty().split(*htmlSpaces).toSet()
            val inactive = tag in inactiveElements || ancestors.lastOrNull()?.inactive == true ||
                "hidden" in attrs || attrs["aria-hidden"]?.equals("true", ignoreCase = true) == true ||
                classes.any { it in setOf("hidden", "invisible", "opacity-0") } ||
                attrs["style"]?.let(hiddenStyle::containsMatchIn) == true
            val markedHero = inMain && (tag == "div" && classes.containsAll(setOf("relative", "bg-cover", "pb-10", "pt-7")) ||
                tag == "header" && attrs["data-programme-hero"] == "true")
            val hero = markedHero && !inactive
            if (markedHero && inactive) uncertainImage = true
            if (hero) openedHeroes++
            if (inHead && !inactive && tag == "link" && attrs["rel"] == "canonical") canonical += attrs["href"].orEmpty()
            if (inHead && !inactive && tag == "meta" && attrs["property"] == "og:image") {
                attrs["content"]?.let { publisherImageId(it, page) }?.let(social::add)
            }
            if (inHeader && tag == "picture") uncertainImage = true
            if (inHeader && tag == "source") {
                val declared = listOfNotNull(attrs["srcset"], attrs["data-srcset"]).filter(String::isNotBlank)
                if (declared.isNotEmpty()) uncertainImage = true
                if (!inactive && ancestors.lastOrNull()?.tag == "picture") ancestors.last().imageSources += declared
            }
            val visuallyEligible = !inactive && "blur-sm" !in classes && label(attrs["alt"].orEmpty()) == titleKey
            if (inHeader && tag == "img" && !visuallyEligible) {
                uncertainImage = true
            }
            if (inHeader && tag == "img" && visuallyEligible) {
                val ownVariantSets = listOfNotNull(attrs["srcset"], attrs["data-srcset"]).map(::variantUrls)
                val pictureSets = ancestors.lastOrNull()?.imageSources.orEmpty().map(::variantUrls)
                val own = (listOfNotNull(attrs["src"], attrs["data-src"]) +
                    ownVariantSets.filterNotNull().flatten()).filter(String::isNotBlank)
                val parsed = (own + pictureSets.filterNotNull().flatten()).map { publisherImageId(it, page) }
                val found = parsed.filterNotNull().toSet()
                // An actual foreign src or variant is evidence about what the
                // browser may render. Lazy metadata cannot override it. The
                // observed inline blur lives only in style, never a src.
                // Only the img's own supported source may establish a candidate:
                // a conditional picture source alone may never be selected.
                if (own.isEmpty() || (ownVariantSets + pictureSets).any { it == null } ||
                    parsed.any { it == null } || found.size != 1) invalidHero = true
                heroes += found
                attrs["data-credit"]?.trim()?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) }?.let { credit = it }
            }
            if (tag !in void) ancestors += Frame(tag, hero, inactive)
        }
        if (canonical != setOf(page.toString()) || openedHeroes == 0 || closedHeroes != openedHeroes) {
            return ProgrammeArtwork(id, path, ArtworkFinding.REJECTED)
        }
        return when {
            invalidHero || heroes.size > 1 || heroes.isNotEmpty() && social.isNotEmpty() && heroes != social ->
                ProgrammeArtwork(id, path, ArtworkFinding.REJECTED)
            heroes.isNotEmpty() -> ProgrammeArtwork(id, path, ArtworkFinding.LOCATED, heroes.single(), credit)
            // A social image alone could be generic, an episode or a stale card.
            social.isNotEmpty() || uncertainImage -> ProgrammeArtwork(id, path, ArtworkFinding.REJECTED)
            else -> ProgrammeArtwork(id, path, ArtworkFinding.MISSING)
        }
    }

    // Only the closed URL shape (which has no commas) is supported. Accept
    // valid positive, nonconflicting width or density lists, not arbitrary
    // candidate descriptors that the browser may discard.
    private fun variantUrls(srcset: String): List<String>? {
        var offset = 0
        fun skipSpace() {
            while (offset < srcset.length && srcset[offset] in htmlSpaces) offset++
        }
        val widths = mutableSetOf<Int>()
        val densities = mutableSetOf<Double>()
        val urls = mutableListOf<String>()
        skipSpace()
        while (offset < srcset.length) {
            if (urls.size == 32) return null
            val start = offset
            // An HTML URL token runs until ASCII whitespace. A comma within
            // that token is not a candidate separator and cannot become two
            // apparently valid publisher URLs.
            while (offset < srcset.length && srcset[offset] !in htmlSpaces) offset++
            var url = srcset.substring(start, offset)
            var descriptor: String? = null
            val separated: Boolean
            if (url.endsWith(',')) {
                url = url.dropLast(1)
                separated = true // a bare candidate comma at the end of the URL token
            } else {
                skipSpace()
                if (offset < srcset.length && srcset[offset] != ',') {
                    val descriptorStart = offset
                    while (offset < srcset.length && srcset[offset] !in htmlSpaces && srcset[offset] != ',') offset++
                    descriptor = srcset.substring(descriptorStart, offset)
                    skipSpace()
                }
                separated = offset < srcset.length
                if (separated && srcset[offset++] != ',') return null
            }
            if (url.isEmpty() || ',' in url) return null
            when {
                descriptor == null -> if (widths.isNotEmpty() || !densities.add(1.0)) return null
                widthDescriptor.matches(descriptor) -> {
                    val value = descriptor.dropLast(1).toInt()
                    if (value <= 0 || densities.isNotEmpty() || !widths.add(value)) return null
                }
                descriptor.length <= 64 && densityDescriptor.matches(descriptor) -> {
                    val value = descriptor.dropLast(1).toDoubleOrNull() ?: return null
                    if (!value.isFinite() || value <= 0 || widths.isNotEmpty() || !densities.add(value)) return null
                }
                else -> return null
            }
            urls += url
            skipSpace()
            if (separated && offset == srcset.length) return null
        }
        return urls
    }

    private val rawText = Regex("""^<(script|style)(?=[ \s/>])""", RegexOption.IGNORE_CASE)

    // Linear quote-aware scanning: large inline placeholder attributes or a
    // malformed bounded response must not cause regex recursion/backtracking.
    private fun tags(html: String): Sequence<String> = sequence {
        var offset = 0
        while (offset < html.length) {
            val start = html.indexOf('<', offset)
            if (start < 0) break
            if (html.startsWith("<!--", start)) {
                val after = html.indexOf("-->", start + 4)
                if (after < 0) break
                offset = after + 3
                continue
            }
            var end = start + 1
            var quote: Char? = null
            while (end < html.length) {
                val c = html[end]
                if (quote != null) {
                    if (c == quote) quote = null
                } else if (c == '"' || c == '\'') {
                    quote = c
                } else if (c == '<' || c == '>') break
                end++
            }
            if (end == html.length) break
            if (html[end] != '>') { offset = end; continue }
            val token = html.substring(start, end + 1)
            val raw = rawText.find(token)?.groupValues?.get(1)
            if (raw != null) {
                val after = html.indexOf("</$raw>", end + 1, ignoreCase = true)
                if (after < 0) break
                offset = after + raw.length + 3
            } else {
                if (token.length <= 24_576) yield(token)
                offset = end + 1
            }
        }
    }

    private data class Frame(
        val tag: String,
        val hero: Boolean,
        val inactive: Boolean,
        val imageSources: MutableList<String> = mutableListOf(),
    )
    private fun label(value: String) = value.replace('\u00a0', ' ').trim().replace(Regex("\\s+"), " ")
    private fun unescape(value: String) = entity.replace(value) { match ->
        val number = match.groups[1]?.value?.toIntOrNull() ?: match.groups[2]?.value?.toIntOrNull(16)
        if (number != null) {
            if (Character.isValidCodePoint(number) && number !in 0xd800..0xdfff) String(Character.toChars(number)) else ""
        } else when (match.groupValues[3]) {
            "amp" -> "&"
            "quot" -> "\""
            "apos" -> "'"
            "lt" -> "<"
            "gt" -> ">"
            "nbsp" -> " "
            else -> ""
        }
    }
}

internal data class ArtworkBackfill(
    val source: ArchiveNamespace,
    val after: String? = null,
    val upper: String? = null,
    val checked: Int = 0,
    val located: Int = 0,
    val missing: Int = 0,
    val rejected: Int = 0,
    val complete: Boolean = false,
    val failure: SourceFailure? = null,
    val retryNotBefore: java.time.Instant? = null,
)

internal data class ArtworkTarget(val programme: ArchiveId, val path: String?)


internal object ArtworkCatalogueChanges {
    private val counter = MutableStateFlow(0L)
    val revision = counter.asStateFlow()
    fun committed() { counter.update { it + 1 } }
}
