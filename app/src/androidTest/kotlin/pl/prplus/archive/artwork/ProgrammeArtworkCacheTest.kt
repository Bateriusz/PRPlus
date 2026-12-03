package pl.prplus.archive.artwork

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.PublicStationLogos
import pl.prplus.archive.ui.ProgrammeArtworkCache

@RunWith(AndroidJUnit4::class)
class ProgrammeArtworkCacheTest {
    @Test fun decodedMemoryBudgetEvictsByAllocationAndPeekNeverStartsIO() = runBlocking {
        val first = "pr-art:/00000000-0000-4000-8000-000000000001.png"
        val second = "pr-art:/00000000-0000-4000-8000-000000000002.png"
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        var requests = 0
        val cache = ProgrammeArtworkCache(memoryBytes = bitmap.allocationByteCount) { requests++; bitmap }
        assertNull(cache.peek(first))
        assertSame(bitmap, cache.load(first))
        assertSame(bitmap, cache.peek(first))
        assertSame(bitmap, cache.load(second))
        assertNull(cache.peek(first))
        assertSame(bitmap, cache.peek(second))
        assertEquals(2, requests)
    }

    @Test fun composedStationBrandDoesNotReplaceRawProgrammeImageWithSameUrl() = runBlocking {
        val station = requireNotNull(PublicStationLogos.reference(ArchiveId(PublicRadioArchive.NAMESPACE, "trojka")))
        val alias = requireNotNull(PublicArtwork.reference(requireNotNull(PublicStationLogos.url(station))))
        val composed = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val raw = Bitmap.createBitmap(10, 5, Bitmap.Config.ARGB_8888)
        var stationCalls = 0
        var rawCalls = 0
        val cache = ProgrammeArtworkCache(stationFetch = {
            assertEquals("trojka", it)
            stationCalls++
            composed
        }) { rawCalls++; raw }
        assertSame(composed, cache.load(station))
        assertSame(raw, cache.load(alias))
        assertSame(composed, cache.load(station))
        assertSame(raw, cache.load(alias))
        assertEquals(1, stationCalls)
        assertEquals(1, rawCalls)
    }

    @Test fun failingStationResolverStillUsesAndCachesTheOriginalLogo() = runBlocking {
        val station = requireNotNull(PublicStationLogos.reference(ArchiveId(PublicRadioArchive.NAMESPACE, "czworka")))
        val raw = Bitmap.createBitmap(10, 5, Bitmap.Config.ARGB_8888)
        var stationCalls = 0
        var rawCalls = 0
        val cache = ProgrammeArtworkCache(stationFetch = {
            stationCalls++
            throw IllegalArgumentException("Unrecognized SVG")
        }) {
            assertEquals(PublicStationLogos.url(station), it)
            rawCalls++
            raw
        }
        assertSame(raw, cache.load(station))
        assertSame(raw, cache.load(station))
        assertEquals(1, stationCalls)
        assertEquals(1, rawCalls)
    }

    @Test fun slowStationDoesNotBlockProgrammeHitsMissesOrCoalescing() = runBlocking {
        val station = requireNotNull(PublicStationLogos.reference(ArchiveId(PublicRadioArchive.NAMESPACE, "trojka")))
        val stationUrl = requireNotNull(PublicStationLogos.url(station))
        val hot = "pr-art:/00000000-0000-4000-8000-000000000001.png"
        val cold = "pr-art:/00000000-0000-4000-8000-000000000002.png"
        val coldUrl = requireNotNull(PublicArtwork.url(cold))
        val stationStarted = CompletableDeferred<Unit>()
        val releaseStation = CompletableDeferred<Unit>()
        val coldStarted = CompletableDeferred<Unit>()
        val releaseCold = CompletableDeferred<Unit>()
        val calls = mutableListOf<String>()
        val cache = ProgrammeArtworkCache { url ->
            calls += url
            when (url) {
                stationUrl -> {
                    stationStarted.complete(Unit)
                    releaseStation.await()
                }
                coldUrl -> {
                    coldStarted.complete(Unit)
                    releaseCold.await()
                }
            }
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        }
        withTimeout(5_000) {
            val cached = requireNotNull(cache.load(hot))
            val logo = async { cache.load(station) }
            stationStarted.await()
            // The programme lane is also busy; a hot hit must bypass both lanes.
            val first = async { cache.load(cold) }
            coldStarted.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { cache.load(cold) }
            assertSame(cached, cache.load(hot))
            releaseCold.complete(Unit)
            assertSame(requireNotNull(first.await()), second.await())
            // Even if the active station consumer leaves, a waiting surface can retry.
            val alias = requireNotNull(PublicArtwork.reference(stationUrl))
            val otherSurface = async(start = CoroutineStart.UNDISPATCHED) { cache.load(alias) }
            logo.cancelAndJoin()
            releaseStation.complete(Unit)
            assertSame(requireNotNull(otherSurface.await()), cache.load(station))
            assertSame(cached, cache.load(hot))
            assertEquals(listOf(PublicArtwork.url(hot), stationUrl, coldUrl, stationUrl), calls)
        }
    }
}
