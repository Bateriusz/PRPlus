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

    @Test fun programmeMetadataIsBoundToProgrammeAndNotCopiedToEpisodes() {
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
        assertNull(listing.episodes.single().provenance?.artworkRef)
    }

    private fun document(path: String, payload: String, markup: String): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val stream = "0:{\"urlParts\":[$parts]}\n1:$payload\n"
        return "$markup<script>self.__next_f.push([1," + JsonPrimitive(stream) + "])</script>"
    }
}
