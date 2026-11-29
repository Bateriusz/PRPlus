package pl.prplus.archive.catalog

import org.junit.Assert.*
import org.junit.Test

class PublicStationLogosTest {
    @Test fun everySupportedStationHasItsOwnPublisherReference() {
        val references = PUBLIC_DIRECTORIES.map { station ->
            requireNotNull(PublicStationLogos.reference(station.stationId()))
        }
        assertEquals(7, references.size)
        assertEquals(7, references.map { PublicStationLogos.url(it) }.toSet().size)
        assertEquals("https://static.prsa.pl/images/4ebc48da-9dda-44b7-9084-5c7554cc09d3.webp?format=120",
            PublicStationLogos.url("pr-station-logo:czworka"))
        assertTrue(references.all { PublicStationLogos.url(it)?.startsWith("https://") == true })
        assertNull(PublicStationLogos.reference(ArchiveId(ArchiveNamespace("other"), "czworka")))
        assertNull(PublicStationLogos.reference(ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:9101")))
        assertNull(PublicStationLogos.url("pr-station-logo:chopin?url=https://evil.invalid"))
        assertNull(PublicArtwork.reference(requireNotNull(PublicStationLogos.url("pr-station-logo:chopin"))))
        assertNull(PublicArtwork.url("pr-station-logo:czworka"))
    }
}
