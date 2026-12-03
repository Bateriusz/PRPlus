package pl.prplus.archive

import android.content.Intent
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.PublicCatalogueRejection
import pl.prplus.archive.catalog.PublicCatalogueTransport
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationDirectory
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PlaybackFixtureOwner
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class StartupCatalogueUiTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val stations = listOf("chopin", "czworka", "dzieci", "dwojka", "jedynka", "pr24", "trojka")
        .map { PublicStationDirectory(it, "Antena ${it.uppercase()}") }
    private fun root(id: String) = "/$id/audycje"
    private fun programme(id: String) = "${root(id)}/programme,7"

    @Test fun actualLauncherShowsLiveDirectoryCountsThenAutomaticallyIndexesBreadthFirst() {
        val firstDirectory = CompletableDeferred<Unit>()
        val showProgress = CompletableDeferred<Unit>()
        val holdEpisodes = CompletableDeferred<Unit>()
        val calls = CopyOnWriteArrayList<String>()
        val source = fixture { path ->
            calls += path
            when (path) {
                stations.first().path -> firstDirectory.await()
                stations[1].path -> showProgress.await()
                programme(stations.first().id) -> holdEpisodes.await()
            }
            markup(path)
        }
        withActivityFixture(source) { db, audio ->
            ActivityScenario.launch<MainActivity>(launcher()).use {
                awaitText("Indeksowanie publicznego katalogu")
                awaitText("Zaindeksowane anteny: 0")
                ui.waitUntil(8_000) { calls.size == 1 }
                assertEquals(stations.first().path, calls.single())
                firstDirectory.complete(Unit)
                awaitText("Zaindeksowane anteny: 1")
                awaitText("Zaindeksowane audycje: 1")
                ui.onNodeWithTag("archive-startup").assertIsDisplayed()
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed().assertIsSelected()
                assertTrue(calls.all { request -> request in stations.map { it.path } })
                saveUiScreenshot("startup-directory-index")
                showProgress.complete(Unit)
                ui.waitUntil(8_000) { calls.size >= 8 }
                assertEquals(stations.map { it.path }.toSet(), calls.take(7).toSet())
                ui.onNodeWithTag("archive-startup").assertDoesNotExist()
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed()
                ui.onNodeWithText("Indeksuj publiczny katalog").assertDoesNotExist()
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("shelf:programmes"))
                ui.onNodeWithTag("tile:chopin:7").assertIsDisplayed()
                ArchiveRepository(context, db).use { repository ->
                    assertEquals(0L, runBlocking { source.catalogueStatus(repository).counts.episodes })
                }
                ui.onNodeWithTag("archive-catalogue-progress").assertDoesNotExist()
                ui.onNodeWithTag("archive-recover-index").assertDoesNotExist()
                saveUiScreenshot("startup-home-episode-index")
                openCatalogueStatus()
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("archive-catalogue-progress"))
                ui.onNodeWithTag("archive-catalogue-progress").assertIsDisplayed()
                assertEquals(8, calls.size)
                ui.onNodeWithTag("archive-back").performClick()
                ui.onNodeWithTag("archive-back").performClick()
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed()
                ui.onNodeWithTag("archive-catalogue-progress").assertDoesNotExist()

                // Home and search respond even while the first episode request is held.
                ui.onNodeWithTag("archive-search").performClick()
                ui.onNodeWithTag("archive-query").performTextInput("Program trojka")
                ui.onNodeWithTag("archive-query").performImeAction()
                ui.waitUntil(8_000) { ui.onAllNodesWithTag("row:trojka:7").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithTag("row:trojka:7").assertIsDisplayed()
                assertTrue("Neither startup phase requests audio", audio.requests.isEmpty())
                holdEpisodes.complete(Unit)

                ArchiveRepository(context, db).use { repository ->
                    // Wait for the final response to commit, not just request dispatch.
                    ui.waitUntil(10_000) {
                        calls.size >= 21 && runBlocking { source.catalogueStatus(repository).checkpoint == null }
                    }
                    val trace = calls.toList()
                    assertEquals(21, trace.size)
                    assertEquals(stations.map { it.path }.toSet(), trace.subList(0, 7).toSet())
                    assertEquals(stations.map { programme(it.id) }.toSet(), trace.subList(7, 14).toSet())
                    assertEquals(stations.map { "${programme(it.id)}?page=2" }.toSet(), trace.subList(14, 21).toSet())
                    runBlocking {
                        val programme = ArchiveId(PublicRadioArchive.NAMESPACE, "trojka:7")
                        assertEquals(12L, repository.programmeEpisodeCount(programme))
                        assertTrue(repository.search("Nagranie trojka 12").any { it.id.sourceKey == "trojka:7:12" })
                    }
                }
                assertTrue(audio.requests.isEmpty())
            }
        }
    }

    @Test fun selectingATabDuringStartupSkipsTheWaitAndCancelsTheDirectoryFetch() {
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val source = fixture {
            entered.complete(Unit)
            try { never.await() } finally { cancelled.complete(Unit) }
            error("The tab switch should cancel this fetch")
        }
        withActivityFixture(source) { _, audio ->
            ActivityScenario.launch<MainActivity>(launcher()).use {
                awaitText("Indeksowanie publicznego katalogu")
                ui.waitUntil(8_000) { entered.isCompleted }
                ui.onNodeWithTag("archive-tab-history").performClick()
                ui.waitUntil(8_000) { cancelled.isCompleted }
                ui.onNodeWithTag("archive-startup").assertDoesNotExist()
                ui.onNodeWithTag("archive-tab-history").assertIsDisplayed().assertIsSelected()
                assertTrue(audio.requests.isEmpty())
            }
        }
    }

    @Test fun warmOfflineStartupKeepsDurablePagesAndUsesCacheWithExplicitRecovery() {
        val calls = CopyOnWriteArrayList<String>()
        val offline = AtomicBoolean(false)
        val source = fixture { path ->
            calls += path
            if (offline.get()) throw PublicCatalogueRejection(SourceFailure.OFFLINE)
            markup(path)
        }
        withActivityFixture(source) { db, audio ->
            ArchiveRepository(context, db).use { repo ->
                runBlocking {
                    repeat(7) { source.refreshDirectory(repo, newAttempt = it == 0) }
                    source.refreshEpisodes(repo) // Chopin page one of two.
                }
            }
            calls.clear()
            offline.set(true)
            ActivityScenario.launch<MainActivity>(launcher()).use { activity ->
                ui.waitUntil(8_000) { ui.onAllNodesWithTag("archive-settings").fetchSemanticsNodes().isNotEmpty() }
                assertEquals(listOf(stations.first().path), calls.toList())
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed()
                ui.onNodeWithTag("archive-startup").assertDoesNotExist()
                val error = "Brak połączenia. Zapisane wyniki nadal są dostępne."
                ui.onNodeWithText(error).assertDoesNotExist()
                openCatalogueStatus()
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(error))
                awaitText(error)
                assertTrue(audio.requests.isEmpty())
                activity.recreate()
                awaitText("Stan katalogu")
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed().assertIsSelected()
                assertEquals(1,calls.size)
                offline.set(false)
                ui.onNodeWithTag("archive-screen").performScrollToNode(hasText("Spróbuj ponownie"))
                ui.onNodeWithTag("archive-recover-index").performClick()
                ui.waitUntil(10_000) { calls.contains("${programme("chopin")}?page=2") }
                assertFalse("Durable episode page one should not be reset", programme("chopin") in calls)
            }
        }
    }

    private fun openCatalogueStatus() {
        ui.onNodeWithTag("archive-settings").performClick()
        ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("archive-catalogue-status"))
        ui.onNodeWithTag("archive-catalogue-status").performClick()
        awaitText("Stan katalogu")
    }

    @Test fun previewOnColdShareNeverArmsStartupOrImports() {
        val calls = CopyOnWriteArrayList<String>()
        val source = fixture { path -> calls += path; markup(path) }
        withActivityFixture(source) { _, audio ->
            ActivityScenario.launch<MainActivity>(share()).use { activity ->
                awaitText("Sprawdź link przed dodaniem")
                ui.onNodeWithTag("archive-tab-home").assertIsDisplayed().assertIsSelected()
                ui.onNodeWithTag("archive-tab-history").performClick().assertIsSelected()
                ui.onNodeWithTag("archive-tab-home").performClick()
                awaitText("Sprawdź link przed dodaniem")
                ui.onNodeWithTag("archive-startup").assertDoesNotExist()
                activity.recreate()
                awaitText("Sprawdź link przed dodaniem")
                assertTrue(calls.isEmpty())
                assertTrue(audio.requests.isEmpty())
            }
        }
    }

    @Test fun shareDuringStartupDefersEpisodePhaseAndLeavingCancelsTransport() {
        val calls = CopyOnWriteArrayList<String>()
        val gate = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val source = fixture { path ->
            calls += path
            if (path == stations.first().path) try { gate.await() } finally {
                if (!gate.isCompleted) cancelled.complete(Unit)
            }
            markup(path)
        }
        withActivityFixture(source) { _, audio ->
            ActivityScenario.launch<MainActivity>(launcher()).use { activity ->
                awaitText("Indeksowanie publicznego katalogu")
                ui.waitUntil(8_000) { calls.isNotEmpty() }
                activity.onActivity { it.startActivity(share()) }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                activity.moveToState(Lifecycle.State.CREATED)
                ui.waitUntil(8_000) { cancelled.isCompleted }
                activity.moveToState(Lifecycle.State.RESUMED)
                awaitText("Sprawdź link przed dodaniem")
                assertEquals(listOf(stations.first().path), calls.toList())
                assertTrue(audio.requests.isEmpty())
            }
        }
    }

    @Test fun incomingPreviewWaitsForDirectoryPhaseAndRemainsAnUnconfirmedPreview() {
        val calls = CopyOnWriteArrayList<String>()
        val first = CompletableDeferred<Unit>()
        val source = fixture { path ->
            calls += path
            if (path == stations.first().path) first.await()
            markup(path)
        }
        withActivityFixture(source) { _, audio ->
            ActivityScenario.launch<MainActivity>(launcher()).use { activity ->
                awaitText("Indeksowanie publicznego katalogu")
                ui.waitUntil(8_000) { calls.isNotEmpty() }
                activity.onActivity { it.startActivity(share()) }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                first.complete(Unit)
                awaitText("Sprawdź link przed dodaniem")
                assertEquals(stations.size, calls.size)
                assertEquals(stations.map { it.path }.toSet(), calls.toSet())
                assertTrue(audio.requests.isEmpty())
                ui.onNodeWithTag("archive-back").performClick()
                ui.waitUntil(8_000) { calls.any { it !in stations.map { station -> station.path } } }
            }
        }
    }

    @Test fun cleanOfflineTimeoutDenialAndRetryAfterLeaveUsableHomeWithoutAnotherRequest() {
        for (reason in listOf(SourceFailure.OFFLINE, SourceFailure.TIMEOUT, SourceFailure.NOT_AUTHORIZED,
            SourceFailure.RATE_LIMITED, SourceFailure.TEMPORARILY_UNAVAILABLE)
        ) {
            val calls = CopyOnWriteArrayList<String>()
            val retry = if (reason == SourceFailure.RATE_LIMITED || reason == SourceFailure.TEMPORARILY_UNAVAILABLE)
                java.time.Instant.now().plusSeconds(90) else null
            val source = fixture { path -> calls += path; throw PublicCatalogueRejection(reason, retry) }
            withActivityFixture(source) { _, audio ->
                ActivityScenario.launch<MainActivity>(launcher()).use {
                    ui.waitUntil(8_000) { ui.onAllNodesWithTag("archive-settings").fetchSemanticsNodes().isNotEmpty() }
                    ui.onNodeWithTag("archive-startup").assertDoesNotExist()
                    ui.onNodeWithTag("archive-recover-index").assertDoesNotExist()
                    openCatalogueStatus()
                    ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("archive-recover-index"))
                    ui.onNodeWithTag("archive-recover-index").assertIsDisplayed()
                    assertEquals("Stop the entire source for $reason",listOf(stations.first().path),calls.toList())
                    assertTrue(audio.requests.isEmpty())
                }
            }
        }
    }

    @Test fun retryRecoversIndependentFailedEpisodeEvenWhenAStationDirectoryStaysMalformed() {
        val calls = CopyOnWriteArrayList<String>()
        val episodeRecovered = AtomicBoolean(false)
        val blockedDirectory = stations.first().path
        val failedEpisode = "${programme("dwojka")}?page=2"
        val source = fixture { path ->
            calls += path
            when {
                path == blockedDirectory -> "<html>missing station listing</html>"
                path == failedEpisode && !episodeRecovered.get() -> "<html>missing episode listing</html>"
                else -> markup(path)
            }
        }
        withActivityFixture(source) { db, audio ->
            ActivityScenario.launch<MainActivity>(launcher()).use {
                ArchiveRepository(context, db).use { repo ->
                    ui.waitUntil(10_000) { calls.size == 19 && runBlocking { source.catalogueStatus(repo).checkpoint == null } }
                    assertEquals(2, runBlocking { source.catalogueStatus(repo).inventory?.gaps })
                    ui.onNodeWithTag("archive-recover-index").assertDoesNotExist()
                    openCatalogueStatus()
                    assertEquals("Opening status must not retry automatically", 19, calls.size)
                    episodeRecovered.set(true)
                    ui.onNodeWithTag("archive-screen").performScrollToNode(hasTestTag("archive-recover-index"))
                    ui.onNodeWithTag("archive-recover-index").performClick()
                    val programme = ArchiveId(PublicRadioArchive.NAMESPACE, "dwojka:7")
                    ui.waitUntil(10_000) { runBlocking { repo.programmeEpisodeCount(programme) == 12L } }
                    assertEquals(listOf(blockedDirectory, programme("dwojka"), failedEpisode), calls.drop(19))
                    assertEquals(1, runBlocking { source.catalogueStatus(repo).inventory?.gaps })
                    assertTrue(audio.requests.isEmpty())
                }
            }
        }
    }

    private fun withActivityFixture(source: PublicRadioArchive, test: (String, LoopbackMp3) -> Unit) {
        val db = "startup-catalogue-${UUID.randomUUID()}.db"
        val owner = PlaybackFixtureOwner(context)
        LoopbackMp3().use { audio ->
            owner.install(LocalPlaybackFixture.Configuration(audio.source, db, catalogue = source))
            try { test(db, audio) } finally { owner.closeAndDelete(db) }
        }
    }

    private fun fixture(read: suspend (String) -> String) =
        PublicRadioArchive.withTransport(PublicCatalogueTransport { path, _ -> read(path) }, stations)

    private fun launcher() = Intent(Intent.ACTION_MAIN).setClass(context, MainActivity::class.java)
    private fun share() = Intent(Intent.ACTION_SEND).setClass(context, MainActivity::class.java).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "https://www.polskieradio.pl${programme("trojka")}")

    private fun awaitText(text: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun markup(path: String): String {
        val station = path.split('/')[1]
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val directory = path == root(station)
        val payload = if (directory) """{"station":"$station","data":[{"categoryId":7,"name":"Program $station"}]}""" else {
            val rows = (if (path.endsWith("?page=2")) 11..12 else 1..10).joinToString(",") { n ->
                """{"articleId":$n,"title":"Nagranie $station $n","sounds":["https://static.prsa.pl/${LoopbackMp3.ID}.mp3"]}"""
            }
            """{"antenna":"$station","categoryId":7,"total":12,"showName":"Program $station","showEpisodes":[$rows]}"""
        }
        val links = if (directory) """<a href="${programme(station)}">Program $station</a>""" else ""
        val stream = "0:{\"urlParts\":[$parts]}\n1:$payload\n"
        return "$links<script>self.__next_f.push([1,${JsonPrimitive(stream)}])</script>"
    }
}
