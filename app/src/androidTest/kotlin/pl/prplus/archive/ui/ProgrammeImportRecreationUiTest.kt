package pl.prplus.archive.ui

import android.content.Intent
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.R
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.PublicCatalogueTransport
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationDirectory
import pl.prplus.archive.playback.LocalPlaybackFixture
import pl.prplus.archive.playback.LoopbackMp3
import pl.prplus.archive.playback.PlaybackFixtureOwner
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ProgrammeImportRecreationUiTest {
    @get:Rule val ui = createEmptyComposeRule()

    @Test fun recreationResumesOnlyInterruptedAutomaticImportFromDurablePage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = "programme-rotation-${UUID.randomUUID()}.db"
        val calls = CopyOnWriteArrayList<Int>()
        val returned = CopyOnWriteArrayList<Int>()
        val pageTwoCancelled = CompletableDeferred<Unit>()
        val pageThreeCancelled = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val station = PublicStationDirectory("dwojka", "Dwójka")
        val path = "/dwojka/audycje/glosy-z-przeszlosci,755"
        val link = "https://www.polskieradio.pl$path"
        val source = PublicRadioArchive.withTransport(PublicCatalogueTransport { request, _ ->
            check(request == path || request.startsWith("$path?page="))
            val page = request.substringAfter("?page=", "1").toInt()
            val first = page !in calls
            val concurrent = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, concurrent) }
            calls += page
            try {
                if (first && page == 2) awaitCancellation()
                if (first && page == 3) awaitCancellation()
                returned += page
                listing(request, page)
            } finally {
                active.decrementAndGet()
                if (first && page == 2) pageTwoCancelled.complete(Unit)
                if (first && page == 3) pageThreeCancelled.complete(Unit)
            }
        }, listOf(station))
        val preview = checkNotNull(source.previewLink(link))
        LoopbackMp3().use { audio ->
            val owner = PlaybackFixtureOwner(context)
            owner.install(LocalPlaybackFixture.Configuration(audio.source, db, catalogue = source))
            try {
                ArchiveRepository(context, db).use { repository ->
                    // Commit page one before launching directly into the app, without
                    // launcher startup or the global discovery session.
                    val seed = runBlocking { source.importLink(repository, link, maxPages = 1) }
                    assertEquals(1L, seed.committedPages)
                    assertNotNull(seed.checkpoint)
                    ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { activity ->
                        ui.onNodeWithTag("archive-search").performClick()
                        ui.onNodeWithTag("archive-query").apply {
                            performClick()
                            performTextReplacement("Glosy")
                            performImeAction()
                        }
                        ui.waitUntil(8_000) { ui.onAllNodesWithTag("row:dwojka:755").fetchSemanticsNodes().isNotEmpty() }
                        ui.onNodeWithTag("row:dwojka:755").performClick()
                        ui.waitUntil(8_000) { calls.toList() == listOf(1, 2) }

                        activity.recreate()
                        ui.waitUntil(8_000) { pageTwoCancelled.isCompleted && calls.toList() == listOf(1, 2, 2, 3) }
                        assertEquals(listOf(1, 2), returned.toList())
                        assertEquals(2L, runBlocking { source.importStatus(repository, preview) }.committedPages)
                        assertEquals("No concurrent requests during handoff", 1, peak.get())

                        val stop = context.getString(R.string.archive_stop)
                        ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(stop))
                        ui.onNodeWithText(stop).performClick()
                        ui.waitUntil(8_000) { pageThreeCancelled.isCompleted }
                        activity.recreate()
                        val resume = context.getString(R.string.archive_continue_programme)
                        ui.waitUntil(8_000) {
                            try { ui.onNodeWithTag("archive-screen").performScrollToNode(hasText(resume)); true }
                            catch (_: AssertionError) { false }
                        }
                        assertEquals("Explicit Stop must survive recreation", listOf(1, 2, 2, 3), calls.toList())
                        ui.onNodeWithText(resume).performClick()
                        ui.waitUntil(8_000) { runBlocking { source.importStatus(repository, preview) }.committedPages == 3L }
                        assertEquals(listOf(1, 2, 2, 3, 3), calls.toList())
                        assertEquals(listOf(1, 2, 3), returned.toList())
                        assertEquals(1, peak.get())
                        assertTrue(audio.requests.isEmpty())
                    }
                }
            } finally {
                owner.closeAndDelete(db)
            }
        }
    }

    private fun listing(path: String, page: Int): String {
        val parts = path.split('/').joinToString(",") { JsonPrimitive(it).toString() }
        val first = (page - 1) * 10 + 1
        val records = (first..minOf(first + 9, 21)).joinToString(",") { id ->
            """{"articleId":${10000 + id},"title":"Nagranie $id","sounds":["https://static.prsa.pl/${LoopbackMp3.ID}.mp3"]}"""
        }
        val body = """{"antenna":"dwojka","categoryId":755,"showName":"Głosy z przeszłości","total":21,"showEpisodes":[$records]}"""
        val stream = "0:{\"urlParts\":[$parts]}\n1:$body\n"
        return """<html><script>self.__next_f.push([1,${JsonPrimitive(stream)}])</script></html>"""
    }
}
