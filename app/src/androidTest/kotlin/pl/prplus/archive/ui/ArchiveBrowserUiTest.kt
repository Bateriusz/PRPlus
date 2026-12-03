package pl.prplus.archive.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import android.os.Bundle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
import pl.prplus.archive.catalog.DirectoryObservation
import pl.prplus.archive.catalog.IndexCoverage
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.PolishSearch
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.ui.theme.PRPlusTheme
import pl.prplus.archive.library.PersonalLibraries
import pl.prplus.archive.library.PersonalLibrary
import java.util.UUID
import kotlin.math.abs
import java.time.Instant
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class)
class ArchiveBrowserUiTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var fixture: Fixture
    private lateinit var model: ArchiveBrowserModel

    private fun launch(library: PersonalLibrary? = null) {
        fixture = Fixture()
        model = ArchiveBrowserModel(fixture, library = library)
        ui.setContent { PRPlusTheme { ArchiveBrowserScreen(model) } }
        awaitContent()
    }

    private fun awaitContent() = ui.waitUntil(8_000) {
        ui.onAllNodesWithTag("archive-screen").fetchSemanticsNodes().isNotEmpty()
    }

    private fun clickText(text: String) {
        awaitContent()
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text))
        ui.onNodeWithText(text).performClick()
    }

    private fun showCollectionHeading(title: String) {
        // An episode row also carries the exact name of its programme.
        // Check the actual accessible collection title rather than either row.
        val heading = hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        awaitContent()
        ui.onNodeWithTag("archive-screen").performScrollToNode(heading)
        ui.onNode(heading).assertIsDisplayed()
    }

    private fun show(text: String) {
        awaitContent()
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(text))
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    private fun clickRow(id: String) {
        val tag = "row:$id"
        awaitContent()
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
        ui.onNodeWithTag(tag).performClick()
    }

    private fun input(tag: String, text: String) {
        if (tag != "archive-query") ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(tag))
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
        ui.onNodeWithTag("archive-back").performClick()
        clickRow("wiernik-old")
        show("Publiczny link MP3")
        ui.onNodeWithTag("playback-entry").assertIsNotEnabled()
    }

    @Test
    fun globalSearchFindsPolishAliasesAndNestedResultsWithoutSelectingAnAntenna() {
        launch()
        ui.onNodeWithTag("archive-search").performClick()
        input("archive-query", "ROCKA KLASYKA WG WIERNIKA")
        clickRow("wiernik")
        clickRow("wiernik-old")
        show("Wieczorne granie")
        ui.onNodeWithTag("archive-back").performClick()
        ui.onNodeWithTag("archive-back").performClick()
        ui.onNodeWithTag("archive-query").assertIsDisplayed()
        ui.onNodeWithTag("archive-query").assertIsDisplayed()
        ui.onNodeWithText("ROCKA KLASYKA WG WIERNIKA").assertIsDisplayed()
        input("archive-query", "strefa dread")
        clickRow("dread")
        clickRow("dread-episode")
        show("Strefa Dread w sobotę")
        ui.onNodeWithTag("archive-back").performClick()
        ui.onNodeWithTag("archive-back").performClick()
        input("archive-query", "Lucja Zak")
        clickRow("other")
        show("Zapiski z północy")
        ui.onNodeWithTag("archive-back").performClick()
        input("archive-query", "2024-04-05")
        show("Brak wyników w zapisanym katalogu.")
        input("archive-query", "Wieczorne granie")
        show("Brak wyników w zapisanym katalogu.")
        input("archive-query", "Strefa Dread")
        ui.onNodeWithTag("row:dread-episode").assertDoesNotExist()
        clickRow("dread")
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("row:dread-episode"))
        ui.onNodeWithTag("row:dread-episode").assertIsDisplayed()
    }

    @Test
    fun partialSearchOffersConfirmedUnlistedProgrammeImportAndMakesItGloballySearchable() {
        launch()
        ui.onNodeWithTag("archive-search").performClick()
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
        ui.onNodeWithTag("archive-back").performClick()
        ui.onNodeWithTag("archive-back").performClick()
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
    fun stoppingPendingDetailLookupDoesNotReportACompletedNegativeObservation() {
        val base = Fixture()
        val target = Episode(ArchiveId(base.namespace,"pending-detail"),base.knownProgramme.id,"Pending")
        val row = ArchiveRow(target,canCheckDetail=true)
        val requested = CompletableDeferred<Unit>()
        val never = CompletableDeferred<ArchiveImport?>()
        val data = object : ArchiveBrowserData by base {
            override suspend fun row(key: EntryKey): ArchiveRow? = if(key==target.key) row else base.row(key)
            override suspend fun refreshEpisode(episode: Episode): ArchiveImport? {
                requested.complete(Unit)
                return never.await()
            }
        }
        val session = ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(session) } }
            ui.runOnIdle { session.open(row) }
            ui.waitUntil(8_000) { session.state.value.detail?.key==target.key }
            ui.runOnIdle { session.checkEpisode() }
            ui.waitUntil(8_000) { requested.isCompleted }
            ui.runOnIdle { session.pauseNetworkWork() }
            ui.waitUntil(8_000) { session.state.value.work==null && !session.state.value.loading }
            assertEquals(null,session.state.value.checkedEpisode)
            assertTrue(!session.state.value.importError)
            never.complete(null) // Explicit retry returned a real failure, unlike cancellation.
            ui.runOnIdle { session.checkEpisode() }
            ui.waitUntil(8_000) { session.state.value.work==null && session.state.value.checkedEpisode==target.key }
            assertTrue(session.state.value.importError)
        } finally { ui.runOnIdle { session.viewModelScope.cancel() } }
    }

    @Test
    fun denialFromPriorityWorkStopsTheWholeForegroundSession() {
        val base = Fixture()
        val first = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var ordinary = 0
        var selected = 0
        val data = object : ArchiveBrowserData by base {
            override suspend fun programmeImport(programme: ArchiveRow) =
                ProgrammeImportInfo(Fixture.PROGRAMME_LINK,base.status(),0)
            override suspend fun refresh(restart: Boolean): IndexStatus {
                ordinary++
                first.complete(Unit)
                release.await()
                return base.status().copy(checkpoint="next")
            }
            override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
                selected++
                return ArchiveImport(base.status().copy(failure=SourceFailure.NOT_AUTHORIZED),null)
            }
        }
        val session = ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(session) } }
            ui.runOnIdle { session.discover() }
            ui.waitUntil(8_000) { first.isCompleted }
            ui.runOnIdle { session.open(ArchiveRow(base.knownProgramme)) }
            ui.waitUntil(8_000) { session.state.value.programmeImport != null }
            ui.runOnIdle { session.continueImport() }
            release.complete(Unit)
            ui.waitUntil(8_000) { selected > 0 && session.state.value.work == null }
            assertEquals(1,ordinary)
            assertEquals(1,selected)
        } finally { ui.runOnIdle { session.viewModelScope.cancel() } }
    }

    @Test
    fun foregroundSessionAutomaticallyAdvancesBatchesAndGivesSelectedProgrammeFirstTurn() {
        val base = Fixture()
        val events = mutableListOf<String>()
        val firstPageInFlight = CompletableDeferred<Unit>()
        val finishFirstPage = CompletableDeferred<Unit>()
        val secondBatch = CompletableDeferred<Unit>()
        val callsAtPause = CompletableDeferred<Unit>()
        var globalPages = 0
        var selectedPages = 0
        val data = object : ArchiveBrowserData by base {
            override suspend fun programmeImport(programme: ArchiveRow): ProgrammeImportInfo? {
                if (programme.entry.id != base.knownProgramme.id) return null
                val scope = base.status().copy(committedPages = selectedPages.toLong(),
                    checkpoint = if (selectedPages in 1..5) selectedPages.toString() else null)
                return ProgrammeImportInfo(Fixture.PROGRAMME_LINK, scope, selectedPages.toLong())
            }
            override suspend fun refresh(restart: Boolean): IndexStatus {
                if (globalPages == 0) {
                    firstPageInFlight.complete(Unit)
                    finishFirstPage.await()
                }
                if (globalPages == 10 && !secondBatch.isCompleted) {
                    secondBatch.complete(Unit)
                    callsAtPause.await() // cancellation leaves this request uncommitted
                }
                events.add("global:" + ++globalPages)
                return base.status().copy(committedPages = globalPages.toLong(),
                    checkpoint = if (globalPages < 20) globalPages.toString() else null)
            }
            override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
                events.add("selected:" + ++selectedPages)
                return ArchiveImport(base.status().copy(committedPages = selectedPages.toLong(),
                    checkpoint = if (selectedPages < 6) selectedPages.toString() else null), base.knownProgramme.key)
            }
        }
        val session = ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(session) } }
            ui.waitUntil(8_000) { !session.state.value.loading }
            ui.runOnIdle { session.discover() }
            ui.waitUntil(8_000) { firstPageInFlight.isCompleted }
            ui.runOnIdle { session.open(ArchiveRow(base.knownProgramme)) }
            ui.waitUntil(8_000) { session.state.value.programmeImport?.complete == false }
            awaitContent()
            // The programme action has no confirmation form, even while ordinary
            // discovery is in flight. The next request must be the selected programme.
            ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("programme-fetch"))
            ui.onNodeWithTag("programme-fetch").performClick()
            finishFirstPage.complete(Unit)
            ui.waitUntil(12_000) { secondBatch.isCompleted }
            ui.onNodeWithTag("archive-screen").performScrollToIndex(0)
            ui.onNodeWithTag("archive-import-progress").assertDoesNotExist()
            ui.onNodeWithText("Zatrzymaj").assertDoesNotExist()
            ui.waitUntil(8_000) { session.state.value.programmeImport?.complete == true }
            ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("archive-programme-index-details"))
            ui.onNodeWithTag("programme-fetch").assertDoesNotExist()
            ui.onNodeWithTag("archive-programme-index-details").performClick()
            ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("programme-fetch"))
            ui.onNodeWithTag("programme-fetch").assertIsEnabled()
            ui.runOnIdle {
                assertEquals(listOf("global:1", "selected:1", "selected:2", "selected:3", "global:2"), events.take(5))
                assertEquals(6, selectedPages)
                assertEquals(10, globalPages)
                session.pauseNetworkWork()
            }
            callsAtPause.complete(Unit)
            ui.runOnIdle {
                assertEquals(10, globalPages)
                assertEquals(null, session.state.value.work)
                session.discover()
            }
            ui.waitUntil(12_000) { session.state.value.work == null && globalPages == 20 }
            ui.runOnIdle { assertEquals(26, events.size) }
        } finally { ui.runOnIdle { session.viewModelScope.cancel() } }
    }

    @Test
    fun failedSelectionKeepsItsReceiptAndStoppingARetryLeavesGlobalWorkRunning() {
        val base = Fixture()
        val globalStarted = List(3) { CompletableDeferred<Unit>() }
        val globalRelease = List(3) { CompletableDeferred<Unit>() }
        val retryStarted = CompletableDeferred<Unit>()
        val retryCancelled = CompletableDeferred<Unit>()
        var global = 0
        var selected = 0
        val data = object : ArchiveBrowserData by base {
            override suspend fun programmeImport(programme: ArchiveRow) =
                ProgrammeImportInfo(Fixture.PROGRAMME_LINK, base.status().copy(
                    committedPages = 0,
                    failure = SourceFailure.INVALID_METADATA.takeIf { selected > 0 },
                ), 0)
            override suspend fun refresh(restart: Boolean): IndexStatus {
                val page = global++
                globalStarted[page].complete(Unit)
                globalRelease[page].await()
                return base.status().copy(checkpoint = if (page < 2) "next" else null)
            }
            override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
                if (++selected == 1) return ArchiveImport(base.status().copy(failure = SourceFailure.INVALID_METADATA), null)
                retryStarted.complete(Unit)
                try { awaitCancellation() } finally { retryCancelled.complete(Unit) }
            }
        }
        val session = ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(session) } }
            ui.runOnIdle { session.discover() }
            ui.waitUntil(8_000) { globalStarted[0].isCompleted }
            ui.runOnIdle { session.open(ArchiveRow(base.knownProgramme)) }
            fun fetch() {
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("programme-fetch"))
                ui.onNodeWithTag("programme-fetch").assertIsEnabled().performClick()
            }
            ui.waitUntil(8_000) { session.state.value.programmeImport?.complete == false }
            awaitContent()
            fetch()
            globalRelease[0].complete(Unit)
            ui.waitUntil(8_000) { globalStarted[1].isCompleted }
            ui.onNodeWithTag("archive-screen").performScrollToIndex(0)
            ui.onNodeWithTag("archive-import-progress").assertDoesNotExist()
            ui.onNodeWithText("Zatrzymaj").assertDoesNotExist()
            show("Nie udało się odczytać wszystkich stron. Zapisane odcinki nadal są dostępne.")
            fetch()
            globalRelease[1].complete(Unit)
            ui.waitUntil(8_000) { retryStarted.isCompleted }
            clickText("Zatrzymaj")
            ui.waitUntil(8_000) { retryCancelled.isCompleted && globalStarted[2].isCompleted }
            ui.runOnIdle { assertEquals(ArchiveWork.DISCOVERY, session.state.value.work) }
            ui.onNodeWithTag("archive-screen").performScrollToIndex(0)
            ui.onNodeWithTag("archive-import-progress").assertDoesNotExist()
            ui.onNodeWithText("Zatrzymaj").assertDoesNotExist()
            globalRelease[2].complete(Unit)
            ui.waitUntil(8_000) { session.state.value.work == null }
            ui.runOnIdle { assertEquals(3, global); assertEquals(2, selected) }
        } finally { ui.runOnIdle { session.viewModelScope.cancel() } }
    }

    @Test
    fun rotationAfterACommittedDirectoryBeforeResponseDoesNotPrepareOrRequestItAgain() {
        val base=Fixture()
        val committed=CompletableDeferred<Unit>()
        val received=CompletableDeferred<Unit>()
        var prepared=0
        var currentTicket=0
        val data=object : ArchiveBrowserData by base {
            override suspend fun prepareDirectories(gapsOnly: Boolean) { prepared++ }
            override suspend fun refreshDirectory(newAttempt: Boolean): DirectoryObservation {
                assertTrue(!newAttempt)
                if (++currentTicket == 1) {
                    committed.complete(Unit)
                    awaitCancellation()
                }
                received.complete(Unit)
                return DirectoryObservation(base.status(),0,2,3,0,0)
            }
        }
        val browser=ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(browser) } }
            ui.runOnIdle { browser.armStartup(true); browser.foregroundStarted() }
            ui.waitUntil(8_000) { committed.isCompleted }
            ui.runOnIdle { browser.foregroundStopped(recreating=true); browser.foregroundStarted() }
            ui.waitUntil(8_000) { received.isCompleted && browser.state.value.startup == null }
            assertEquals(1,prepared)
            assertEquals(2,currentTicket)
        } finally { ui.runOnIdle { browser.viewModelScope.cancel() } }
    }

    @Test
    fun fastDirectoryRetrySignalsEpisodeHandoffEvenWithoutAnIntermediateComposeFrame() {
        val base = Fixture()
        val recovered = CompletableDeferred<Unit>()
        var episodePending = false
        val data = object : ArchiveBrowserData by base {
            override suspend fun refreshDirectory(newAttempt: Boolean) =
                DirectoryObservation(base.status(), 0, 1, 1, 0, 1)
            override suspend fun prepareEpisodeGaps() { episodePending = true }
            override suspend fun hasEpisodeWork() = episodePending
            override suspend fun refreshEpisodes(): IndexStatus {
                episodePending = false
                recovered.complete(Unit)
                return base.status()
            }
        }
        val browser = ArchiveBrowserModel(data)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(browser) } }
            ui.runOnIdle { browser.armStartup(true); browser.foregroundStarted() }
            ui.waitUntil(8_000) {
                val state = browser.state.value
                state.startup == null && state.contentReady && state.startupRecovery &&
                    !state.episodeHandoffPending && state.work == null
            }
            assertTrue(!recovered.isCompleted)
            ui.runOnIdle { browser.discover() } // Fixture commits both short directory operations without suspension.
            ui.waitUntil(8_000) { recovered.isCompleted }
        } finally { ui.runOnIdle { browser.viewModelScope.cancel() } }
    }

    @Test
    fun startupBudgetCancelsAnUnresponsiveDirectoryAndShowsLocalFallback() {
        val base=Fixture()
        val sourceStarted=CompletableDeferred<Unit>()
        val sourceCancelled=CompletableDeferred<Unit>()
        val data=object : ArchiveBrowserData by base {
            override suspend fun refreshDirectory(newAttempt: Boolean): DirectoryObservation {
                sourceStarted.complete(Unit)
                try { awaitCancellation() } finally { sourceCancelled.complete(Unit) }
            }
        }
        val browser=ArchiveBrowserModel(data,startupBudgetMillis=500)
        try {
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(browser) } }
            ui.runOnIdle { browser.armStartup(true); browser.foregroundStarted() }
            ui.waitUntil(8_000) { sourceStarted.isCompleted && sourceCancelled.isCompleted && browser.state.value.startup == null }
            assertTrue(browser.state.value.startupRecovery)
            ui.onNodeWithTag("archive-tab-home").assertIsDisplayed()
        } finally { ui.runOnIdle { browser.viewModelScope.cancel() } }
    }

    @Test
    fun offlineRefreshShowsCachedRowsAndCanBeRetried() {
        launch()
        ui.runOnIdle { model.discover() } // exercise the old recovery flow, not a manual Home start button
        ui.waitUntil(8_000) { model.state.value.work == null && !model.state.value.loading }
        ui.onNodeWithText("Brak połączenia. Zapisane wyniki nadal są dostępne.").assertDoesNotExist()
        awaitContent()
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("row:third"))
        ui.onNodeWithTag("row:third").assertIsDisplayed()
        ui.onNodeWithTag("archive-settings").performClick()
        clickText("Wyświetl")
        show("Brak połączenia. Zapisane wyniki nadal są dostępne.")
        clickText("Spróbuj ponownie")
        show("Katalog częściowy. Nie wszystkie audycje są ujęte w zapisanym katalogu.")
        ui.onAllNodesWithText("Brak połączenia. Zapisane wyniki nadal są dostępne.").assertCountEquals(0)
        ui.runOnIdle { assertEquals(2, fixture.refreshCalls) }
    }

    @Test
    fun returningToATabRetainsItsDeepScrollAcrossDelayedCatalogueReads() {
        launch()
        ui.onNodeWithTag("archive-tab-catalogue").performClick()
        clickRow("fourth")
        awaitContent()
        val list = ui.onNodeWithTag("archive-screen")
        val anchorTag = "row:filler5"
        val anchor = ui.onNodeWithTag(anchorTag)
        fun scrollPosition() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
        val initial = scrollPosition()
        list.performScrollToNode(hasTestTag(anchorTag))
        val previous = scrollPosition()
        val top = anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertTrue("Fixture must scroll to a deep programme before navigation", previous > initial + 5f)
        ui.onNodeWithTag("archive-tab-home").performClick()
        awaitContent()
        val gate = CompletableDeferred<Unit>()
        try {
            ui.runOnIdle { fixture.fourthRowsGate = gate }
            ui.onNodeWithTag("archive-tab-catalogue").performClick()
            ui.onNodeWithTag("archive-loading-pane").assertIsDisplayed()
            ui.onNodeWithTag("archive-screen").assertDoesNotExist()
            gate.complete(Unit)
            awaitContent()
            assertTrue("Expected saved deep offset=$previous; actual=${scrollPosition()}", abs(previous - scrollPosition()) < .5f)
            assertEquals("The same programme must retain its measured grid position",
                top, anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 2f)
        } finally { gate.complete(Unit) }
    }

    @Test
    fun homeFavouritesUpdateWithoutRereadingTheProgrammeCatalogue() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "prp10-shelf-${UUID.randomUUID()}.db"
        val store = PersonalLibraries.get(context, name)
        try {
            launch(store)
            ui.waitUntil(8_000) { model.state.value.homeLibraryReady }
            fun assertSingleCatalogueLoad() = ui.runOnIdle {
                assertEquals("Home reads catalogue status once", 1, fixture.statusCalls)
                // Programme-first Home must neither scan episodes nor reload the archive for a Room update.
                assertEquals(mapOf(EntryKind.STATION to 1, EntryKind.PROGRAMME to 1), fixture.globalRowReads)
            }
            val programmes = ui.runOnIdle {
                val shelves = model.state.value.shelves
                assertTrue(shelves.favourites.isEmpty())
                assertTrue(shelves.programmes.isNotEmpty())
                shelves.programmes
            }
            assertSingleCatalogueLoad()
            runBlocking { store.toggleFavourite(fixture.knownProgramme) }
            ui.waitUntil(8_000) { model.state.value.shelves.favourites.any { it.id == fixture.knownProgramme.id } }
            assertSingleCatalogueLoad()
            assertEquals(programmes, ui.runOnIdle { model.state.value.shelves.programmes })
        } finally {
            ui.runOnIdle { model.viewModelScope.cancel() }
            runBlocking { PersonalLibraries.takeForTest(name)?.close() }
            context.deleteDatabase(name)
        }
    }

    @Test
    fun homeKeepsItsVisibleStableRowWhileRoomShelvesArriveAfterTabReturnAndSavedStateRestore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "prp10-anchor-${UUID.randomUUID()}.db"
        val store = PersonalLibraries.get(context, name)
        fixture = Fixture().apply { seedExtraStations() }
        val gate = CompletableDeferred<Unit>()
        var slowRead = false
        model = ArchiveBrowserModel(fixture, library = store, beforeHomeLibraryRead = { if (slowRead) gate.await() })
        val restored = StateRestorationTester(ui)
        try {
            runBlocking { store.toggleFavourite(fixture.knownProgramme) }
            restored.setContent { PRPlusTheme { ArchiveBrowserScreen(model) } }
            ui.waitUntil(8_000) { model.state.value.homeLibraryReady && model.state.value.shelves.favourites.isNotEmpty() }
            val target = "row:additional-13"
            ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag(target))
            val anchor = ui.onNodeWithTag(target).assertIsDisplayed()
            val before = anchor.fetchSemanticsNode().boundsInRoot.top
            ui.onNodeWithTag("archive-tab-catalogue").performClick()
            ui.runOnIdle { slowRead = true }
            ui.onNodeWithTag("archive-tab-home").performClick()
            awaitContent()
            assertTrue("Local catalogue remains available while Room is blocked", !model.state.value.homeLibraryReady)
            anchor.assertIsDisplayed()
            restored.emulateSavedInstanceStateRestore()
            awaitContent()
            anchor.assertIsDisplayed()
            gate.complete(Unit)
            ui.waitUntil(8_000) { model.state.value.homeLibraryReady && model.state.value.shelves.favourites.isNotEmpty() }
            anchor.assertIsDisplayed()
            val after = anchor.fetchSemanticsNode().boundsInRoot.top
            assertTrue("Visible row should stay within one pixel: before=$before after=$after", abs(before - after) <= 1f)
        } finally {
            gate.complete(Unit)
            ui.runOnIdle { model.viewModelScope.cancel() }
            runBlocking { PersonalLibraries.takeForTest(name)?.close() }
            context.deleteDatabase(name)
        }
    }

    @Test
    fun delayedOptionalShelfRestoresItsOwnAnchorWhenNoOneScrolls() = optionalShelfReturn(accessibleScroll = false)

    @Test
    fun accessibleScrollOwnsTheViewportInsteadOfALateHomeShelfRestore() = optionalShelfReturn(accessibleScroll = true)

    private fun optionalShelfReturn(accessibleScroll: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "prp10-optional-shelf-${UUID.randomUUID()}.db"
        val store = PersonalLibraries.get(context, name)
        fixture = Fixture().apply { seedExtraStations() }
        val gate = CompletableDeferred<Unit>()
        var slowRead = false
        model = ArchiveBrowserModel(fixture, library = store, beforeHomeLibraryRead = { if (slowRead) gate.await() })
        try {
            runBlocking { store.toggleFavourite(fixture.knownProgramme) }
            ui.setContent { PRPlusTheme { ArchiveBrowserScreen(model) } }
            ui.waitUntil(8_000) { model.state.value.homeLibraryReady && model.state.value.shelves.favourites.isNotEmpty() }
            val list = ui.onNodeWithTag("archive-screen")
            val shelf = ui.onNodeWithTag("shelf:favourites")
            val indexOf = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
            val index = indexOf("home-favourites")
            assertTrue("Synthetic favourites slot must exist", index >= 0)
            list.performScrollToIndex(index)
            val expected = shelf.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
            ui.onNodeWithTag("archive-tab-catalogue").performClick()
            ui.runOnIdle { slowRead = true }
            ui.onNodeWithTag("archive-tab-home").performClick()
            awaitContent()
            assertTrue(!model.state.value.homeLibraryReady)
            shelf.assertDoesNotExist()

            fun position() = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
            if (accessibleScroll) {
                val beforeScroll = position()
                list.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                    assertTrue("Accessibility scroll command accepted", scroll(0f, 800f))
                }
                ui.waitUntil(8_000) { position() >= beforeScroll + 1f }
            }
            gate.complete(Unit)
            ui.waitUntil(8_000) { model.state.value.homeLibraryReady && model.state.value.shelves.favourites.isNotEmpty() }
            if (accessibleScroll) {
                shelf.assertIsNotDisplayed()
                assertTrue("The catalogue scroll must remain after a late shelf insert", position() > index + 1f)
            } else {
                shelf.assertIsDisplayed()
                assertTrue("Uncontested optional anchor should restore to the same pixel",
                    abs(expected - shelf.fetchSemanticsNode().boundsInRoot.top) <= 1f)
            }
        } finally {
            gate.complete(Unit)
            ui.runOnIdle { model.viewModelScope.cancel() }
            runBlocking { PersonalLibraries.takeForTest(name)?.close() }
            context.deleteDatabase(name)
        }
    }

    @Test
    fun pageOffsetsStayBoundedAcrossManyPoppedProgrammesAndKeepRecentPages() = runBlocking {
        withContext(Dispatchers.Main) {
            val saved = SavedStateHandle()
            val source = Fixture()
            val browser = ArchiveBrowserModel(source, saved = saved)
            val programmes = (0 until 84).map { n ->
                ArchiveRow(Programme(ArchiveId(source.namespace, "paging-$n"), source.knownProgramme.station, "Programme $n"))
            }
            try {
                for (row in programmes) {
                    browser.open(row)
                    browser.state.first { it.contentReady && it.route.id == row.key.id.sourceKey }
                    browser.loadMore()
                    browser.state.first { it.contentReady && it.offset == 24 }
                    browser.back()
                }
                val ledger = requireNotNull(saved.get<Bundle>(ArchivePageOffsets.STORAGE_KEY))
                assertEquals(ArchivePageOffsets.LIMIT, ledger.getStringArrayList(ArchivePageOffsets.ORDER)?.size)
                assertTrue(saved.keys().none { it.startsWith("offset:") })
                browser.open(programmes.first())
                assertEquals(0, browser.state.first { it.contentReady }.offset)
                browser.back()
                browser.open(programmes.last())
                assertEquals(24, browser.state.first { it.contentReady }.offset)
            } finally { browser.viewModelScope.cancel() }
        }
    }

    private class Fixture : ArchiveBrowserData {
        override val namespace = PublicRadioArchive.NAMESPACE
        private val source = PublicRadioArchive()
        private val third = Station(id("third"), "Trójka")
        private val fourth = Station(id("fourth"), "Czwórka")
        val knownProgramme get() = programme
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
        var fourthRowsGate: CompletableDeferred<Unit>? = null
        var statusCalls = 0
        val globalRowReads = mutableMapOf<EntryKind, Int>()

        override suspend fun status(): IndexStatus {
            statusCalls++
            return IndexStatus(
            namespace, IndexCoverage.PARTIAL,
            ArchiveCounts(
                indexed.count { it is Station }.toLong(),
                indexed.count { it is Programme }.toLong(),
                indexed.count { it is Episode }.toLong(),
            ),
                2, null, null, null, failure, null, lastObservedAt = Instant.parse("2026-01-02T02:10:00Z"),
            )
        }

        fun seedExtraStations() {
            indexed += (1..23).map { n -> Station(id("additional-%02d".format(n)), "Antena testowa %02d".format(n)) }
        }

        override suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow> {
            if (kind == EntryKind.EPISODE && parent?.id?.sourceKey?.startsWith("paging-") == true) {
                return (offset until minOf(offset + limit, 30)).map {
                    ArchiveRow(Episode(id("${parent.id.sourceKey}-$it"), parent.id, "Episode $it"))
                }
            }
            if (parent == null) globalRowReads[kind] = globalRowReads.getOrDefault(kind, 0) + 1
            if (kind == EntryKind.PROGRAMME && parent?.id == fourth.id) fourthRowsGate?.await()
            return indexed.filter {
                it.key.kind == kind && when (it) {
                    is Programme -> parent == null || it.station == parent.id
                    is Episode -> parent == null || it.programme == parent.id
                    else -> true
                }
            }.let { rows ->
                if (kind == EntryKind.EPISODE) rows.sortedByDescending { (it as Episode).broadcastTime?.local }
                else rows.sortedBy { it.title }
            }.drop(offset).take(limit).map(::decorate)
        }

        override suspend fun row(key: EntryKey): ArchiveRow? = indexed.firstOrNull { it.key == key }?.let(::decorate)

        override suspend fun search(query: String, limit: Int): List<ArchiveRow> {
            val match = PolishSearch.prefixMatch(query)?.split(' ') ?: return emptyList()
            return indexed.filter { entry ->
                val words = PolishSearch.document(entry.title, (entry as? Programme)?.presenters.orEmpty().joinToString(" ")).split(' ')
                val at = (entry as? Episode)?.broadcastTime?.local?.toLocalDate()
                val dates = at?.let(PolishSearch::broadcastTerms).orEmpty().split(' ')
                entry is Programme && match.all { term ->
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
