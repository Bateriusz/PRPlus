package pl.prplus.archive.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.PublicRadioArchive

class ProgrammeCoverDesignTest {
    private fun official(key: String) = ArchiveId(PublicRadioArchive.NAMESPACE, key)

    @Test fun artworkEditionsUseExactProgrammeAndSourceKeysNotTitles() {
        assertEquals(CoverMotif.VINYL_PICK, programmeCoverDesign(official("trojka:9101"), "Inna pisownia").motif)
        assertEquals(CoverMotif.DUB_ECHO, programmeCoverDesign(official("trojka:11445"), "Inna pisownia").motif)
        assertEquals(CoverMotif.DUB_ECHO, programmeCoverDesign(official("czworka:3960"), "Archiwum").motif)
        assertNotEquals(CoverMotif.DUB_ECHO, programmeCoverDesign(official("czworka:10542"), "Strefa Dread").motif)
        assertNotEquals(CoverMotif.DUB_ECHO, programmeCoverDesign(official("trojka:10542"), "Strefa Dread").motif)
        assertNotEquals(CoverMotif.DUB_ECHO,
            programmeCoverDesign(ArchiveId(ArchiveNamespace("other-source"), "trojka:11445"), "Strefa Dread").motif)
        assertNotEquals(CoverMotif.VINYL_PICK, programmeCoverDesign(null, "Rocka klasyka według Wiernika").motif)
    }

    @Test fun genericEditionsStayStableOnRenameAndVaryAcrossNearbyProgrammes() {
        val ids = (9010..9090).map { official("trojka:$it") }
        val designs = ids.map { programmeCoverDesign(it, "Powtarzający się tytuł") }
        assertEquals(designs, ids.map { programmeCoverDesign(it, "Zmieniony tytuł") })
        assertEquals(setOf(CoverMotif.SIGNAL, CoverMotif.ORBIT, CoverMotif.CROSSING), designs.map { it.motif }.toSet())
        assertEquals((0..5).toSet(), designs.map { it.palette }.toSet())
        assertTrue(designs.any { it.mirrored } && designs.any { !it.mirrored })
        assertEquals(programmeCoverDesign(null, " Bez identyfikatora "), programmeCoverDesign(null, "bez identyfikatora"))
    }
}
