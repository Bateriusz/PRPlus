package pl.prplus.archive.catalog

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.IOException
import java.time.Clock
import java.time.Instant

/**
 * Local metadata archive. Synchronization happens only when a caller explicitly
 * supplies a source; reads always work from SQLite with no source connection.
 */
class ArchiveRepository(
    context: Context,
    databaseName: String? = "archive.db",
    private val clock: Clock = Clock.systemUTC(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val fetchTimeoutMillis: Long = 15_000,
) : Closeable {
    private val database = ArchiveDatabase(context, databaseName)

    init {
        require(fetchTimeoutMillis in 1..60_000)
    }

    suspend fun status(namespace: ArchiveNamespace): IndexStatus =
        withContext(io) { database.status(namespace) }

    suspend fun search(query: String, limit: Int = 50): List<ArchiveEntry> =
        withContext(io) {
            require(limit in 1..100)
            PolishSearch.prefixMatch(query)?.let { database.search(it, limit) }.orEmpty()
        }

    suspend fun searchProgrammes(namespace: ArchiveNamespace, query: String, limit: Int = 50): List<ArchiveEntry> =
        withContext(io) {
            require(limit in 1..100)
            PolishSearch.prefixMatch(query)?.let { database.searchProgrammes(it, namespace, limit) }.orEmpty()
        }

    internal suspend fun observationStatus(namespace: ArchiveNamespace, scope: String): IndexStatus =
        withContext(io) { database.status(namespace, scope) }

    internal suspend fun programmeImportPath(programme: ArchiveId): String? =
        withContext(io) { database.programmeImportPath(programme) }

    internal suspend fun publicProgrammePath(id: ArchiveId): String? = withContext(io) { database.publicProgrammePath(id) }

    internal suspend fun programmeEpisodeCount(programme: ArchiveId): Long =
        withContext(io) { database.programmeEpisodeCount(programme) }

    /** Only bounded, admitted canonical static paths leave UI metadata here. */
    internal suspend fun sharedProgrammeArtwork(namespace: ArchiveNamespace, references: List<String?>): Set<String> =
        withContext(io) {
            require(references.size <= 500)
            database.sharedProgrammeArtwork(namespace, references.mapNotNull(PublicArtwork::identity).toSet())
        }

    suspend fun entry(key: EntryKey): ArchiveEntry? = withContext(io) { database.entry(key) }

    suspend fun entries(
        namespace: ArchiveNamespace,
        kind: EntryKind,
        parent: EntryKey? = null,
        limit: Int = 100,
        offset: Int = 0,
    ): List<ArchiveEntry> = withContext(io) {
        require(limit in 1..500 && offset >= 0)
        if (parent != null) {
            require(parent.id.namespace == namespace)
            require(kind == EntryKind.PROGRAMME && parent.kind == EntryKind.STATION ||
                kind == EntryKind.EPISODE && parent.kind == EntryKind.PROGRAMME)
        }
        database.entries(namespace, kind, parent, limit, offset)
    }

    /**
     * Runs a bounded number of pages. Calling again resumes an interrupted attempt
     * of the same mode; a failed source is never contacted in the background.
     */
    suspend fun synchronize(
        source: ArchiveSource,
        mode: RefreshMode = RefreshMode.FULL,
        restart: Boolean = false,
        maxPages: Int = 40,
    ): IndexStatus = withContext(io) {
        require(maxPages in 1..1_000)
        val coroutine = currentCoroutineContext()
        coroutine.ensureActive()
        val namespace = source.namespace
        val scoped = source as? ScopedObservation
        val checkpoint = scoped?.checkpointScope
        require(checkpoint == null || mode == RefreshMode.OBSERVATIONAL)
        val attemptAt = now()
        var expected = database.begin(namespace, mode, restart, attemptAt, checkpoint)
        if (expected.retryAt?.isAfter(attemptAt) == true) {
            return@withContext database.status(namespace, checkpoint).copy(
                failure = expected.failure, retryNotBefore = expected.retryAt,
            )
        }
        if (expected.failure?.terminal == true) return@withContext database.status(namespace, checkpoint)

        repeat(maxPages) {
            coroutine.ensureActive()
            val request = ArchiveRequest(
                expected.cursor,
                expected.completeRevision.takeIf { expected.mode == RefreshMode.INCREMENTAL },
            )
            val response = try {
                withTimeoutOrNull(fetchTimeoutMillis) { source.fetch(request) }
                    ?: ArchiveReply.Rejected(SourceFailure.TIMEOUT)
            } catch (_: IOException) {
                ArchiveReply.Rejected(SourceFailure.TEMPORARILY_UNAVAILABLE)
            }
            coroutine.ensureActive()
            when (response) {
                is ArchiveReply.Rejected -> {
                    val delayed = (source as? PlannedObservation)?.ticket?.takeIf {
                        response.failure in setOf(SourceFailure.TIMEOUT, SourceFailure.TEMPORARILY_UNAVAILABLE)
                    }?.let { PublicPageReceipt(it,gap=response.failure) }
                    database.reject(expected, response.failure, retryDeadline(response), delayed, now())
                    return@withContext database.status(namespace, checkpoint)
                }
                is ArchiveReply.Page -> {
                    expected = try {
                        validate(response, expected)
                        database.apply(expected, response, now(), scoped?.programmeRoute, (source as? PlannedObservation)?.receipt, coroutine::ensureActive)
                            ?: return@withContext database.status(namespace, checkpoint)
                    } catch (invalid: InvalidPage) {
                        val planned = source as? PlannedObservation
                        if (planned != null && invalid.failure == SourceFailure.INVALID_METADATA) {
                            // Validation or a constraint rejected this page after its body parsed.
                            // apply() has rolled back all entries. Quarantine the ticket atomically
                            // instead of repeating the same bad content or blocking other programmes.
                            database.apply(expected, ArchiveReply.Page(response.revision, emptyList(), null, skippedListing=true),
                                now(), null, PublicPageReceipt(planned.ticket,gap=invalid.failure), coroutine::ensureActive)
                            return@withContext database.status(namespace, checkpoint).copy(failure=invalid.failure)
                        }
                        database.reject(expected, invalid.failure)
                        return@withContext database.status(namespace, checkpoint)
                    }
                    if (expected.mode == null) return@withContext database.status(namespace, checkpoint)
                }
            }
        }
        database.status(namespace, checkpoint)
    }

    internal suspend fun <T> publicIndex(block: ArchiveDatabase.() -> T): T =
        withContext(io) { database.block() }

    override fun close() = database.close()

    private fun now(): Instant = Instant.ofEpochMilli(clock.millis())

    private fun retryDeadline(response: ArchiveReply.Rejected): Instant? {
        if (response.failure.terminal) return null
        val minimum = when (response.failure) {
            SourceFailure.RATE_LIMITED -> now().plusSeconds(30)
            SourceFailure.TIMEOUT, SourceFailure.TEMPORARILY_UNAVAILABLE -> now().plusSeconds(5)
            else -> null
        }
        val supplied = response.retryNotBefore
            ?.takeIf { it <= Instant.ofEpochMilli(Long.MAX_VALUE) }
        return listOfNotNull(minimum, supplied).maxOrNull()
    }
}

private val SourceFailure.terminal: Boolean
    get() = when (this) {
        SourceFailure.NOT_AUTHORIZED, SourceFailure.INVALID_METADATA, SourceFailure.REVISION_CHANGED,
        SourceFailure.COVERAGE_MISMATCH, SourceFailure.CURSOR_CYCLE -> true
        else -> false
    }

private fun validate(page: ArchiveReply.Page, state: SyncState) {
    fun validText(text: String, limit: Int) =
        text.isNotBlank() && text.length <= limit && text.none(Char::isISOControl)

    fun validReference(ref: String): Boolean =
        validText(ref, 512) && "://" !in ref && '?' !in ref && '#' !in ref

    fun validPresenters(presenters: List<String>): Boolean =
        presenters.size <= 20 && presenters.all { validText(it, 256) }

    val namespace = state.namespace
    val pageShape = validText(page.revision, 256) &&
        (page.nextCursor?.let { validText(it, 1024) } ?: true) &&
        (if (state.mode == RefreshMode.OBSERVATIONAL) page.finalTotals == null
        else (page.nextCursor == null) == (page.finalTotals != null)) &&
        (!page.skippedListing || state.mode == RefreshMode.OBSERVATIONAL && page.entries.isEmpty()) &&
        page.entries.size <= 1_000 && page.removals.size <= 1_000 &&
        (state.mode == RefreshMode.INCREMENTAL || page.removals.isEmpty()) &&
        page.removals.all { it.id.namespace == namespace }
    if (!pageShape) throw InvalidPage(SourceFailure.INVALID_METADATA)

    for (entry in page.entries) {
        val refs = listOfNotNull(entry.provenance?.catalogueRef, entry.provenance?.artworkRef)
        val metadata = when (entry) {
            is Station -> true
            is Programme -> entry.station.namespace == namespace && validPresenters(entry.presenters) &&
                (entry.description?.let { validText(it, MAX_DESCRIPTION_LENGTH) } ?: true)
            is Episode -> entry.programme.namespace == namespace && validPresenters(entry.presenters) &&
                (entry.description?.let { validText(it, MAX_DESCRIPTION_LENGTH) } ?: true) &&
                (entry.durationSeconds?.let { it >= 0 } ?: true) &&
                (entry.part?.group?.namespace?.let { it == namespace } ?: true) &&
                ((entry.media as? ArchiveMedia.Reference)?.locator?.let(::validReference) ?: true)
        }
        if (entry.id.namespace != namespace || !validText(entry.title, 1024) ||
            entry.provenance != null && refs.isEmpty() || !refs.all(::validReference) || !metadata
        ) throw InvalidPage(SourceFailure.INVALID_METADATA)
    }
}
