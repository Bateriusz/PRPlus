package pl.prplus.archive.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.prplus.archive.R

class ArchiveLandingContentTest {
    @Test
    fun launcherCopyRepresentsAnUnconfiguredSourceRatherThanAnEmptyIndex() {
        assertEquals(R.string.archive_title, ArchiveLandingContent.title)
        assertEquals(R.string.archive_unconfigured_title, ArchiveLandingContent.status)
        assertEquals(R.string.archive_unconfigured_detail, ArchiveLandingContent.details)
        assertEquals(R.string.unofficial_notice, ArchiveLandingContent.attribution)
    }
}
