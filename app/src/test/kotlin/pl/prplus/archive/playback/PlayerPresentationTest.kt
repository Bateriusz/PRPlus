package pl.prplus.archive.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerPresentationTest {
    @Test fun progressUsesOnlyFiniteKnownDurationAndBoundsAuthoritativePosition() {
        assertNull(ArchivePlayerState(positionMs = 300L).progressFraction())
        assertNull(ArchivePlayerState(positionMs = 300L, durationMs = 0L).progressFraction())
        assertEquals(0f, ArchivePlayerState(positionMs = -8L, durationMs = 100L).progressFraction())
        assertEquals(.45f, ArchivePlayerState(positionMs = 45L, durationMs = 100L).progressFraction())
        assertEquals(1f, ArchivePlayerState(positionMs = Long.MAX_VALUE, durationMs = 100L).progressFraction())
    }
}
