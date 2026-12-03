package pl.prplus.archive.catalog

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PublicRecordingTest {
    private val station = PublicStationDirectory("dwojka", "Dwójka")
    private val programme = PublicProgrammeLink(812, "/dwojka/audycje/proba,812")
    private val a = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val b = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
    private fun media(id: String) = "https://static.prsa.pl/$id.mp3"
    private fun detail(id: String) = "${programme.path}/odcinek/fragment,$id"
    private fun html(path: String, payload: String, cards: String = ""): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val records = "0:{\"urlParts\":[$parts]}\na:$payload\n"
        return "<html>$cards<script>self.__next_f.push([1,${JsonPrimitive(records)}])</script></html>"
    }

    private fun card(path: String, title: String) = """<a href="$path"><h4 class="title">$title</h4></a>"""

    private fun listing(vararg namesAndSounds: Pair<String, String>, cards: String = ""): List<Episode> {
        val rows = namesAndSounds.mapIndexed { i, (name, sounds) ->
            """{"articleId":${i + 1},"title":${JsonPrimitive(name)},"sounds":$sounds}"""
        }
        val payload = """{"antenna":"dwojka","categoryId":812,"showName":"Test","total":${rows.size},"showEpisodes":[${rows.joinToString(",")}]}"""
        return PublicCatalogueHtml.episodes(html(programme.path, payload, cards), station, programme, 1).episodes
    }

    @Test fun noDeclarationIsDifferentFromAnUnsupportedOrAmbiguousRecording() {
        val tracks = listing(
            "None" to "null",
            "Empty" to "[]",
            "Object" to """[{"url":"${media(a)}"}]""",
            "Redirect" to """["https://static.prsa.pl/$a.mp3?key=private"]""",
            "Many" to """["${media(a)}","${media(b)}"]""",
            "Mixed" to """["${media(a)}","https://invalid.test/unknown"]""",
            "One" to """["${media(b)}","${media(b)}"]""",
        )
        assertEquals(listOf(ArchiveMedia.Unknown, ArchiveMedia.Unknown), tracks.take(2).map { it.media })
        tracks.subList(2, 6).forEachIndexed { i, e ->
            assertEquals(ArchiveMedia.Unavailable(if(i<2) Unavailability.UNSUPPORTED_LOCATOR else Unavailability.AMBIGUOUS_RECORDINGS), e.media)
            assertNull(PublicRadioArchive.resolveMp3(e))
        }
        assertEquals("dwojka:812:7", tracks.last().id.sourceKey)
        assertEquals(media(b), PublicRadioArchive.resolveMp3(tracks.last()).toString())
    }

    @Test fun onlyUniquePublishedSameProgrammeCardSuppliesCandidateMetadataPath() {
        val rows = listing(
            "A & B" to "[]", "Repeated" to "null", "Repeated" to "null",
            "Wrong programme" to "null", "Two links" to "null", "No card" to "null",
            cards = card(detail(a), "A &amp; B") + card(detail(b), "Repeated") +
                card("/dwojka/audycje/inny,999/odcinek/fragment,$b", "Wrong programme") +
                card(detail(a).replace("fragment", "jeden"), "Two links") +
                card(detail(b).replace("fragment", "dwa"), "Two links"),
        )
        assertEquals(detail(a), rows.first().provenance?.catalogueRef)
        assertNull(PublicRadioArchive.resolveMp3(rows.first())) // Permalink suffix is not a declared MP3.
        rows.drop(1).forEachIndexed { i, e -> assertEquals("article:${i + 2}", e.provenance?.catalogueRef) }
    }

    @Test fun detailKeepsExactArticleSummaryAndArtworkSeparateFromProgrammeAndSiteImages() {
        val path = detail(b)
        val programmeImage = "https://static.prsa.pl/$a.file"
        val articleImage = "https://static.prsa.pl/$b.file"
        val payload = """{"antenna":"dwojka","categoryId":812,"showTitle":"Test","articleId":19,"title":"Fragment",
            "showImage":"$programmeImage","articleImage":"$articleImage","description":"Tylko ten odcinek."}""".replace("\n", "")
        val result = PublicCatalogueHtml.episodeDetail(
            html(path, payload, """<img alt="Test" src="$programmeImage">"""),
            PublicCatalogueLink(station, programme, path),
        )
        assertEquals(PublicArtwork.reference(programmeImage), result.artworkRef)
        assertEquals(PublicArtwork.reference(articleImage), result.episode.provenance?.artworkRef)
        assertEquals("Tylko ten odcinek.", result.episode.description)
    }

    @Test fun directDetailBindsThePublishedRecordingAndNeverChoosesAFirstAlternative() {
        val path = detail(b)
        val link = PublicCatalogueLink(station, programme, path)
        fun load(vararg sounds: String): Episode {
            val json = sounds.joinToString(",") { JsonPrimitive(it).toString() }
            val payload = """{"antenna":"dwojka","categoryId":812,"showTitle":"Test","articleId":19,"title":"Fragment","sounds":[$json]}"""
            return PublicCatalogueHtml.episodeDetail(html(path, payload), link).episode
        }
        val valid = load("http://static.prsa.pl/$b.mp3")
        assertEquals("dwojka:812:19", valid.id.sourceKey)
        assertEquals(media(b), PublicRadioArchive.resolveMp3(valid).toString())
        for (declarations in listOf(arrayOf(media(a), media(b)), arrayOf(media(b), media(a)))) {
            assertNull(PublicRadioArchive.resolveMp3(load(*declarations)))
        }
        assertThrows(PublicCatalogueRejection::class.java) { load(media(a)) }
    }
}
