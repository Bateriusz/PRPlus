package pl.prplus.archive.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.saveUiScreenshot
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveProvenance
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicCatalogueRejection
import pl.prplus.archive.catalog.PublicCatalogueTransport
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationDirectory
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.ui.theme.PRPlusTheme
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class FullProgrammeImportUiTest {
    @get:Rule val ui = createComposeRule()

    @Test
    fun localSearchAutomaticallyFetchesDirectoryOnlyProgrammeOncePerVisit() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val station = PublicStationDirectory("dwojka", "Dwójka")
        val route = "/dwojka/audycje/glosy-z-przeszlosci,755"
        val calls = CopyOnWriteArrayList<String>()
        val continueListing = CompletableDeferred<Unit>()
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            calls += path
            check(path == route)
            continueListing.await()
            val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
            val record = """{"antenna":"dwojka","categoryId":755,"showName":"Głosy z przeszłości","total":1,"showEpisodes":[{"articleId":12345,"title":"Nagranie testowe","sounds":["https://static.prsa.pl/f14f2800-ec58-4223-bae0-dab39be57ac2.mp3"]}]}"""
            val stream = "0:{\"urlParts\":[$parts]}\n1:$record\n"
            """<html><script>self.__next_f.push([1,${JsonPrimitive(stream)}])</script></html>"""
        }, listOf(station))
        ArchiveRepository(context, null).use { repository ->
            // Represents an upgraded local catalogue with programme provenance but
            // no admitted direct-import route and no episode rows.
            val programme = Programme(ArchiveId(source.namespace, "dwojka:755"), station.stationId(),
                "Głosy z przeszłości", provenance = ArchiveProvenance(route))
            runBlocking {
                repository.synchronize(object : ArchiveSource {
                    override val namespace = source.namespace
                    override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                        ArchiveReply.Page("prior-directory", listOf(station.entry(), programme), null)
                }, RefreshMode.OBSERVATIONAL)
                assertEquals(null, repository.programmeImportPath(programme.id))
            }
            val model = ArchiveBrowserModel(LocalArchiveBrowserData(repository, source))
            try {
                ui.setContent { PRPlusTheme { ArchiveBrowserScreen(model) } }
                ui.runOnIdle(model::foregroundStarted)
                ui.waitUntil(8_000) { !model.state.value.loading }
                ui.onNodeWithTag("archive-search").performClick()
                input("archive-query", "Glosy")
                ui.waitUntil(8_000) { model.state.value.rows.any { it.key == programme.key } }
                clickRow("dwojka:755")
                ui.waitUntil(8_000) { calls.isNotEmpty() }
                ui.runOnIdle { model.browseUiVisible(); model.retryLoad(); model.browseUiVisible() }
                assertEquals(listOf(route), calls.toList())
                continueListing.complete(Unit)
                ui.waitUntil(12_000) { model.state.value.rows.any { it.hasMp3 } && model.state.value.work == null }
                clickRow("dwojka:755:12345")
                show("Publiczny link MP3")
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("playback-entry"))
                ui.onNodeWithTag("playback-entry").assertIsDisplayed()
                assertEquals(listOf(route), calls.toList())
                saveUiScreenshot("selected-programme-source")
            } finally { ui.runOnIdle { model.viewModelScope.cancel() } }
        }
    }

    @Test
    fun latePageLinkImportsAll312PartsAcross32PagesAndResumesPastAnInterruption() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = "complete-programme-${UUID.randomUUID()}.db"
        val repository = ArchiveRepository(context, database)
        val calls = CopyOnWriteArrayList<Int>()
        val stoppedAtEleven = AtomicBoolean()
        val resumedReachedTwelve = AtomicBoolean()
        val continueAfterInspection = CompletableDeferred<Unit>()
        val requestedFailedAlias = AtomicBoolean()
        val station = PublicStationDirectory("trojka", "Trójka")
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ ->
            if (path == FAILED_ALIAS) {
                requestedFailedAlias.set(true)
                throw PublicCatalogueRejection(SourceFailure.INVALID_METADATA, localListingFailure = true)
            }
            check(path == PATH || path.startsWith("$PATH?page=")) { "Only the confirmed programme may be requested" }
            val page = path.substringAfter("?page=", "1").toInt()
            calls += page
            if (page == 11 && stoppedAtEleven.compareAndSet(false, true)) awaitCancellation()
            if (page == 12 && resumedReachedTwelve.compareAndSet(false, true)) continueAfterInspection.await()
            listing(path, page)
        }, listOf(station))
        val model = ArchiveBrowserModel(LocalArchiveBrowserData(repository, source))
        var rendered by mutableStateOf(model)
        var restoredModel: ArchiveBrowserModel? = null
        var restoredRepository: ArchiveRepository? = null
        var firstClosed = false
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(rendered) } }
            click("Dodaj audycję z linku")
            input("archive-link", "https://www.polskieradio.pl$PATH?page=32")
            show("Sprawdź link przed dodaniem")
            assertTrue(calls.isEmpty())
            ui.waitUntil(8_000) { !model.state.value.loading }
            click("Dodaj do katalogu")
            ui.waitUntil(20_000) { stoppedAtEleven.get() && model.state.value.route.kind == ArchiveScreenKind.PROGRAMME }
            showCollectionHeading("Rocka klasyka według Wiernika")
            ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("row:trojka:9101:100001"))
            ui.onNodeWithTag("row:trojka:9101:100001").assertIsDisplayed()
            click("Zatrzymaj")
            ui.waitUntil(5_000) { model.state.value.work == null }
            assertEquals((1..11).toList(), calls.toList())
            // A new repository handle sees the same durable checkpoint, not a
            // continuation kept alive solely in the screen's memory.
            ArchiveRepository(context, database).use { reopened ->
                val state = runBlocking { source.importStatus(reopened, checkNotNull(source.previewLink("https://www.polskieradio.pl$PATH"))) }
                assertEquals(10L, state.committedPages)
                assertNotNull(state.checkpoint)
                assertEquals(100L, state.counts.episodes)
            }

            click("Kontynuuj pobieranie odcinków")
            ui.waitUntil(8_000) {
                resumedReachedTwelve.get() && model.state.value.route.kind == ArchiveScreenKind.PROGRAMME &&
                    !model.state.value.loading
            }
            showCollectionHeading("Rocka klasyka według Wiernika")
            assertEquals((1..11).toList() + listOf(11, 12), calls.toList())
            continueAfterInspection.complete(Unit)
            ui.waitUntil(35_000) { model.state.value.work == null && model.state.value.status?.counts?.episodes == 312L }
            assertEquals(ArchiveScreenKind.PROGRAMME, model.state.value.route.kind)
            ui.waitUntil(8_000) { model.state.value.programmeImport?.complete == true }
            showCollectionHeading("Rocka klasyka według Wiernika")
            click("Szczegóły listy odcinków")
            show("Zapisane odcinki tej audycji: 312")
            show("Pobrano wszystkie strony tej audycji.")
            show("Cały zapisany katalog nadal może być niepełny.")
            assertEquals((1..11).toList() + (11..32).toList(), calls.toList())
            val programmeKey = EntryKey(EntryKind.PROGRAMME, ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:9101"))
            val items = runBlocking {
                repository.entries(
                    PublicRadioArchive.NAMESPACE,
                    EntryKind.EPISODE,
                    programmeKey,
                    limit = 500,
                ).filterIsInstance<Episode>()
            }
            assertEquals((100001..100312).map { "trojka:9101:$it" }.toSet(), items.map { it.id.sourceKey }.toSet())
            assertEquals(156, items.groupBy { it.broadcastTime?.local?.toLocalDate() }.size)
            assertTrue(items.groupBy { it.broadcastTime?.local?.toLocalDate() }.values.all { it.size == 2 })

            ui.onNodeWithTag("archive-back").performClick()
            ui.onNodeWithTag("archive-settings").performClick()
            click("Wyświetl")
            show("Anteny: 1 · Audycje: 1 · Odcinki: 312")
            repeat(2) { ui.onNodeWithTag("archive-back").performClick() }
            ui.onNodeWithTag("archive-search").performClick()
            input("archive-query", DATE.minusDays(155).toString())
            ui.waitUntil(10_000) { !model.state.value.loading && model.state.value.rows.isEmpty() }
            // The underlying archive still supports date lookups for callers
            // other than programme-only global UI search.
            assertEquals(setOf("trojka:9101:100311", "trojka:9101:100312"),
                runBlocking { repository.search(DATE.minusDays(155).toString()) }.map { it.id.sourceKey }.toSet())

            click("Dodaj audycję z linku")
            input("archive-link", "https://www.polskieradio.pl$FAILED_ALIAS")
            ui.waitUntil(8_000) { !model.state.value.loading }
            click("Dodaj do katalogu")
            ui.waitUntil(8_000) { model.state.value.importError && model.state.value.work == null }
            assertTrue(requestedFailedAlias.get())
            show("Nie udało się odczytać tej strony publicznego archiwum.")
            assertEquals(PATH, runBlocking { repository.programmeImportPath(programmeKey.id) })

            // A directory observation changes metadata provenance, but it
            // does not change the route that the person actually confirmed.
            runBlocking {
                val current = repository.entry(programmeKey) as Programme
                val alias = current.copy(provenance = ArchiveProvenance(FAILED_ALIAS))
                val catalogue = object : ArchiveSource {
                    override val namespace = PublicRadioArchive.NAMESPACE
                    override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                        ArchiveReply.Page("changed-programme-alias", listOf(alias), null)
                }
                repository.synchronize(catalogue, RefreshMode.OBSERVATIONAL)
                assertEquals(alias, repository.entry(programmeKey))
            }

            ui.runOnIdle { model.viewModelScope.cancel() }
            repository.close()
            firstClosed = true
            val secondRepository = ArchiveRepository(context, database)
            restoredRepository = secondRepository
            val restoredSource = PublicRadioArchive.withTransport(
                PublicCatalogueTransport { _, _ -> error("Reopened catalogue must not fetch anything") },
                listOf(station),
            )
            val restored = ArchiveBrowserModel(LocalArchiveBrowserData(secondRepository, restoredSource))
            restoredModel = restored
            ui.runOnIdle { rendered = restored }
            ui.waitUntil(8_000) { !restored.state.value.loading }
            ui.onNodeWithTag("archive-settings").performClick()
            click("Wyświetl")
            show("Katalog częściowy. Nie wszystkie audycje są ujęte w zapisanym katalogu.")
            show("Anteny: 1 · Audycje: 1 · Odcinki: 312")
            repeat(2) { ui.onNodeWithTag("archive-back").performClick() }
            clickRow("trojka")
            ui.waitUntil(8_000) { !restored.state.value.loading }
            clickRow("trojka:9101")
            ui.waitUntil(8_000) { restored.state.value.programmeImport?.complete == true }
            show("Pobrano wszystkie strony tej audycji.")
            click("Szczegóły listy odcinków")
            show("Zapisane odcinki tej audycji: 312")
            saveUiScreenshot("programme-complete")
        } finally {
            ui.runOnIdle {
                model.viewModelScope.cancel()
                restoredModel?.viewModelScope?.cancel()
            }
            restoredRepository?.close()
            if (!firstClosed) repository.close()
            context.deleteDatabase(database)
        }
    }

    private fun showCollectionHeading(title: String) {
        // An episode row also carries the exact name of its programme.
        // Check the actual accessible collection title rather than either row.
        val heading = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        ui.onNodeWithTag("archive-screen").performScrollToNode(heading)
        ui.onNode(heading).assertIsDisplayed()
    }

    private fun show(text: String) {
        ui.waitUntil(8_000) { ui.onAllNodesWithTag("archive-screen").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text))
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    private fun click(text: String) {
        show(text)
        ui.onNodeWithText(text).performClick()
    }

    private fun clickRow(id: String) {
        val tag = "row:$id"
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).performClick()
    }

    private fun input(tag: String, text: String) {
        if (tag != "archive-query") ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
        val field = ui.onNodeWithTag(tag)
        field.performClick()
        field.performTextReplacement(text)
        field.performImeAction()
    }

    private fun listing(path: String, page: Int): String {
        val start = (page - 1) * 10 + 1
        val rows = (start..minOf(start + 9, 312)).joinToString(",") { n ->
            val day = DATE.minusDays(((n - 1) / 2).toLong())
            val part = (n - 1) % 2 + 1
            val clock = if (part == 1) "22:05:00" else "23:05:00"
            """{"articleId":${100000 + n},"title":"Rocka klasyka według Wiernika, cz. $part",
               "date":"${day}T$clock","sounds":["https://static.prsa.pl/f14f2800-ec58-4223-bae0-dab39be57ac2.mp3"]}"""
        }
        val route = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val list = """{"antenna":"trojka","categoryId":9101,"showName":"Rocka klasyka według Wiernika",
            "total":312,"showEpisodes":[$rows]}""".replace("\n", "")
        val records = "0:{\"urlParts\":[$route]}\n1:$list\n"
        return """<html><script>self.__next_f.push([1,${JsonPrimitive(records)}])</script></html>"""
    }

    companion object {
        private const val FAILED_ALIAS = "/trojka/audycje/nowy-adres,9101"
        private const val PATH = "/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101"
        private val DATE = LocalDate.parse("2024-04-05")
    }
}
