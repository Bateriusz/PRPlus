package pl.prplus.archive.catalog

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

/**
 * Reads the data already sent as part of normal public station/programme HTML. This
 * transport shape is not an official API; if it changes, stop instead of guessing
 * new links, clearing data, or pretending an unrecognised page is empty.
 */
internal object PublicCatalogueHtml {
    // A publisher summary is plain display text, not HTML, a Flight object reference, a
    // navigation URL, or an instruction to fetch another document. Ignore unsupported values.
    private val inlineMarkup = Regex("""</?(?:b|i|em|strong)>""", RegexOption.IGNORE_CASE)
    private val paragraphMarkup = Regex("""</?p>|<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val spaces = Regex("""[\s\u00a0]+""")
    private val unsafeText = Regex("""(?:://|www\.|mailto:|javascript:|data:(?:image|text|application)/|[<>])""", RegexOption.IGNORE_CASE)
    private fun JsonObject.summary(vararg names: String): String? = names.firstNotNullOfOrNull { name ->
        val value = text(name)?.takeIf { it.length <= MAX_DESCRIPTION_LENGTH * 2 } ?: return@firstNotNullOfOrNull null
        val plain = paragraphMarkup.replace(inlineMarkup.replace(value, ""), " ").decodeCardText().replace("&nbsp;", " ")
            .replace(spaces, " ").trim()
        plain.takeIf { goodText(it, MAX_DESCRIPTION_LENGTH) && !it.startsWith('$') && !unsafeText.containsMatchIn(it) }
    }

    private val push = Regex("""<script(?:\s[^>]*)?>\s*self\.__next_f\.push\(([\s\S]*?)\)\s*</script>""")
    private val recordId = Regex("[a-f0-9]{1,8}")
    private val anchor = Regex("""<a\b[^>]*?\bhref="([^"]+)"[^>]*>""")

    // Ordinary programme pages render an episode card as <a href=...><h4>title</h4></a>.
    // This narrow shape supplies only an optional metadata lookup, never a media declaration.
    private val detailCard = Regex(
        """<a\s+href="([^"<>]{1,512})"[^<>]*>\s*<h4(?:\s[^<>]*)?>([^<>]{1,2048})</h4>\s*</a>""",
    )

    fun directory(html: String, station: PublicStationDirectory): PublicDirectoryPage {
        val objects = extract(html, station.path, "categoryId")
        val data = objects.filter {
            it.text("station") == station.id && (it["data"] as? JsonArray)?.all { row ->
                row is JsonObject && row.containsKey("categoryId") && row.containsKey("name")
            } == true
        }.singleOrNull()?.get("data") as? JsonArray ?: malformedPublicCatalogue()
        if (data.size > 500) malformedPublicCatalogue()
        val links = anchor.findAll(html).map { it.groupValues[1] }.mapNotNull { href ->
            val match = PROGRAMME_LINK.matchEntire(href) ?: return@mapNotNull null
            if (match.groupValues[1] == station.id) match.groupValues[3].toInt() to href else null
        }.distinct().groupBy({ it.first }, { it.second })
        val images = PublicArtwork.images(html)
        val titles = data.mapNotNull { (it as? JsonObject)?.text("name") }.groupingBy { it }.eachCount()
        val programmes = data.map {
            val row = it as JsonObject
            val category = row.number("categoryId")?.takeIf { n -> n > 0 } ?: malformedPublicCatalogue()
            val path = links[category]?.firstOrNull() ?: malformedPublicCatalogue()
            val title = row.requiredText("name")
            val art = programmeArtwork(row) ?: PublicArtwork.unique(images[title].orEmpty().takeIf { titles[title] == 1 }.orEmpty())
            PublicProgrammeLink(category, path, title, presenters(row), artworkRef = art, description = row.summary("description"))
        }.associateUniquelyByCategory()
        if (links.keys != programmes.keys) malformedPublicCatalogue()
        val supplemental = station.historicalLinks.map { link ->
            val match = PROGRAMME_LINK.matchEntire(link) ?: malformedPublicCatalogue()
            if (match.groupValues[1] != station.id) malformedPublicCatalogue()
            val category = match.groupValues[3].toInt()
            PublicProgrammeLink(category, link, station.historicalTitles[category], supplemental = true)
        }.associateUniquelyByCategory()
        // Fetch documented historical imports first, then traverse all discovered
        // programmes. Wiernik is a source gap supplement, not a search allowlist.
        val combined = supplemental.map { (id, ref) -> programmes[id] ?: ref } +
            programmes.filterKeys { it !in supplemental }.values.sortedBy(PublicProgrammeLink::category)
        if (combined.size > 500) malformedPublicCatalogue()
        return PublicDirectoryPage(combined)
    }

    fun episodes(
        html: String,
        station: PublicStationDirectory,
        programme: PublicProgrammeLink,
        page: Int,
    ): PublicEpisodePage {
        val path = programme.path + if (page == 1) "" else "?page=$page"
        val listing = extract(html, path, "showEpisodes").singleOrNull {
            it.text("antenna") == station.id && it.number("categoryId") == programme.category &&
                it.containsKey("showEpisodes") && it.containsKey("total")
        } ?: malformedPublicCatalogue()
        val episodes = listing["showEpisodes"] as? JsonArray ?: malformedPublicCatalogue()
        val total = listing.number("total")?.takeIf { it in 0..MAX_REPORTED_EPISODES }
            ?: malformedPublicCatalogue()
        val remaining = total - (page - 1) * EPISODES_PER_PAGE
        if (episodes.size != remaining.coerceIn(0, EPISODES_PER_PAGE)) {
            throw PublicCatalogueRejection(SourceFailure.COVERAGE_MISMATCH)
        }
        val entries = episodes.map {
            val row = it as? JsonObject ?: malformedListingRow()
            episode(row, station, programme)
        }
        val unresolved = entries.filter { it.media !is ArchiveMedia.Reference }
        val decorated = if (unresolved.isEmpty()) entries else {
            // Repeated titles/links are not an identity. Offer no path if either side is
            // ambiguous; the fetched detail must independently match the stored article ID.
            val titles = entries.groupingBy(Episode::title).eachCount()
            val wanted = unresolved.mapTo(mutableSetOf(), Episode::title).filter { titles[it] == 1 }.toSet()
            val links = detailCard.findAll(html).mapNotNull { match ->
                val title = match.groupValues[2].decodeCardText()
                if (title !in wanted) return@mapNotNull null
                val path = match.groupValues[1]
                if (!path.startsWith(programme.path + "/odcinek/") || !EPISODE_LINK.matches(path)) return@mapNotNull null
                title to path
            }.distinct().toList()
            val pathTitles = links.groupBy({ it.second }, { it.first })
            val unique = links.groupBy({ it.first }, { it.second }).mapValues { it.value.singleOrNull() }
            entries.map { entry ->
                val detail = unique[entry.title]?.takeIf { pathTitles[it]?.size == 1 }
                if (detail == null || entry.media is ArchiveMedia.Reference) entry
                else entry.copy(provenance = entry.provenance?.copy(catalogueRef = detail))
            }
        }
        val title = listing.requiredText("showName", scoped = true)
        // The observed broadcaster listing supplies image alongside categoryId,
        // antenna, showName and total. Prefer the identity-bound record to HTML
        // images that happen to have matching alt text.
        val artwork = programmeArtwork(listing)
            ?: PublicArtwork.unique(PublicArtwork.images(html)[title].orEmpty())
        return PublicEpisodePage(title, total, decorated, artwork, listing.summary("showDescription", "description"))
    }

    fun episodeDetail(html: String, link: PublicCatalogueLink): PublicEpisodeDetail {
        val path = checkNotNull(link.episodePath)
        val records = extract(html, path, "articleId").filter {
            it.text("antenna") == link.station.id && it.number("categoryId") == link.programme.category &&
                it.containsKey("showTitle") && it.containsKey("articleId")
        }
        val requestedMediaId = path.substringAfterLast(',')
        val images = PublicArtwork.images(html)
        return records.map {
            val title = it.requiredText("showTitle", scoped = true)
            PublicEpisodeDetail(
                title,
                episode(it, link.station, link.programme, requestedMediaId),
                PublicArtwork.unique(images[title].orEmpty()),
            )
        }.distinct().singleOrNull() ?: malformedPublicCatalogue()
    }

    private fun episode(
        row: JsonObject,
        station: PublicStationDirectory,
        programme: PublicProgrammeLink,
        detailMediaId: String? = null,
    ): Episode {
        val parent = programme.programmeId(station)
        val articleId = row.number("articleId")?.takeIf { n -> n > 0 } ?: malformedListingRow()
        val declarations = row["sounds"]
        val sounds = declarations as? JsonArray
        val parsed = sounds?.map { sound ->
            val locator = (sound as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@map null
            // Only the detail's observed old scheme on this exact host/path is supported.
            // publicMp3Reference validates the entire resulting HTTPS URI; it performs no I/O.
            publicMp3Reference(
                if (detailMediaId != null && locator.startsWith("http://static.prsa.pl/")) {
                    "https://" + locator.removePrefix("http://")
                } else locator,
            )
        }.orEmpty()
        val candidates = parsed.filterNotNull().distinct()
        if (detailMediaId != null && candidates.isNotEmpty() &&
            candidates.none { it.locator == "mp3:$detailMediaId" }
        ) malformedPublicCatalogue()
        val media = when {
            candidates.size == 1 && null !in parsed -> candidates.single()
            declarations == null || declarations == JsonNull || sounds?.isEmpty() == true -> ArchiveMedia.Unknown
            // No proven standard for mapping several recordings to this article's single
            // history/resume key. Never silently choose the first or persist an unsafe URL.
            candidates.isNotEmpty() -> ArchiveMedia.Unavailable(Unavailability.AMBIGUOUS_RECORDINGS)
            else -> ArchiveMedia.Unavailable(Unavailability.UNSUPPORTED_LOCATOR)
        }
        return Episode(
            id = ArchiveId(PublicRadioArchive.NAMESPACE, "${parent.sourceKey}:$articleId"),
            programme = parent,
            title = row.requiredText("title", scoped = true),
            broadcastTime = row.text("date")?.let(::broadcastTime),
            durationSeconds = row.number("duration")?.takeIf { it >= 0 }?.toLong(),
            media = media,
            provenance = ArchiveProvenance("article:$articleId", scopedArtwork(row, episodeArtFields)),
            description = row.summary("description", "lead"),
        )
    }

    private fun String.decodeCardText() = replace("&quot;", "\"").replace("&#x27;", "'")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    private fun malformedListingRow(): Nothing = throw PublicCatalogueRejection(
        SourceFailure.INVALID_METADATA, localListingFailure = true,
    )

    private fun extract(html: String, path: String, marker: String): List<JsonObject> {
        val stream = buildString {
            push.findAll(html).forEach { m ->
                val packet = Json.parseToJsonElement(m.groupValues[1]) as? JsonArray
                    ?: malformedPublicCatalogue()
                val json = packet.getOrNull(1) as? JsonPrimitive
                if (json?.isString == true && (packet.firstOrNull() as? JsonPrimitive)?.intOrNull == 1) {
                    append(json.content)
                }
            }
        }
        val records = jsonRecords(stream).filter {
            "\"$marker\"" in it || "\"urlParts\"" in it
        }.flatMap { Json.parseToJsonElement(it).objects() }.toList()
        val pathParts = records.mapNotNull { it["urlParts"] as? JsonArray }.singleOrNull()
            ?: malformedPublicCatalogue()
        if (pathParts.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content } != path.split('/')) {
            malformedPublicCatalogue()
        }
        return records
    }

    private fun jsonRecords(stream: String): Sequence<String> = sequence {
        // The inline payload is a byte-framed Flight stream, not always JSON-lines:
        // a T<hex>, text frame may contain newlines and touch the next JSON record.
        // Its count is UTF-8 bytes, not Kotlin UTF-16 code units.
        val bytes = stream.toByteArray(Charsets.UTF_8)
        fun nextByte(from: Int, value: Char): Int {
            for (i in from until bytes.size) if (bytes[i] == value.code.toByte()) return i
            return -1
        }

        var index = 0
        while (index < bytes.size) {
            val colon = nextByte(index, ':')
            if (colon !in (index + 1)..(index + 8) || !recordId.matches(bytes.decodeToString(index, colon))) {
                malformedPublicCatalogue()
            }
            val start = colon + 1
            if (start >= bytes.size) malformedPublicCatalogue()
            if (bytes[start] == 'T'.code.toByte()) {
                val comma = nextByte(start + 1, ',')
                if (comma !in (start + 2)..(start + 9)) malformedPublicCatalogue()
                val length = bytes.decodeToString(start + 1, comma).toIntOrNull(16)
                    ?.takeIf { it in 0..(bytes.size - comma - 1) } ?: malformedPublicCatalogue()
                index = comma + 1 + length
                continue
            }
            val newline = nextByte(start, '\n')
            val end = if (newline == -1) bytes.size else newline
            if (bytes[start] == '['.code.toByte() || bytes[start] == '{'.code.toByte()) {
                yield(bytes.decodeToString(start, end))
            }
            index = end + 1
        }
    }

    private fun JsonElement.objects(depth: Int = 0): Sequence<JsonObject> = sequence {
        if (depth >= 64) return@sequence
        when (this@objects) {
            is JsonObject -> {
                yield(this@objects)
                values.forEach { yieldAll(it.objects(depth + 1)) }
            }
            is JsonArray -> forEach { yieldAll(it.objects(depth + 1)) }
            else -> Unit
        }
    }

    private fun List<PublicProgrammeLink>.associateUniquelyByCategory(): Map<Int, PublicProgrammeLink> =
        associateBy(PublicProgrammeLink::category).also { if (it.size != size) malformedPublicCatalogue() }

    // Only the already identity-bound programme record is inspected; never
    // borrow a random host portrait, episode image or site-wide logo.
    private fun programmeArtwork(row: JsonObject): String? {
        return scopedArtwork(row, programmeArtFields)
    }

    private val programmeArtFields = listOf("showImage", "showImageUrl", "image", "imageUrl", "cover", "coverUrl",
            "coverImage", "thumbnail", "photo", "picture", "mainImage", "mainImageUrl",
            "imageSrc", "photoUrl", "thumbnailUrl", "pictureUrl")
    private val episodeArtFields = listOf("episodeImage", "articleImage", "image", "imageUrl", "thumbnail")

    private fun scopedArtwork(row: JsonObject, fields: List<String>): String? {
        val references = mutableListOf<String?>()
        val square = mutableListOf<String?>()
        for (field in fields) {
            when (val value = row[field]) {
                is JsonPrimitive -> references += PublicArtwork.reference(value.takeIf { it.isString }?.content)
                is JsonObject -> {
                    val refs = listOf("url", "src", "imageUrl").map { PublicArtwork.reference(value.text(it)) }
                    references += refs
                    val width = value.number("width")
                    if (width != null && width > 0 && width == value.number("height")) square += refs
                }
                else -> Unit
            }
        }
        // Only declared dimensions of an exact image count; no format-number inference,
        // guessed rendition URLs, site-wide art, or title matching for an episode.
        return PublicArtwork.unique(square) ?: PublicArtwork.unique(references)
    }

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.number(key: String): Int? =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private fun JsonObject.requiredText(key: String, scoped: Boolean = false): String =
        text(key)?.takeIf { goodText(it, 1_024) }
            ?: if (scoped) malformedListingRow() else malformedPublicCatalogue()

    private fun goodText(text: String, maxLength: Int): Boolean =
        text.isNotBlank() && text.length <= maxLength && text.none(Char::isISOControl)

    private fun presenters(row: JsonObject): List<String> =
        (row["hosts"] as? JsonArray)?.mapNotNull {
            val host = it as? JsonObject ?: return@mapNotNull null
            listOfNotNull(host.text("name"), host.text("surname")).joinToString(" ")
                .takeIf { name -> goodText(name, 256) }
        }?.distinct()?.take(20).orEmpty()

    private fun broadcastTime(text: String): BroadcastTime? = try {
        BroadcastTime.WithOffset(OffsetDateTime.parse(text))
    } catch (_: DateTimeParseException) {
        try {
            BroadcastTime.Local(LocalDateTime.parse(text))
        } catch (_: DateTimeParseException) {
            null
        }
    }
}

internal data class PublicEpisodePage(
    val showName: String, val reportedTotal: Int, val episodes: List<Episode>,
    val artworkRef: String? = null, val description: String? = null,
)


internal data class PublicEpisodeDetail(val showName: String, val episode: Episode, val artworkRef: String? = null)
