package pl.prplus.archive.catalog

import java.time.Instant

enum class RefreshMode {
    FULL, INCREMENTAL,

    /** A public listing without a consistent snapshot or trustworthy deletion contract. */
    OBSERVATIONAL,
}

/** The root cursor is null. For a delta, revisionAfter is the last complete revision. */
data class ArchiveRequest(val cursor: String?, val revisionAfter: String?)

sealed interface ArchiveReply {
    /**
     * A revision cannot change during traversal. FULL and INCREMENTAL require exact
     * post-sync totals on the final page. OBSERVATIONAL supplies only a parser/plan
     * version; it never claims exact source totals or supplies deletions.
     */
    data class Page(
        val revision: String,
        val entries: List<ArchiveEntry>,
        val nextCursor: String?,
        val finalTotals: ArchiveCounts? = null,
        val removals: Set<EntryKey> = emptySet(),
        val skippedListing: Boolean = false,
        val artwork: ProgrammeArtwork? = null,
    ) : ArchiveReply

    data class Rejected(val failure: SourceFailure, val retryNotBefore: Instant? = null) : ArchiveReply
}

/** Implementations must be cancellation-cooperative. */
interface ArchiveSource {
    val namespace: ArchiveNamespace
    suspend fun fetch(request: ArchiveRequest): ArchiveReply
}


// A named public observation must not replace the ordinary directory checkpoint.
internal interface ScopedObservation : ArchiveSource {
    val checkpointScope: String
    val programmeRoute: ProgrammeRouteAdmission? get() = null
}

internal data class ProgrammeRouteAdmission(val programme: ArchiveId, val confirmedPath: String)
