package pl.prplus.archive.catalog

import org.junit.Assert.*
import org.junit.Test
import java.net.URLEncoder
import kotlinx.serialization.json.JsonPrimitive

class PublicArtworkTest {
    private val id = "00000000-0000-4000-8000-000000000001"
    private val other = "00000000-0000-4000-8000-000000000002"
    private val image = "https://static.prsa.pl/$id.file?format=700"
    private val reference = "pr-art:/$id.file:700"

    @Test fun directAndNextImageDeclarationsResolveOnlyTheApprovedOrigin() {
        assertEquals(reference, PublicArtwork.reference(image))
        val encoded = URLEncoder.encode(image, "UTF-8")
        assertEquals(reference, PublicArtwork.reference("/_next/image?url=$encoded&amp;w=640&amp;q=75"))
        assertEquals(image, PublicArtwork.url(reference))
        assertEquals("https://static.prsa.pl/images/$id.jpg",
            PublicArtwork.url(PublicArtwork.reference("//static.prsa.pl/images/$id.jpg")))
        for (invalid in listOf(
            "https://other.invalid/$id.file", "https://static.prsa.pl.evil/$id.file",
            "https://user@static.prsa.pl/$id.file", "https://static.prsa.pl:444/$id.file",
            "https://static.prsa.pl/$id.mp3", "https://static.prsa.pl/../$id.file",
            "https://static.prsa.pl/$id.file?token=private", "https://static.prsa.pl/$id.file#fragment",
            "/_next/image?url=https%3A%2F%2Fother.invalid%2F$id.file&w=640&q=75",
        )) assertNull(invalid, PublicArtwork.reference(invalid))
        assertNull(PublicArtwork.url(image))
        assertNull(PublicArtwork.url("pr-art:/../$id.file"))
    }

    @Test fun duplicateSizesOfOneAssetAreNotAnAmbiguousProgrammeCover() {
        val html = """<img alt="Programme" src="$image">
            <img src='https://static.prsa.pl/$id.file?format=300' alt='Programme'>
            <img alt="Other" src="https://static.prsa.pl/$other.file">"""
        val images = PublicArtwork.images(html)
        assertEquals(reference, PublicArtwork.unique(images.getValue("Programme")))
        assertNull(PublicArtwork.unique(images.values.flatten()))
    }

    @Test fun programmeAndArticleImageDeclarationsAreScopedToTheirOwnIdentity() {
        val station = PublicStationDirectory("trojka", "Trójka")
        val path = "/trojka/audycje/programme,7"
        val directory = document(station.path,
            """{"station":"trojka","data":[{"categoryId":7,"name":"Programme","image":"$image"}]}""",
            """<a href="$path">Programme</a><img alt="Other" src="https://static.prsa.pl/$other.file">""")
        val programme = PublicCatalogueHtml.directory(directory, station).programmes.single()
        assertEquals(reference, programme.entry(station)?.provenance?.artworkRef)
        val page = document(path,
            """{"antenna":"trojka","categoryId":7,"total":1,"showName":"Programme","showEpisodes":[{"articleId":1,"title":"Episode","image":"https://static.prsa.pl/$other.file","sounds":[]}]}""",
            """<img alt="Programme" src="$image"><img alt="Episode" src="https://static.prsa.pl/$other.file">""")
        val listing = PublicCatalogueHtml.episodes(page, station, programme, 1)
        assertEquals(reference, listing.artworkRef)
        assertEquals("pr-art:/$other.file", listing.episodes.single().provenance?.artworkRef)
    }

    @Test fun squarePreferenceRequiresExplicitMatchingDimensionsAndValidatedUrl() {
        val path = "/trojka/audycje/programme,7"
        val station = PublicStationDirectory("trojka", "Trójka")
        val square = "https://static.prsa.pl/$other.file"
        fun chosen(dimensions: String, url: String = square): String? {
            val page = document(path, """{"antenna":"trojka","categoryId":7,"showName":"Programme","total":0,
                "showEpisodes":[],"image":"$image","cover":{"url":"$url",$dimensions}}""".replace("\n", ""), "")
            return PublicCatalogueHtml.episodes(page, station, PublicProgrammeLink(7, path), 1).artworkRef
        }
        assertEquals("pr-art:/$other.file", chosen(""""width":512,"height":512"""))
        assertNull(chosen(""""width":512,"height":256""")) // two competing assets, no square proof
        assertEquals(reference, chosen(""""width":512,"height":512""", "https://foreign.invalid/image"))
        assertNull(chosen(""""width":0,"height":0"""))
    }

    @Test fun observedWiernikFlightShapeSelectsProgrammeImageFromCompletedListing() {
        // Minimal synthetic reproduction of the owner-supplied 2026-11-29 HTML.
        // Keep the observed programme identity, total and public artwork URL;
        // use synthetic episode IDs/titles and no broadcaster audio or image bytes.
        val title = "Rocka klasyka według Wiernika"
        val path = "/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101"
        val cover = "https://static.prsa.pl/images/b3753a66-dcc5-4410-8bf9-807c78f078ce.file?format=700"
        val unrelated = "https://static.prsa.pl/images/$other.file?format=700"
        val station = PublicStationDirectory("trojka", "Trójka")
        val programme = PublicProgrammeLink(9101, path, title)
        val rows = (1..10).joinToString(",") { n ->
            """{"articleId":$n,"title":"Synthetic episode $n","sounds":[]}"""
        }
        val fallback = """{"showEpisodes":[],"variant":"radioShow","image":"$cover","antenna":"trojka","categoryId":9101,"showName":"$title","loading":true}"""
        val listing = """{"showEpisodes":[$rows],"variant":"radioShow","image":"$cover","antenna":"trojka","categoryId":9101,"showName":"$title","total":312}"""
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val shell = "0:{\"urlParts\":[$parts]}\n"
        val pending = "7:[\"$\",\"div\",null,{\"fallback\":[\"$\",\"\$L38\",null,$fallback]}]\n"
        val completed = "39:[\"$\",\"\$L38\",null,$listing]\n"
        val markup = """<head><meta property="og:image" content="$cover"><meta name="twitter:image" content="https://www.polskieradio.pl/images2/og-image.png"></head>
            <img alt="$title" src="$unrelated">"""
        val html = markup + listOf(shell, pending, completed).joinToString("") {
            "<script>self.__next_f.push([1," + JsonPrimitive(it) + "])</script>"
        }
        val result = PublicCatalogueHtml.episodes(html, station, programme, 1)
        assertEquals(312, result.reportedTotal)
        assertEquals(10, result.episodes.size)
        assertEquals(title, result.showName)
        assertEquals("pr-art:/images/b3753a66-dcc5-4410-8bf9-807c78f078ce.file:700", result.artworkRef)
        assertEquals(cover, PublicArtwork.url(result.artworkRef))
        assertTrue(result.episodes.all { it.programme.sourceKey == "trojka:9101" && it.provenance?.artworkRef == null })
    }

    private fun document(path: String, payload: String, markup: String): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val stream = "0:{\"urlParts\":[$parts]}\n1:$payload\n"
        return "$markup<script>self.__next_f.push([1," + JsonPrimitive(stream) + "])</script>"
    }
}
