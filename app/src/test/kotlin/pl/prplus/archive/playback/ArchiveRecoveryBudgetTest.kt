package pl.prplus.archive.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveRecoveryBudgetTest {
    @Test fun boundedBackoffAndNoResetOnTinyProgress() {
        val budget = ArchiveRecoveryBudget()
        assertEquals(500L, budget.nextDelayMs(0, null, 0))
        budget.recordProgress(1, 1_000)
        assertEquals(1_250L, budget.nextDelayMs(1_000, null, 250))
        assertEquals(2_000L, budget.nextDelayMs(3_000, null, 0))
        assertEquals(4_000L, budget.nextDelayMs(6_000, null, 0))
        assertNull(budget.nextDelayMs(10_000, null, 0))
        assertEquals(4, budget.attempts)
    }

    @Test fun sustainedProgressRearmsIndependentFailure() {
        val budget = ArchiveRecoveryBudget()
        assertEquals(500L, budget.nextDelayMs(0, null, 0))
        budget.recordProgress(64 * 1024, 1_000)
        assertEquals(1, budget.attempts)
        budget.recordProgress(1, 5_000)
        assertEquals(0, budget.attempts)
        assertEquals(500L, budget.nextDelayMs(6_000, null, 0))
    }

    @Test fun retryAfterParsingIsBoundedAndAcceptsHttpDates() {
        assertEquals(2_000L, retryAfterDelayMs("2", 0L))
        assertEquals(61_000L, retryAfterDelayMs("9999999999999999999999", 0L))
        assertEquals(5_000L, retryAfterDelayMs("Thu, 01 Jan 1970 00:00:05 GMT", 0L))
        assertEquals(0L, retryAfterDelayMs("Thu, 01 Jan 1970 00:00:05 GMT", 6_000L))
        assertNull(retryAfterDelayMs("invalid", 0L))
    }

    @Test fun retryAfterAndElapsedBudget() {
        val budget = ArchiveRecoveryBudget()
        assertEquals(5_000L, budget.nextDelayMs(0, 5_000L, 0))
        assertNull(budget.nextDelayMs(55_000, 6_000L, 0))
        assertFalse(budget.mayAttempt(60_000))
        budget.suspendFor(10_000)
        assertTrue(budget.mayAttempt(60_000))
    }
}
