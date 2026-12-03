package pl.prplus.archive.catalog

import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime

@JvmInline
value class ArchiveNamespace(val value: String) {
    init {
        require(value.isNotBlank() && value.length <= 128 && value.none(Char::isISOControl))
    }
}

/** IDs are opaque and exact. Titles, station names and URL aliases are not identifiers. */
data class ArchiveId(val namespace: ArchiveNamespace, val sourceKey: String) {
    init {
        require(sourceKey.isNotBlank() && sourceKey.length <= 256 && sourceKey.none(Char::isISOControl))
    }
}

internal const val MAX_DESCRIPTION_LENGTH = 4096

enum class EntryKind { STATION, PROGRAMME, EPISODE }

data class EntryKey(val kind: EntryKind, val id: ArchiveId)

sealed interface ArchiveEntry {
    val id: ArchiveId
    val title: String
    val provenance: ArchiveProvenance?

    val key: EntryKey
        get() = EntryKey(
            when (this) {
                is Station -> EntryKind.STATION
                is Programme -> EntryKind.PROGRAMME
                is Episode -> EntryKind.EPISODE
            },
            id,
        )
}

/** Opaque publisher identifiers, not executable/request URLs. */
data class ArchiveProvenance(val catalogueRef: String?, val artworkRef: String? = null)

data class Station(
    override val id: ArchiveId,
    override val title: String,
    override val provenance: ArchiveProvenance? = null,
) : ArchiveEntry

data class Programme(
    override val id: ArchiveId,
    val station: ArchiveId,
    override val title: String,
    val presenters: List<String> = emptyList(),
    override val provenance: ArchiveProvenance? = null,
    val description: String? = null,
) : ArchiveEntry

sealed interface BroadcastTime {
    val local: LocalDateTime

    /** Upstream supplied a wall time but did not establish an offset. */
    data class Local(override val local: LocalDateTime) : BroadcastTime

    data class WithOffset(val time: OffsetDateTime) : BroadcastTime {
        override val local: LocalDateTime get() = time.toLocalDateTime()
    }
}

/** Stable grouping does not replace the individual segment's episode ID. */
data class BroadcastPart(val group: ArchiveId, val number: Int) {
    init {
        require(number > 0)
    }
}

sealed interface ArchiveMedia {
    data object Unknown : ArchiveMedia
    data class Unavailable(val reason: Unavailability) : ArchiveMedia

    /** A source may resolve this opaque locator; storing it does not prove playback. */
    data class Reference(val locator: String) : ArchiveMedia
}

enum class Unavailability { NOT_PUBLISHED, WITHDRAWN, NOT_AUTHORIZED, UNSUPPORTED_LOCATOR, AMBIGUOUS_RECORDINGS }

data class Episode(
    override val id: ArchiveId,
    val programme: ArchiveId,
    override val title: String,
    val presenters: List<String> = emptyList(),
    val broadcastTime: BroadcastTime? = null,
    val durationSeconds: Long? = null,
    val part: BroadcastPart? = null,
    val media: ArchiveMedia = ArchiveMedia.Unknown,
    override val provenance: ArchiveProvenance? = null,
    val description: String? = null,
) : ArchiveEntry

data class ArchiveCounts(val stations: Long, val programmes: Long, val episodes: Long) {
    init {
        require(stations >= 0 && programmes >= 0 && episodes >= 0)
    }

    val isEmpty: Boolean get() = stations == 0L && programmes == 0L && episodes == 0L
}

enum class IndexCoverage { UNINDEXED, PARTIAL, COMPLETE }

enum class SourceFailure {
    OFFLINE, TIMEOUT, RATE_LIMITED, TEMPORARILY_UNAVAILABLE, NOT_AUTHORIZED,
    INVALID_METADATA, REVISION_CHANGED, COVERAGE_MISMATCH, CURSOR_CYCLE,
}

data class IndexStatus(
    val namespace: ArchiveNamespace,
    val coverage: IndexCoverage,
    val counts: ArchiveCounts,
    val committedPages: Long,
    val checkpoint: String?,
    val lastCompleteRevision: String?,
    val lastCompleteAt: Instant?,
    val failure: SourceFailure?,
    val retryNotBefore: Instant?,
    val skippedListings: Long = 0,
    val lastObservedAt: Instant? = null,
    val inventory: PublicInventory? = null,
)

/** Counts of observed metadata, never a claim about playback or the complete historical archive. */
data class PublicInventory(
    val directories: Int, val programmes: Int, val touched: Int, val completed: Int,
    val gaps: Int, val references: Int, val pending: Int, val unsupported: Int,
    val missing: Int, val reportedArticles: Int?, val expectedPages: Int, val observedPages: Int,
    val legacyPages: Int = 0,
    val supplementalPending: Int = 0,
)
