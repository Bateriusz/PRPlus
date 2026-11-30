package pl.prplus.archive.catalog

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

internal sealed interface StationLogoSource {
    data class InlineSvg(val xml: String) : StationLogoSource
    data class ImageUrl(val url: String) : StationLogoSource
}
internal data class StationBranding(val logo: StationLogoSource, val backgroundArgb: Int)

/** Only the observed station headers, not the shared portal menu.
 * Bounded static HTML and scoped CSS; no scripts, browser, imports or arbitrary subresources. */
internal object PublicStationBranding {
    private data class Profile(val page: String, val logo: String, val plate: List<String>,
        val markers: List<String>, val primaryFallback: String? = null)
    private val profiles = mapOf(
        "jedynka" to Profile("https://jedynka.polskieradio.pl/",
            "header nav li.bg-orange > a[href=\"/\"]", listOf("li.bg-orange"), listOf("bg-orange")),
        "trojka" to Profile("https://trojka.polskieradio.pl/",
            "header nav li.bg-trojka > a[href=\"/\"]", listOf("li.bg-trojka"), listOf("bg-trojka")),
        "dwojka" to Profile("https://www.polskieradio.pl/8,Dwojka",
            "body.dwojka #onAirModern[data-antenna-id=\"2\"] .audition-program .logo",
            listOf(".logo-wrapper", ".audition-program", "#onAirModern"),
            listOf("audition-program", "#onAirModern", "antenna-id-2"),
            "https://static.prsa.pl/b1d62fd1-7370-4c78-8a71-2e2cd153e547.file"),
        "czworka" to Profile("https://www.polskieradio.pl/10,Czworka",
            "body.czworka .sticky-menu-wrapper a.sticky-menu-content__logo[title=\"Czwórka\"]",
            listOf(".sticky-menu-wrapper", ".czworka-v2-custom-menu"), listOf("sticky-menu", "czworka-v2-custom-menu"),
            "https://static.prsa.pl/App_Themes/_Czworka_v2/assets/images/logotyp_poziomy.eps.svg"),
    )

    fun supports(key: String) = key in profiles

    // Observed publisher navigation colors, only when the header color is unknown.
    fun defaultBackground(key: String): Int? = when (key) {
        "jedynka" -> 0xfff68e1e.toInt()
        "dwojka" -> 0xff009e61.toInt()
        "trojka" -> 0xffd80372.toInt()
        "czworka" -> 0xfffff402.toInt()
        else -> null
    }

    private data class Rule(val selector: String, val values: Map<String, String>, val base: String)
    private data class Declaration(val value: String, val base: String)
    private val simpleSelector = Regex("""[a-zA-Z0-9_.#>\s-]{1,200}""")
    private val cssComment = Regex("""/\*[\s\S]*?\*/""")
    private val version = Regex("""v=[0-9.]{1,40}""")
    private val nextCss = Regex("""/_next/static/css/[a-zA-Z0-9_-]{1,128}\.css""")
    private val nextImage = Regex("""/_next/static/media/[a-zA-Z0-9._-]{1,160}\.(?:svg|png|jpe?g|webp)""")
    private val themeImage = Regex("""/App_Themes/(?:_Czworka_v2|_Dwojka)/assets/images/[a-zA-Z0-9._-]{1,160}\.(?:svg|png|jpe?g|webp)""")
    private val urlValue = Regex("""url\(\s*(?:"([^"]+)"|'([^']+)'|([^)\s]+))\s*\)""", RegexOption.IGNORE_CASE)
    private val variable = Regex("""var\(\s*(--[a-zA-Z0-9_-]+)\s*\)""")

    /** One admitted homepage, up to three admitted CSS files. The caller also bounds total time/bytes. */
    suspend fun resolve(key: String, read: suspend (url: String, css: Boolean) -> String?): StationBranding? {
        val p = profiles[key] ?: return null
        fun observedPrimary(): StationBranding? = p.primaryFallback?.let {
            StationBranding(StationLogoSource.ImageUrl(it), defaultBackground(key)!!)
        }
        val html = read(p.page, false) ?: return observedPrimary()
        if (html.length > 4 * 1024 * 1024) return observedPrimary()
        val document = Jsoup.parse(html, p.page)
        document.outputSettings().prettyPrint(false)
        val target = document.select(p.logo).singleOrNull() ?: return observedPrimary()
        val svg = target.select("svg[aria-label=logo]").singleOrNull()?.outerHtml()
            ?.takeIf { it.length in 1..256 * 1024 }
        val img = target.select("img[src]").singleOrNull()?.attr("src")?.let { imageUrl(it, p.page, p) }
        val plate = p.plate.mapNotNull { selector ->
            generateSequence(target) { it.parent() }.firstOrNull { it.`is`(selector) }
        }
        val rules = mutableListOf<Rule>()
        document.select("style").forEach { rules.addAll(cssRules(it.data(), p.page)) }
        val links = document.select("link[rel=stylesheet][href]")
            .mapNotNull { cssUrl(it.attr("href"), p) }.distinct()
            .sortedByDescending { "/App_Themes/" in it }.take(3)
        fun source(): StationLogoSource? {
            if (svg != null) return StationLogoSource.InlineSvg(svg)
            if (img != null) return StationLogoSource.ImageUrl(img)
            val declaration = property(target, rules, listOf("background-image", "background"), p.markers)
                ?: return null
            val match = urlValue.findAll(declaration.value).take(2).singleOrNull() ?: return null
            val raw = match.groupValues.drop(1).firstOrNull(String::isNotEmpty) ?: return null
            return imageUrl(raw, declaration.base.ifEmpty { p.page }, p)?.let { StationLogoSource.ImageUrl(it) }
        }
        fun color(): Int? = plate.firstNotNullOfOrNull { element ->
            property(element, rules, listOf("background-color", "background"), p.markers)
                ?.let { parseColor(it.value, rules) }
        }
        var logo = source()
        var background = color()
        for (link in links) {
            if (logo != null && background != null) break
            val css = read(link, true) ?: continue
            rules.addAll(cssRules(css, link))
            logo = source()
            background = color()
        }
        // Exact primary legacy assets were independently observed in the supplied
        // HTML/DevTools. Keep them if the linked CSS is temporarily unavailable.
        val selected = logo ?: p.primaryFallback?.let { StationLogoSource.ImageUrl(it) } ?: return null
        return StationBranding(selected, background ?: defaultBackground(key)!!)
    }

    private fun absolute(raw: String, base: String): URI? {
        if (raw.length !in 1..1024 || raw.any(Char::isISOControl) || '\\' in raw) return null
        val uri = runCatching { URI(base).resolve(raw) }.getOrNull() ?: return null
        val path = uri.rawPath ?: return null
        if (uri.scheme != "https" || uri.host == null || uri.port != -1 ||
            uri.rawUserInfo != null || uri.rawFragment != null || '%' in path ||
            path.split('/').any { it == "." || it == ".." }) return null
        return uri
    }

    private fun cssUrl(raw: String, p: Profile): String? {
        val uri = absolute(raw, p.page) ?: return null
        val host = URI(p.page).host
        val path = uri.rawPath
        val allowed = when {
            host != "www.polskieradio.pl" && uri.host == host ->
                nextCss.matches(path) && uri.rawQuery == null
            host == "www.polskieradio.pl" && uri.host == "static.prsa.pl" ->
                path == if ("sticky-menu" in p.markers) "/App_Themes/_Czworka_v2/dist/Main.css"
                    else "/App_Themes/_Dwojka/_style/Main.css"
            host == "www.polskieradio.pl" && uri.host == host ->
                path == "/style/responsive2/responsive.reload.min.css"
            else -> false
        }
        return uri.toString().takeIf { allowed && (uri.rawQuery == null || version.matches(uri.rawQuery)) }
    }

    private fun imageUrl(raw: String, base: String, p: Profile): String? {
        val uri = absolute(raw, base) ?: return null
        PublicArtwork.url(PublicArtwork.reference(uri.toString()))?.let { return it }
        val host = URI(p.page).host
        if (uri.rawQuery != null) return null
        if (uri.host == host && host != "www.polskieradio.pl" && nextImage.matches(uri.rawPath)) return uri.toString()
        if (uri.host == "static.prsa.pl" && themeImage.matches(uri.rawPath)) {
            val prefix = if ("sticky-menu" in p.markers) "/App_Themes/_Czworka_v2/" else "/App_Themes/_Dwojka/"
            if (p.primaryFallback != null && uri.rawPath.startsWith(prefix)) return uri.toString()
        }
        return null
    }

    /** Leaf CSS declarations (also inside Tailwind @layer). No imports or general cascade. */
    private fun cssRules(css: String, base: String): List<Rule> {
        if (css.length > 2 * 1024 * 1024) return emptyList()
        val clean = css.replace(cssComment, "")
        val result = mutableListOf<Rule>()
        var boundary = 0
        var nextOpen = clean.indexOf('{')
        var nextClose = clean.indexOf('}')
        for (i in clean.indices) {
            if (i == nextOpen) {
                nextOpen = clean.indexOf('{', i + 1)
                if (nextClose > i && (nextOpen < 0 || nextOpen > nextClose) &&
                    i - boundary <= 2048 && nextClose - i <= 16384) {
                    val values = declarations(clean.substring(i + 1, nextClose))
                    if (values.keys.any { it.startsWith("--color-") || it.startsWith("background") }) {
                        clean.substring(boundary, i).split(',').map(String::trim).forEach {
                            if (it.length in 1..200 && result.size < 12_000) result += Rule(it, values, base)
                        }
                    }
                }
                boundary = i + 1
            } else if (i == nextClose) {
                nextClose = clean.indexOf('}', i + 1)
                boundary = i + 1
            }
        }
        return result
    }

    private fun declarations(css: String): Map<String, String> = css.split(';').mapNotNull {
        val colon = it.indexOf(':')
        if (colon <= 0) null else it.substring(0, colon).trim().lowercase() to it.substring(colon + 1).trim()
    }.toMap()

    private fun property(element: Element, rules: List<Rule>, names: List<String>, markers: List<String>): Declaration? {
        val inline = declarations(element.attr("style"))
        val direct = names.firstNotNullOfOrNull { inline[it] }
        if (direct != null) return Declaration(direct, "")
        return rules.asSequence().filter { rule ->
            markers.any { it in rule.selector } && simpleSelector.matches(rule.selector) &&
                names.any(rule.values::containsKey) && runCatching { element.`is`(rule.selector) }.getOrDefault(false)
        }.mapIndexedNotNull { index, rule ->
            val value = names.firstNotNullOfOrNull { rule.values[it] } ?: return@mapIndexedNotNull null
            val score = (if ("!important" in value) 1_000_000 else 0) +
                rule.selector.count { it == '#' } * 1000 + rule.selector.count { it == '.' } * 10
            Triple(score, index, Declaration(value, rule.base))
        }.maxWithOrNull(compareBy<Triple<Int, Int, Declaration>> { it.first }.thenBy { it.second })?.third
    }

    private fun parseColor(value: String, rules: List<Rule>): Int? {
        val text = value.substringBefore("!important").trim()
        val resolved = variable.matchEntire(text)?.let { match ->
            val name = match.groupValues[1]
            rules.filter { it.selector in setOf(":root", ":host") }.mapNotNull { it.values[name] }
                .distinct().singleOrNull()
        } ?: text
        // Only solid opaque colors, never a gradient or URL-bearing value.
        val hex = Regex("""#([0-9a-fA-F]{6}|[0-9a-fA-F]{3})""").matchEntire(resolved.trim())?.groupValues?.get(1)
        if (hex != null) {
            val full = if (hex.length == 3) hex.map { c -> "$c$c" }.joinToString("") else hex
            return (0xff000000L or full.toLong(16)).toInt()
        }
        val rgb = Regex("""rgb\(\s*(\d{1,3})[,\s]+(\d{1,3})[,\s]+(\d{1,3})\s*\)""")
            .matchEntire(resolved.trim()) ?: return null
        val values = rgb.groupValues.drop(1).map(String::toInt)
        if (values.any { it !in 0..255 }) return null
        return (0xff000000L or (values[0].toLong() shl 16) or (values[1].toLong() shl 8) or values[2].toLong()).toInt()
    }
}
