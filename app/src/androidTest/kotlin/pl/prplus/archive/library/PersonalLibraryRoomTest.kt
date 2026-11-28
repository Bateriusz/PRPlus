package pl.prplus.archive.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicRadioArchive
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PersonalLibraryRoomTest {
    @Test fun sameMp3EpisodesAndSourceNamespacesStayDistinctAcrossRoomReopen() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "room-reopen-${UUID.randomUUID()}.db"
        val source = PublicRadioArchive.NAMESPACE
        val programme = Programme(ArchiveId(source, "dread"), ArchiveId(source, "trojka"), "Strefa Dread")
        val samePublicLocator = ArchiveMedia.Reference("mp3:f14f2800-ec58-4223-bae0-dab39be57ac2")
        val first = Episode(ArchiveId(source, "3492551"), programme.id, "Dread 1", media = samePublicLocator)
        val second = Episode(ArchiveId(source, "3494553"), programme.id, "Dread 2", media = samePublicLocator)
        assertEquals(PublicRadioArchive.resolveMp3(first), PublicRadioArchive.resolveMp3(second))
        val another = programme.copy(id = ArchiveId(ArchiveNamespace("other-fixture"), "dread"))
        try {
            val library = PersonalLibraries.openFile(context, name)
            try {
                library.toggleFavourite(programme)
                library.toggleFavourite(another)
                val a = library.startListening(first.id, first.title)
                library.record(a, ListeningProgress(4_000, 14_000, false))
                library.endListening(a)
                val b = library.startListening(second.id, second.title)
                library.record(b, ListeningProgress(13_900, 14_000, true))
                library.endListening(b)
            } finally { library.close() }

            val reopened = PersonalLibraries.openFile(context, name)
            try {
                assertEquals(2, reopened.favourites(20, 0).size)
                assertTrue(reopened.favourite(programme.id))
                assertTrue(reopened.favourite(another.id))
                assertEquals(4_000L, reopened.history(first.id)?.positionMs)
                assertEquals(13_900L, reopened.history(second.id)?.positionMs)
                assertEquals(true, reopened.history(second.id)?.completed)
                reopened.removeHistory(first.id)
                assertNull(reopened.history(first.id))
                assertEquals(listOf(second.id), reopened.history(20, 0).map { it.archiveId() })
                reopened.removeFavourite(programme.id)
                assertFalse(reopened.favourite(programme.id))
                assertTrue(reopened.favourite(another.id))
                reopened.clearFavourites()
                assertTrue(reopened.favourites(20, 0).isEmpty())
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun erasureInvalidatesStaleSavesButNewExplicitListeningCanBeRecorded() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "room-erasure-${UUID.randomUUID()}.db"
        val library = PersonalLibraries.openFile(context, name)
        val a = ArchiveId(PublicRadioArchive.NAMESPACE, "3492551")
        val b = ArchiveId(PublicRadioArchive.NAMESPACE, "3494553")
        val mark = ListeningProgress(2_400, 14_000, false)
        try {
            val playing = library.startListening(a, "Stara sesja")
            library.record(playing, mark)
            assertEquals(2_400L, library.history(a)?.positionMs)
            library.removeHistory(b) // deleting an unrelated ID must not suppress A
            library.record(playing, mark.copy(positionMs = 2_800))
            assertEquals(2_800L, library.history(a)?.positionMs)
            val provisional = library.reserveListening(a)
            library.record(provisional, mark.copy(positionMs = 4_000))
            assertEquals(2_800L, library.history(a)?.positionMs)
            val prepared = library.reserveListening(a)
            assertEquals(2_800L, library.bindListening(prepared, "Przygotowanie w tle", restore = true)?.positionMs)
            library.clearHistory()
            var sought = false
            prepared.whileValid { sought = true }
            assertFalse("Preparation before erase must not restore even before Track exists", sought)
            assertNull(library.bindListening(provisional, "Przyjęte przed czyszczeniem", restore = true))
            assertTrue(provisional.revoked)
            val afterErase = library.reserveListening(a)
            assertNull(library.bindListening(afterErase, "Wybrano po czyszczeniu", restore = true))
            library.cancelReservation(afterErase)
            library.record(playing, mark.copy(positionMs = 5_000))
            library.endListening(playing)
            assertNull(library.history(a))
            val fresh = library.startListening(a, "Nowa sesja")
            library.record(fresh, mark)
            assertEquals(2_400L, library.history(a)?.positionMs)
            library.removeHistory(a)
            library.record(fresh, mark.copy(positionMs = 6_000))
            assertNull(library.history(a))
        } finally { library.close(); context.deleteDatabase(name) }
    }
}
