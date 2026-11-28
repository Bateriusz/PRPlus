package pl.prplus.archive.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PolishSearchTest {
    @Test
    fun foldsCanonicalTitlesAndAbbreviationsToOneDocument() {
        val canonical = PolishSearch.document("Rocka klasyka według Wiernika")
        assertEquals("rocka klasyka wedlug wiernika", canonical)
        assertEquals(canonical, PolishSearch.document("ROCKA KLASYKA WG WIERNIKA"))
        assertEquals(canonical, PolishSearch.document("rocka klasyka wedlug wiernika"))
    }

    @Test
    fun foldsStrokeAndCombiningMarksButKeepsOpaqueIdentitySeparate() {
        assertEquals("lodz kazmierz", PolishSearch.document("Ło\u0301dź Kaźmierz"))
        val namespace = ArchiveNamespace("fixture")
        check(ArchiveId(namespace, "Łódź") != ArchiveId(namespace, "Lodz"))
        check(ArchiveId(namespace, "same") != ArchiveId(ArchiveNamespace("other"), "same"))
    }

    @Test
    fun outputOnlyContainsBoundedPrefixTokensNotFtsOperators() {
        assertEquals(
            "search_terms:w* AND search_terms:or* AND search_terms:not* AND broadcast_terms:d20260712",
            PolishSearch.prefixMatch("W OR \"NOT\"\n2026-07-12"),
        )
        assertNull(PolishSearch.prefixMatch("\"\" ** :: ?? 💿"))
        assertNull(PolishSearch.prefixMatch("2024-04-31"))
        assertEquals("broadcast_terms:m202404", PolishSearch.prefixMatch("2024-04"))
        val conjunctions = PolishSearch.prefixMatch((1..30).joinToString(" ") { "term$it" })!!.split(" AND ")
        assertEquals(16, conjunctions.size)
    }
}
