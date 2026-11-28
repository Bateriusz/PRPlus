package pl.prplus.archive.catalog

import java.time.Instant

enum class RefreshMode { FULL, INCREMENTAL }

/** The root cursor is null. For a delta, revisionAfter is the last complete revision. */
data class ArchiveRequest(val cursor: String?, val revisionAfter: String?)

sealed interface ArchiveReply {
    /**
     * The revision cannot change during traversal. A final page must have exact
     * post-sync totals. A source must establish that contract before integration.
     */
    data class Page(
        val revision: String,
        val entries: List<ArchiveEntry>,
        val nextCursor: String?,
        val finalTotals: ArchiveCounts? = null,
        val removals: Set<EntryKey> = emptySet(),
    ) : ArchiveReply

    data class Rejected(val failure: SourceFailure, val retryNotBefore: Instant? = null) : ArchiveReply
}

/** No live adapter is provided. Implementations must be cancellation-cooperative. */
interface ArchiveSource {
    val namespace: ArchiveNamespace
    suspend fun fetch(request: ArchiveRequest): ArchiveReply
}
