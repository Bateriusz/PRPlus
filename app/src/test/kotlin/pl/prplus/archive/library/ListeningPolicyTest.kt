package pl.prplus.archive.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningPolicyTest {
    @Test fun completedShortAndOutOfBoundsPositionsRestartSafely() {
        assertEquals(5_000L, ListeningPolicy.resume(saved(5_000), 14_000, true).seekMs)
        assertNull(ListeningPolicy.resume(saved(800), 14_000, true).seekMs)
        assertNull(ListeningPolicy.resume(saved(7_000, completed = true), 14_000, true).seekMs)
        assertEquals(ResumeNotice.RESTARTED_CHANGED, ListeningPolicy.resume(saved(13_200), 14_000, true).notice)
        assertEquals(ResumeNotice.RESTARTED_CHANGED, ListeningPolicy.resume(saved(17_000), 14_000, true).notice)
        assertEquals(ResumeNotice.RESTARTED_CHANGED, ListeningPolicy.resume(saved(5_000), 50_000, true).notice)
        assertEquals(5_000L, ListeningPolicy.resume(saved(5_000), 14_700, true).seekMs)
        assertTrue(ListeningPolicy.progress(13_500, 14_000, false).completed)
        assertTrue(ListeningPolicy.progress(500, null, true).completed)
        assertFalse(ListeningPolicy.progress(1_000, 14_000, false).completed)
        assertEquals(14_000L, ListeningPolicy.progress(20_000, 14_000, false).positionMs)
    }

    @Test fun unknownDurationAndNonseekableNeverRequestAResumeOffset() {
        for ((duration, seekable) in listOf(14_000L to false, null to true)) {
            val decision = ListeningPolicy.resume(saved(5_000), duration, seekable)
            assertNull(decision.seekMs)
            assertEquals(ResumeNotice.RESTARTED_NO_SEEK, decision.notice)
        }
    }

    @Test fun cadenceThrottlesTicksButAllowsNewPauseAndStopPositions() {
        val cadence = ListeningCadence()
        val p1 = ListeningProgress(1_000, 70_000, false)
        val p2 = p1.copy(positionMs = 1_400)
        assertTrue(cadence.shouldSave(p1, 300, force = false))
        assertFalse(cadence.shouldSave(p2, 1_300, force = false))
        assertTrue(cadence.shouldSave(p2, 1_300, force = true))
        assertFalse(cadence.shouldSave(p2, 1_400, force = true))
        assertFalse(cadence.shouldSave(p2.copy(positionMs = 2_000), 16_299, force = false))
        assertTrue(cadence.shouldSave(p2.copy(positionMs = 2_000), 16_300, force = false))
        assertTrue(cadence.shouldSave(p2.copy(positionMs = 69_000, completed = true), 16_400, force = true))
    }

    private fun saved(position: Long, completed: Boolean = false) =
        ListeningHistory("public-archive", "stable-id", "Próba", position, 14_000, completed, 0)
}
