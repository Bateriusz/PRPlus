package pl.prplus.archive.playback

import android.content.ComponentName
import android.content.Intent
import androidx.annotation.OptIn
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.MainActivity
import pl.prplus.archive.R
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveReply
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArchiveRequest
import pl.prplus.archive.catalog.ArchiveSource
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.RefreshMode
import pl.prplus.archive.catalog.Station
import pl.prplus.archive.library.ListeningProgress
import pl.prplus.archive.library.PersonalLibraries
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class PersonalLibraryPlaybackUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val station = Station(id("trojka-fixture"), "Testowa Trójka")
    private val programme = Programme(id("strefa-dread-fixture"), station.id, "Testowa Strefa Dread")
    private val media = ArchiveMedia.Reference("mp3:${LoopbackMp3.ID}")
    private val first = Episode(id("3492551"), programme.id, "Dread: odcinek 3492551", media = media)
    private val second = Episode(id("3494553"), programme.id, "Dread: odcinek 3494553", media = media)

    @Test fun sameFileEpisodesResumeIndependentlyAcrossRealServiceAndRoomRestart() = fixture { server, db ->
        val libraryName = libraryNameForTest(db)
        var savedFirst = 0L
        val firstServiceDestroyed = CountDownLatch(1)
        LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(server.source, db, firstServiceDestroyed::countDown)
        ActivityScenario.launch(MainActivity::class.java).use {
            openProgramme()
            click(context.getString(R.string.library_add_favourite))
            awaitText(context.getString(R.string.library_remove_favourite))
            clickRow(first.id.sourceKey)
            val library = PersonalLibraries.get(context, libraryName)
            assertTrue("Browsing is not listening", runBlocking { library.history(30, 0).isEmpty() })
            controller { control ->
                play()
                eventually { onMain { control.isPlaying && control.isCurrentMediaItemSeekable && control.currentPosition > 300 } }
                onMain { control.seekTo(5_000) }
                eventually { onMain { control.isPlaying && control.currentPosition >= 5_500 } }

                // Switch while the first is playing: save the old identity and position before reset.
                back()
                back()
                clickRow(second.id.sourceKey)
                play()
                eventually {
                    onMain { control.currentMediaItem?.mediaId == second.id.sourceKey && control.isPlaying && control.currentPosition >= 900 }
                }
                assertTrue("Same MP3 is not the same episode history", onMain { control.currentPosition < 4_000 })
                onMain { control.pause() }
                eventually { onMain { !control.isPlaying } }
                savedFirst = checkNotNull(runBlocking { library.history(first.id) }).positionMs
                eventually { runBlocking { (library.history(second.id)?.positionMs ?: 0L) >= 900 } }
                val savedSecond = checkNotNull(runBlocking { library.history(second.id) }).positionMs
                assertTrue(savedFirst >= 5_500)
                assertTrue(savedSecond in 800L..3_999L)
                compose.onNodeWithText(context.getString(R.string.player_stop)).performClick()
            }
        }
        assertTrue(firstServiceDestroyed.await(8, TimeUnit.SECONDS))
        closePersonal(libraryName)

        val secondServiceDestroyed = CountDownLatch(1)
        LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(server.source, db, secondServiceDestroyed::countDown)
        ActivityScenario.launch(MainActivity::class.java).use {
            click(context.getString(R.string.library_favourites))
            personalCard(programme.id)
            back()
            click(context.getString(R.string.library_history))
            personalCard(second.id)
            personalCard(first.id)
            val openLabel = context.getString(R.string.library_open)
            compose.onNode(hasText(openLabel) and hasAnyAncestor(hasTestTag(personalTag(first.id)))).performClick()

            controller { control ->
                play()
                eventually {
                    onMain {
                        control.currentMediaItem?.mediaId == first.id.sourceKey && control.isPlaying &&
                            control.currentPosition >= savedFirst - 250
                    }
                }
                onMain { control.pause() }
                eventually { onMain { !control.isPlaying } }
                back()
                back()
                click(context.getString(R.string.library_clear_history))
                compose.onNodeWithText(context.getString(R.string.library_clear_confirm)).performClick()
                awaitText(context.getString(R.string.library_empty_history))
                onMain { control.stop() }
                eventually { onMain { control.currentMediaItem == null } }
                val reopened = PersonalLibraries.get(context, libraryName)
                assertNull("Old paused/stop snapshots may not recreate cleared history", runBlocking { reopened.history(first.id) })
                assertNull(runBlocking { reopened.history(second.id) })
                assertTrue(runBlocking { reopened.favourite(programme.id) })
            }
        }
        assertTrue(secondServiceDestroyed.await(8, TimeUnit.SECONDS))
    }

    @Test fun savedPositionOnSequentialStreamRestartsVisiblyWithoutNonzeroRange() = fixture { server, db ->
        server.mode = LoopbackMp3.Mode.NO_RANGE
        val library = PersonalLibraries.get(context, libraryNameForTest(db))
        val previous = library.startListening(first.id, first.title)
        library.record(previous, ListeningProgress(7_000, 14_000, false))
        library.endListening(previous)
        assertEquals(7_000L, runBlocking { library.history(first.id) }?.positionMs)
        ActivityScenario.launch(MainActivity::class.java).use {
            openProgramme()
            clickRow(first.id.sourceKey)
            controller { control ->
                play()
                awaitText(context.getString(R.string.library_restart_no_seek))
                eventually { onMain { control.isPlaying && control.currentPosition >= 350 } }
                assertFalse(onMain { control.isCurrentMediaItemSeekable })
                assertTrue(onMain { control.currentPosition < 4_000 })
                assertEquals(listOf(0L), server.requests.map { it.second })
                compose.onNodeWithText(context.getString(R.string.player_stop)).performClick()
            }
        }
    }

    @Test fun clearDuringPreparationRevokesSavedSeekAndPlainExplicitPlayCanStartAgain() = fixture { server, db ->
        val gate = CountDownLatch(1)
        server.firstResponseGate = gate
        val library = PersonalLibraries.get(context, libraryNameForTest(db))
        val prior = library.startListening(first.id, first.title)
        library.record(prior, ListeningProgress(7_000, 14_000, false))
        library.endListening(prior)
        assertEquals(7_000L, runBlocking { library.history(first.id) }?.positionMs)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openProgramme()
                clickRow(first.id.sourceKey)
                controller { control ->
                    play()
                    eventually { server.requests.map { it.second } == listOf(0L) }
                    repeat(4) { back() } // Player -> episode -> programme -> station -> home
                    click(context.getString(R.string.library_history))
                    personalCard(first.id)
                    click(context.getString(R.string.library_clear_history))
                    compose.onNodeWithText(context.getString(R.string.library_clear_confirm)).performClick()
                    awaitText(context.getString(R.string.library_empty_history))
                    gate.countDown()

                    eventually { onMain { control.isPlaying && control.currentPosition >= 350 } }
                    assertTrue("Cleared progress cannot be restored by a delayed READY", onMain { control.currentPosition < 4_000 })
                    assertEquals(listOf(0L), server.requests.map { it.second })
                    compose.onNodeWithTag("archive-mini-toggle").performClick()
                    eventually { onMain { !control.isPlaying } }
                    assertNull(runBlocking { library.history(first.id) })
                    compose.waitUntil(5_000) {
                        compose.onAllNodes(hasTestTag("archive-mini-toggle") and hasText(context.getString(R.string.archive_play)))
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("archive-mini-toggle").performClick()
                    eventually {
                        val now = runBlocking { library.history(first.id) }
                        now != null && now.positionMs in 350L..3_999L
                    }
                    assertEquals(listOf(0L), server.requests.map { it.second })
                    onMain { control.stop() }
                }
            }
        } finally { gate.countDown() }
    }

    @Test fun playAcceptedBeforeCatalogueLookupCannotOutliveHistoryErasure() = fixture { server, db ->
        val enteredCatalogue = CountDownLatch(1)
        val releaseCatalogue = CompletableDeferred<Unit>()
        LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(
            server.source, db,
            beforeCatalogueLookup = { key ->
                assertEquals(first.id, key)
                enteredCatalogue.countDown()
                releaseCatalogue.await()
            },
        )
        val library = PersonalLibraries.get(context, libraryNameForTest(db))
        val previous = library.startListening(first.id, first.title)
        library.record(previous, ListeningProgress(7_000, 14_000, false))
        library.endListening(previous)
        assertEquals(7_000L, runBlocking { library.history(first.id) }?.positionMs)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openProgramme()
                clickRow(first.id.sourceKey)
                controller { control ->
                    play()
                    assertTrue("PLAY reached its pre-catalogue barrier", enteredCatalogue.await(5, TimeUnit.SECONDS))
                    assertTrue(server.requests.isEmpty())
                    repeat(4) { back() }
                    click(context.getString(R.string.library_history))
                    personalCard(first.id)
                    click(context.getString(R.string.library_clear_history))
                    compose.onNodeWithText(context.getString(R.string.library_clear_confirm)).performClick()
                    awaitText(context.getString(R.string.library_empty_history))
                    releaseCatalogue.complete(Unit)

                    eventually { onMain { control.isPlaying && control.currentPosition >= 1_000 } }
                    assertTrue(onMain { control.currentPosition < 4_000 })
                    assertEquals(listOf(0L), server.requests.map { it.second })
                    onMain { control.pause() }
                    eventually { onMain { !control.isPlaying } }
                    onMain { control.stop() }
                    eventually { onMain { control.currentMediaItem == null } }
                    assertNull("The pre-clear PLAY cannot mint a recording after the barrier", runBlocking { library.history(first.id) })
                }
            }
        } finally { releaseCatalogue.complete(Unit) }
    }

    @Test fun unreadablePersonalFileDoesNotHideCatalogueOrBlockAudio() = fixture { server, db ->
        server.mode = LoopbackMp3.Mode.NO_RANGE
        val broken = context.getDatabasePath(libraryNameForTest(db))
        assertTrue(broken.mkdir())
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                click(context.getString(R.string.library_favourites))
                awaitText(context.getString(R.string.library_read_error))
                compose.onNodeWithText(context.getString(R.string.library_empty_favourites)).assertDoesNotExist()
                back()
                openProgramme()
                awaitText(context.getString(R.string.library_read_error))
                clickRow(first.id.sourceKey)
                awaitText(context.getString(R.string.library_read_error))
                controller { control ->
                    play()
                    eventually { onMain { control.isPlaying && control.currentPosition > 300 } }
                    assertEquals(listOf(0L), server.requests.map { it.second })
                    onMain { control.stop() }
                }
            }
        } finally { broken.delete() }
    }

    @Test fun catalogueLossLeavesPersonalRowsVisibleAndRemovable() = fixture { _, db ->
        val library = PersonalLibraries.get(context, libraryNameForTest(db))
        runBlocking { library.toggleFavourite(programme) }
        val previous = library.startListening(first.id, first.title)
        library.record(previous, ListeningProgress(14_000, 14_000, true))
        library.endListening(previous)
        assertTrue(context.deleteDatabase(db))
        ActivityScenario.launch(MainActivity::class.java).use {
            click(context.getString(R.string.library_favourites))
            personalCard(programme.id)
            awaitText(context.getString(R.string.library_favourite_unavailable))
            click(context.getString(R.string.library_remove_favourite))
            awaitText(context.getString(R.string.library_empty_favourites))
            back()
            click(context.getString(R.string.library_history))
            personalCard(first.id)
            awaitText(context.getString(R.string.library_episode_unavailable))
            awaitText(context.getString(R.string.library_completed))
            click(context.getString(R.string.library_remove_history_entry))
            awaitText(context.getString(R.string.library_empty_history))
        }
    }

    private fun fixture(block: (LoopbackMp3, String) -> Unit) {
        val db = "prp7-archive-${UUID.randomUUID()}.db"
        LoopbackMp3().use { server ->
            seed(db)
            LocalPlaybackFixture.configuration = LocalPlaybackFixture.Configuration(server.source, db)
            try {
                block(server, db)
            } finally {
                onMain { context.stopService(Intent(context, ArchivePlaybackService::class.java)) }
                instrumentation.waitForIdleSync()
                LocalPlaybackFixture.configuration = null
                val libraryName = libraryNameForTest(db)
                closePersonal(libraryName)
                context.deleteDatabase(libraryName)
                context.deleteDatabase(db)
            }
        }
    }

    private fun closePersonal(name: String) {
        runBlocking { PersonalLibraries.takeForTest(name)?.close() }
    }

    private fun controller(block: (MediaController) -> Unit) {
        val token = SessionToken(context, ComponentName(context, ArchivePlaybackService::class.java))
        val control = onMain { MediaController.Builder(context, token).buildAsync() }.get(8, TimeUnit.SECONDS)
        try { block(control) } finally { onMain { control.release() } }
    }

    private fun seed(db: String) {
        assertEquals(PublicRadioArchive.resolveMp3(first), PublicRadioArchive.resolveMp3(second))
        val source = object : ArchiveSource {
            override val namespace = PublicRadioArchive.NAMESPACE
            override suspend fun fetch(request: ArchiveRequest): ArchiveReply =
                ArchiveReply.Page("dread-distinct-ids-shared-fixture", listOf(station, programme, first, second), null)
        }
        ArchiveRepository(context, db).use { repository ->
            runBlocking { assertEquals(2L, repository.synchronize(source, RefreshMode.OBSERVATIONAL).counts.episodes) }
        }
    }

    private fun openProgramme() { clickRow(station.id.sourceKey); clickRow(programme.id.sourceKey) }
    private fun back() = compose.onNodeWithText(context.getString(R.string.archive_back)).performClick()
    private fun id(value: String) = ArchiveId(PublicRadioArchive.NAMESPACE, value)
    private fun personalTag(id: ArchiveId) = "personal:${id.namespace.value}:${id.sourceKey}"
    private fun personalCard(id: ArchiveId) {
        scrollTo(hasTestTag(personalTag(id)))
        compose.onNodeWithTag(personalTag(id)).assertIsDisplayed()
    }

    private fun clickRow(id: String) {
        scrollTo(hasTestTag("row:$id"))
        compose.onNodeWithTag("row:$id").performClick()
    }

    private fun click(label: String) {
        scrollTo(hasText(label))
        compose.onNodeWithText(label).performClick()
    }

    private fun scrollTo(match: SemanticsMatcher) {
        compose.waitUntil(8_000) {
            try {
                compose.onNodeWithTag("archive-screen").performScrollToNode(match)
                true
            } catch (_: AssertionError) {
                false // Room/catalogue queries may not yet have delivered the row.
            }
        }
    }

    private fun awaitText(label: String) {
        compose.waitUntil(8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun play() {
        val action = hasTestTag("playback-entry") and isEnabled()
        scrollTo(hasTestTag("playback-entry"))
        compose.waitUntil(5_000) { compose.onAllNodes(action).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(action).performClick()
    }
}
