package pl.prplus.archive.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveCounts
import pl.prplus.archive.catalog.ArchiveEntry
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.BroadcastTime
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.IndexCoverage
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.PolishSearch
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.ui.theme.PRPlusTheme
import java.time.Instant
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class)
class ArchiveBrowserUiTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var fixture: Fixture
    private lateinit var model: ArchiveBrowserModel

    private fun launch() {
        fixture = Fixture()
        model = ArchiveBrowserModel(fixture)
        ui.setContent { PRPlusTheme { ArchiveBrowserScreen(model) } }
    }

    private fun clickText(text: String) {
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text))
        ui.onNodeWithText(text).performClick()
    }

    private fun showCollectionHeading(title: String) {
        // An episode row also carries the exact name of its programme.
        // Check the actual accessible collection title rather than either row.
        val heading = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        ui.onNodeWithTag("archive-screen").performScrollToNode(heading)
        ui.onNode(heading).assertIsDisplayed()
    }

    private fun show(text: String) {
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text))
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    private fun clickRow(id: String) {
        val tag = "row:$id"
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).performClick()
    }

    private fun input(tag: String, text: String) {
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
        val field = ui.onNodeWithTag(tag)
        field.performClick()
        field.performTextReplacement(text)
        field.performImeAction()
        ui.waitUntil(5_000) { !model.state.value.loading }
    }

    @Test
    fun browsesStationsAndEpisodeDetailsWithoutStartingPlayback() {
        launch()
        clickRow("third")
        clickRow("wiernik")
        showCollectionHeading("Rocka klasyka według Wiernika")
        // Rows are descending by broadcast time, with missing media explicitly marked.
        clickRow("wiernik-latest")
        show("Nocne granie")
        show("Brak publicznego linku MP3")
        ui.onNodeWithTag("playback-entry").assertDoesNotExist()
        ui.onNodeWithText("Wstecz").performClick()
        clickRow("wiernik-old")
        show("Publiczny link MP3")
        ui.onNodeWithTag("playback-entry").assertIsNotEnabled()
    }

    @Test
    fun globalSearchFindsPolishAliasesAndNestedResultsWithoutSelectingAnAntenna() {
        launch()
        clickText("Szukaj w całym archiwum")
        input("archive-query", "ROCKA KLASYKA WG WIERNIKA")
        clickRow("wiernik")
        clickRow("wiernik-old")
        show("Wieczorne granie")
        ui.onNodeWithText("Wstecz").performClick()
        ui.onNodeWithText("Wstecz").performClick()
        ui.onNodeWithTag("archive-query").assertIsDisplayed()
        show("ROCKA KLASYKA WG WIERNIKA")
        input("archive-query", "strefa dread")
        clickRow("dread")
        clickRow("dread-episode")
        show("Strefa Dread w sobotę")
        ui.onNodeWithText("Wstecz").performClick()
        ui.onNodeWithText("Wstecz").performClick()
        input("archive-query", "Lucja Zak")
        clickRow("other")
        show("Zapiski z północy")
        ui.onNodeWithText("Wstecz").performClick()
        input("archive-query", "2024-04-05")
        clickRow("wiernik-old")
        show("Wieczorne granie")
    }

    @Test
    fun partialSearchOffersConfirmedUnlistedProgrammeImportAndMakesItGloballySearchable() {
        launch()
        clickText("Szukaj w całym archiwum")
        input("archive-query", "zagubiona audycja")
        show("Brak wyników w zapisanym katalogu.")
        show("Brak wyniku nie oznacza, że audycja nie istnieje. Jeśli masz publiczny link, dodaj ją do katalogu.")
        clickText("Dodaj audycję z linku")
        input("archive-link", "https://nieznany.invalid/link")
        show("Ten link nie prowadzi do obsługiwanej publicznej audycji lub odcinka Polskiego Radia. Sprawdź adres.")
        ui.onNodeWithTag("confirm-link").assertDoesNotExist()
        input("archive-link", Fixture.PROGRAMME_LINK)
        show("Sprawdź link przed dodaniem")
        ui.runOnIdle { assertEquals(0, fixture.importCalls) }
        clickText("Dodaj do katalogu")
        showCollectionHeading("Zagubiona audycja")
        clickRow("unlisted-ep")
        show("Publiczny link MP3")
        ui.onNodeWithText("Wstecz").performClick()
        ui.onNodeWithText("Wstecz").performClick()
        clickRow("unlisted")
        showCollectionHeading("Zagubiona audycja")
        ui.runOnIdle { assertEquals(1, fixture.importCalls) }
    }

    @Test
    fun confirmedEpisodeLinkOpensExactEpisodeNotProgrammeList() {
        launch()
        clickText("Dodaj audycję z linku")
        input("archive-link", Fixture.EPISODE_LINK)
        show("Sprawdź link przed dodaniem")
        clickText("Dodaj do katalogu")
        show("Zapomniany wieczór")
        show("Publiczny link MP3")
    }

    @Test
    fun offlineRefreshShowsCachedRowsAndCanBeRetried() {
        launch()
        clickText("Indeksuj publiczny katalog")
        show("Brak połączenia. Zapisane wyniki nadal są dostępne.")
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("row:third"))
        ui.onNodeWithTag("row:third").assertIsDisplayed()
        clickText("Spróbuj ponownie")
        show("Katalog częściowy. Nie wszystkie audycje są ujęte w zapisanym katalogu.")
        ui.onAllNodesWithText("Brak połączenia. Zapisane wyniki nadal są dostępne.").assertCountEquals(0)
        ui.runOnIdle { assertEquals(2, fixture.refreshCalls) }
    }

    private class Fixture : ArchiveBrowserData {
        override val namespace = PublicRadioArchive.NAMESPACE
        private val source = PublicRadioArchive()
        private val third = Station(id("third"), "Trójka")
        private val fourth = Station(id("fourth"), "Czwórka")
        private val programme = Programme(id("wiernik"), third.id, "Rocka klasyka według Wiernika")
        private val dread = Programme(id("dread"), third.id, "Strefa Dread")
        private val other = Programme(id("other"), fourth.id, "Zapiski z północy", listOf("Łucja Żak"))
        private val unlisted = Programme(id("unlisted"), third.id, "Zagubiona audycja")
        private val available = ArchiveMedia.Reference("mp3:f14f2800-ec58-4223-bae0-dab39be57ac2")
        private val missing = Episode(id("wiernik-latest"), programme.id, "Nocne granie", broadcastTime = time("2024-04-06T20:00"))
        private val old = Episode(id("wiernik-old"), programme.id, "Wieczorne granie", broadcastTime = time("2024-04-05T20:00"), media = available)
        private val dreadEpisode = Episode(id("dread-episode"), dread.id, "Strefa Dread w sobotę", media = available)
        private val unlistedEpisode = Episode(id("unlisted-ep"), unlisted.id, "Zapomniany wieczór", media = available)

        private val indexed = mutableListOf<ArchiveEntry>(third, fourth, programme, dread, other, old, missing, dreadEpisode)
            .apply { addAll((1..28).map { Programme(id("filler$it"), fourth.id, "Archiwum 20$it") }) }
        var importCalls = 0
            private set
        var refreshCalls = 0
            private set
        private var failure: SourceFailure? = null

        override suspend fun status(): IndexStatus = IndexStatus(
            namespace, IndexCoverage.PARTIAL,
            ArchiveCounts(
                indexed.count { it is Station }.toLong(),
                indexed.count { it is Programme }.toLong(),
                indexed.count { it is Episode }.toLong(),
            ),
            2, null, null, null, failure, null, lastObservedAt = Instant.parse("2026-01-02T02:10:00Z"),
        )

        override suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow> =
            indexed.filter {
                it.key.kind == kind && when (it) {
                    is Programme -> it.station == parent?.id
                    is Episode -> it.programme == parent?.id
                    else -> true
                }
            }.let { rows ->
                if (kind == EntryKind.EPISODE) rows.sortedByDescending { (it as Episode).broadcastTime?.local }
                else rows.sortedBy { it.title }
            }.drop(offset).take(limit).map(::decorate)

        override suspend fun row(key: EntryKey): ArchiveRow? = indexed.firstOrNull { it.key == key }?.let(::decorate)

        override suspend fun search(query: String, limit: Int): List<ArchiveRow> {
            val match = PolishSearch.prefixMatch(query)?.split(' ') ?: return emptyList()
            return indexed.filter { entry ->
                val words = PolishSearch.document(entry.title, (entry as? Programme)?.presenters.orEmpty().joinToString(" ")).split(' ')
                val at = (entry as? Episode)?.broadcastTime?.local?.toLocalDate()
                val dates = at?.let(PolishSearch::broadcastTerms).orEmpty().split(' ')
                entry !is Station && match.all { term ->
                    val word = term.substringAfter(':').trimEnd('*')
                    if (term.startsWith("search_terms:")) words.any { it.startsWith(word) }
                    else word in dates
                }
            }.take(limit).map(::decorate)
        }

        override fun preview(raw: String): ArchiveLinkPreview? = source.previewLink(raw)?.let {
            ArchiveLinkPreview("https://www.polskieradio.pl${it.episodePath ?: it.programme.path}", it.station.title, it.episodePath != null)
        }

        override suspend fun refresh(restart: Boolean): IndexStatus {
            refreshCalls++
            failure = if (refreshCalls == 1) SourceFailure.OFFLINE else null
            return status()
        }

        override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
            importCalls++
            if (unlisted !in indexed) indexed += listOf(unlisted, unlistedEpisode)
            return ArchiveImport(status(), if (preview.isEpisode) unlistedEpisode.key else unlisted.key)
        }

        private fun decorate(entry: ArchiveEntry): ArchiveRow {
            val programme = (entry as? Episode)?.let { e -> indexed.firstOrNull { it.id == e.programme } as? Programme }
            val stationId = (programme ?: entry as? Programme)?.station
            return ArchiveRow(
                entry, indexed.firstOrNull { it.id == stationId }?.title, programme?.title,
                entry is Episode && PublicRadioArchive.resolveMp3(entry) != null,
            )
        }

        private fun id(key: String) = ArchiveId(namespace, key)
        private fun time(iso: String) = BroadcastTime.Local(LocalDateTime.parse(iso))

        companion object {
            const val PROGRAMME_LINK = "https://www.polskieradio.pl/trojka/audycje/zagubiona,7777"
            const val EPISODE_LINK = "$PROGRAMME_LINK/odcinek/zapomniany-wieczor,f14f2800-ec58-4223-bae0-dab39be57ac2"
        }
    }
}
