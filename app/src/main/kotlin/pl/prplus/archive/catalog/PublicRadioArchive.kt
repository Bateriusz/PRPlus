package pl.prplus.archive.catalog

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.security.MessageDigest
import java.time.Clock

/**
 * Opt-in source for listings published by Polish Radio. Listing totals are useful within
 * one programme, but never prove archive-wide completeness or authorize deletions.
 * Call via [ArchiveRepository.synchronize] with [RefreshMode.OBSERVATIONAL].
 */
class PublicRadioArchive private constructor(
    private val transport: PublicCatalogueTransport,
    private val directories: List<PublicStationDirectory>,
    private val clock: Clock,
) : ArchiveSource {
    constructor() : this(PublicCatalogueHttp(), PUBLIC_DIRECTORIES, Clock.systemUTC())

    override val namespace: ArchiveNamespace get() = NAMESPACE

    private val serial = Mutex()
    private val cached = mutableMapOf<PublicStationDirectory, PublicDirectoryPage>()

    /** Explicit recovery retrieves one bounded pass; launch uses the two bounded stage APIs below. */
    suspend fun refresh(
        repository: ArchiveRepository,
        maxPages: Int = 12,
        restart: Boolean = false,
    ): IndexStatus {
        require(maxPages in 1..40)
        return advance(repository, null, maxPages, restart)
    }

    /** One local transaction, separate from the cancellable network phase. */
    internal suspend fun prepareDirectories(repository: ArchiveRepository, gapsOnly: Boolean = false) =
        repository.publicIndex { prepareDirectories(directories, gapsOnly) }

    /** Measures committed directory progress; the episode queue cannot be selected here. */
    internal suspend fun refreshDirectory(repository: ArchiveRepository, newAttempt: Boolean): DirectoryObservation =
        dispatch.withLock {
            val now = clock.instant()
            val ticket = repository.publicIndex {
                choosePublicWork(directories, null, newAttempt, PublicWorkPartition.DIRECTORIES)
            }
            val before = repository.publicIndex { directoryObservation(directories.size, now) }
            if (ticket == null || before.index.retryNotBefore?.isAfter(now) == true) return@withLock before
            check(ticket.category == 0)
            val work = plannedSource(ticket)
            val result = repository.synchronize(work, RefreshMode.OBSERVATIONAL, restart = true, maxPages = 1)
            val view = repository.publicIndex { directoryObservation(directories.size, clock.instant()) }
            if (result.failure == null || result.failure == SourceFailure.INVALID_METADATA) view
            else view.copy(index = view.index.copy(failure = result.failure, retryNotBefore = result.retryNotBefore))
        }

    internal suspend fun refreshEpisodes(repository: ArchiveRepository): IndexStatus =
        advance(repository, null, 1, false, PublicWorkPartition.EPISODES)

    internal suspend fun prepareEpisodeGaps(repository: ArchiveRepository) =
        repository.publicIndex { prepareEpisodeGaps() }

    internal suspend fun hasEpisodeWork(repository: ArchiveRepository): Boolean =
        repository.publicIndex { hasEpisodeWork() }

    /**
     * Import an exact, user-supplied publisher programme or episode link without
     * a directory membership requirement. Invalid/unsupported links make no requests.
     */
    suspend fun importLink(
        repository: ArchiveRepository,
        url: String,
        maxPages: Int = 12,
        restart: Boolean = false,
    ): IndexStatus {
        require(maxPages in 1..40)
        val link = PublicCatalogueLink.parse(url, directories)
            ?: throw IllegalArgumentException("Not a supported public programme or episode link")
        return if (link.episodePath == null) advance(repository, link, maxPages, restart)
        else dispatch.withLock { repository.synchronize(linkSource(link), RefreshMode.OBSERVATIONAL, restart, maxPages) }
    }

    internal fun previewLink(url: String): PublicCatalogueLink? = PublicCatalogueLink.parse(url, directories)

    internal suspend fun importStatus(repository: ArchiveRepository, link: PublicCatalogueLink): IndexStatus =
        if (link.episodePath == null) programmeStatus(repository, link) else repository.observationStatus(namespace, link.checkpointScope)

    internal suspend fun catalogueStatus(repository: ArchiveRepository): IndexStatus =
        repository.publicIndex { publicStatus(null,clock.instant()) }

    internal suspend fun programmeStatus(repository: ArchiveRepository, link: PublicCatalogueLink): IndexStatus =
        repository.publicIndex { publicStatus(link,clock.instant()) }

    internal suspend fun refreshProgramme(repository: ArchiveRepository, link: PublicCatalogueLink, restart: Boolean): PublicImportReceipt {
        require(link.episodePath == null)
        val state = advance(repository, link, 1, restart)
        val key = EntryKey(EntryKind.PROGRAMME, link.programme.programmeId(link.station))
        return PublicImportReceipt(state, key.takeIf { state.failure == null && repository.entry(it) != null })
    }

    /** Only a unique publisher-emitted same-programme detail link attached to the persisted article. */
    internal suspend fun refreshEpisode(repository: ArchiveRepository, episode: Episode): PublicImportReceipt? {
        val stored = repository.entry(episode.key) as? Episode ?: return null
        val path = stored.provenance?.catalogueRef?.takeIf { it.startsWith('/') } ?: return null
        val link = previewLink("https://www.polskieradio.pl$path") ?: return null
        if (link.episodePath != path || link.programme.programmeId(link.station) != stored.programme) return null
        val source = linkSource(link) { if (it != stored.key) malformedPublicCatalogue() }
        val state = dispatch.withLock { repository.synchronize(source, RefreshMode.OBSERVATIONAL, true, 1) }
        return PublicImportReceipt(state, stored.key.takeIf { state.failure == null })
    }

    private suspend fun advance(
        repository: ArchiveRepository, selected: PublicCatalogueLink?, maxPages: Int, restart: Boolean,
        partition: PublicWorkPartition = PublicWorkPartition.ALL,
    ): IndexStatus = dispatch.withLock {
        val initial = repository.publicIndex { publicStatus(selected,clock.instant()) }
        if (initial.retryNotBefore?.isAfter(clock.instant()) == true) return@withLock initial
        repeat(maxPages) { i ->
            val ticket = repository.publicIndex { choosePublicWork(directories, selected, i == 0 && restart, partition) }
                ?: return@withLock repository.publicIndex { publicStatus(selected,clock.instant()) }
            val work = plannedSource(ticket)
            val result = repository.synchronize(work, RefreshMode.OBSERVATIONAL, restart = true, maxPages = 1)
            val view = repository.publicIndex { publicStatus(selected,clock.instant()) }
            if (result.failure != null && !(result.failure == SourceFailure.INVALID_METADATA &&
                    selected == null && view.inventory?.gaps != 0 && view.checkpoint != null)) {
                return@withLock view.copy(failure=result.failure, retryNotBefore=result.retryNotBefore)
            }
            if (work.receipt?.gap != null && selected != null && ticket.path !=
                repository.publicProgrammePath(selected.programme.programmeId(selected.station))) {
                return@withLock view.copy(failure = work.receipt?.gap)
            }
            if (view.checkpoint == null) return@withLock view
        }
        repository.publicIndex { publicStatus(selected,clock.instant()) }
    }

    private fun plannedSource(unit: PublicTicket): PlannedObservation = object : PlannedObservation {
        override val namespace = NAMESPACE
        override val ticket = unit
        override val checkpointScope = PLANNER_SCOPE
        override var receipt: PublicPageReceipt? = null
        override val programmeRoute = if (ticket.category != 0) ProgrammeRouteAdmission(
            ArchiveId(namespace,"${ticket.station.id}:${ticket.category}"),ticket.path,
        ) else null

        override suspend fun fetch(request: ArchiveRequest): ArchiveReply = try {
            check(request.cursor == null)
            val html = transport.read(ticket.document,clock)
            val station = ticket.station
            val entries = if (ticket.category == 0) {
                val programmes = PublicCatalogueHtml.directory(html,station).programmes
                receipt = PublicPageReceipt(ticket,programmes)
                listOf(station.entry()) + programmes.mapNotNull { it.entry(station) }
            } else {
                val programme = PublicProgrammeLink(ticket.category,ticket.path)
                val listing = PublicCatalogueHtml.episodes(html,station,programme,ticket.page)
                receipt = PublicPageReceipt(ticket,reported = listing.reportedTotal,articles = listing.episodes.map { it.id.sourceKey })
                listOf(station.entry(),checkNotNull(programme.copy(title=listing.showName, artworkRef=listing.artworkRef, description=listing.description).entry(station))) + listing.episodes
            }
            ArchiveReply.Page(CONTRACT_VERSION,entries,null)
        } catch (failure: PublicCatalogueRejection) {
            if (failure.failure in setOf(SourceFailure.INVALID_METADATA,SourceFailure.COVERAGE_MISMATCH,SourceFailure.REVISION_CHANGED)) {
                receipt = PublicPageReceipt(ticket,gap=failure.failure)
                ArchiveReply.Page(CONTRACT_VERSION,emptyList(),null,skippedListing=true)
            } else ArchiveReply.Rejected(failure.failure,failure.retryNotBefore)
        } catch (_: IllegalArgumentException) {
            receipt = PublicPageReceipt(ticket,gap=SourceFailure.INVALID_METADATA)
            ArchiveReply.Page(CONTRACT_VERSION,emptyList(),null,skippedListing=true)
        }
    }

    internal suspend fun importForNavigation(
        repository: ArchiveRepository,
        link: PublicCatalogueLink,
        maxPages: Int,
        restart: Boolean,
    ): PublicImportReceipt {
        require(maxPages in 1..40)
        if (link.episodePath == null) {
            val status = advance(repository, link, maxPages, restart)
            val key = EntryKey(EntryKind.PROGRAMME,link.programme.programmeId(link.station))
            return PublicImportReceipt(status,key.takeIf { status.failure == null && repository.entry(it) != null })
        }
        var observed: EntryKey? = null
        val status = dispatch.withLock { repository.synchronize(linkSource(link) { observed = it }, RefreshMode.OBSERVATIONAL, restart, maxPages) }
        val expected = if (link.episodePath == null) EntryKey(EntryKind.PROGRAMME, link.programme.programmeId(link.station))
        else observed
        val committed = expected?.takeIf { status.failure == null && repository.entry(it) != null }
        return PublicImportReceipt(status, committed)
    }

    internal fun linkSource(
        link: PublicCatalogueLink,
        episodeObserved: (EntryKey) -> Unit = {},
    ): ArchiveSource = object : ScopedObservation {
        override val namespace: ArchiveNamespace get() = NAMESPACE
        override val checkpointScope = link.checkpointScope
        override val programmeRoute = if (link.episodePath == null) {
            ProgrammeRouteAdmission(link.programme.programmeId(link.station), link.programme.path)
        } else null

        override suspend fun fetch(request: ArchiveRequest): ArchiveReply = serial.withLock {
            fetchSafely {
                if (request.revisionAfter != null) malformedPublicCatalogue()
                val base = listOf(link.station.entry())
                if (link.episodePath != null) {
                    if (request.cursor != null) malformedPublicCatalogue()
                    val html = transport.read(link.episodePath, clock)
                    val raw = PublicCatalogueHtml.episodeDetail(html, link)
                    val entry = raw.copy(episode=raw.episode.copy(provenance=raw.episode.provenance?.copy(catalogueRef=link.episodePath)))
                    episodeObserved(entry.episode.key)
                    return@fetchSafely ArchiveReply.Page(
                        CONTRACT_VERSION,
                        base + checkNotNull(link.programme.copy(title = entry.showName, artworkRef = entry.artworkRef).entry(link.station)) + entry.episode,
                        null,
                    )
                }

                val cursor = DirectProgrammeCursor.parse(request.cursor)
                val path = link.programme.path + if (cursor.page == 1) "" else "?page=${cursor.page}"
                val listing = PublicCatalogueHtml.episodes(transport.read(path, clock), link.station, link.programme, cursor.page)
                confirmSameTotal(cursor.reportedTotal, listing.reportedTotal)
                val entries = if (cursor.page == 1) {
                    base + checkNotNull(link.programme.copy(title = listing.showName, artworkRef = listing.artworkRef ?: link.programme.artworkRef, description = listing.description ?: link.programme.description).entry(link.station)) + listing.episodes
                } else listing.episodes
                val next = if (cursor.page * EPISODES_PER_PAGE < listing.reportedTotal) {
                    DirectProgrammeCursor(cursor.page + 1, listing.reportedTotal).encode()
                } else null
                ArchiveReply.Page(CONTRACT_VERSION, entries, next)
            }
        }
    }

    override suspend fun fetch(request: ArchiveRequest): ArchiveReply = serial.withLock {
        fetchSafely {
            if (request.revisionAfter != null) malformedPublicCatalogue()
            when (val cursor = ListingCursor.parse(request.cursor)) {
                is ListingCursor.Directory -> discover(cursor)
                is ListingCursor.ProgrammePage -> readProgramme(cursor)
            }
        }
    }

    private inline fun fetchSafely(read: () -> ArchiveReply.Page): ArchiveReply = try {
        read()
    } catch (rejection: PublicCatalogueRejection) {
        ArchiveReply.Rejected(rejection.failure, rejection.retryNotBefore)
    } catch (_: IllegalArgumentException) {
        ArchiveReply.Rejected(SourceFailure.INVALID_METADATA)
    }

    private suspend fun discover(cursor: ListingCursor.Directory): ArchiveReply.Page {
        val station = directories.getOrNull(cursor.station) ?: malformedPublicCatalogue()
        val directory = try {
            loadDirectory(station)
        } catch (failure: PublicCatalogueRejection) {
            if (!failure.localListingFailure) throw failure
            return gap(nextStation(cursor.station))
        }
        val programmes = directory.programmes.mapNotNull { it.entry(station) }
        return page(
            entries = listOf(station.entry()) + programmes,
            cursor = if (directory.programmes.isEmpty()) nextStation(cursor.station)
            else ListingCursor.ProgrammePage(cursor.station, directory.identity, 0, 1, null),
        )
    }

    private suspend fun loadDirectory(station: PublicStationDirectory): PublicDirectoryPage {
        val html = transport.read(station.path, clock)
        return PublicCatalogueHtml.directory(html, station).also { cached[station] = it }
    }

    private suspend fun readProgramme(cursor: ListingCursor.ProgrammePage): ArchiveReply.Page {
        val station = directories.getOrNull(cursor.station) ?: malformedPublicCatalogue()
        val directory = try {
            cached[station] ?: loadDirectory(station)
        } catch (failure: PublicCatalogueRejection) {
            if (!failure.localListingFailure) throw failure
            return gap(nextStation(cursor.station))
        }
        if (directory.identity != cursor.directoryIdentity) {
            cached.remove(station)
            throw PublicCatalogueRejection(SourceFailure.REVISION_CHANGED)
        }
        val programme = directory.programmes.getOrNull(cursor.index) ?: malformedPublicCatalogue()
        val path = programme.path + if (cursor.page == 1) "" else "?page=${cursor.page}"
        val nextProgramme = if (cursor.index + 1 < directory.programmes.size) {
            cursor.copy(index = cursor.index + 1, page = 1, reportedTotal = null)
        } else nextStation(cursor.station)
        val listing = try {
            PublicCatalogueHtml.episodes(transport.read(path, clock), station, programme, cursor.page)
        } catch (error: PublicCatalogueRejection) {
            if (!error.localListingFailure) throw error
            return gap(nextProgramme)
        }
        confirmSameTotal(cursor.reportedTotal, listing.reportedTotal)
        val next = if (cursor.page * EPISODES_PER_PAGE < listing.reportedTotal) {
            cursor.copy(page = cursor.page + 1, reportedTotal = listing.reportedTotal)
        } else nextProgramme
        // The directory may supply a title (including a historical supplement) but no cover.
        // Enrich from the already-fetched first page; a missing image is not a withdrawal.
        val enriched = if (cursor.page == 1) {
            programme.copy(
                title = programme.title ?: listing.showName,
                artworkRef = listing.artworkRef ?: programme.artworkRef,
                description = listing.description ?: programme.description,
            ).takeIf { it != programme }?.entry(station)
        } else null
        return page(if (enriched == null) listing.episodes else listOf(enriched) + listing.episodes, next)
    }

    private fun confirmSameTotal(expected: Int?, actual: Int) {
        if (expected != null && expected != actual) {
            throw PublicCatalogueRejection(SourceFailure.REVISION_CHANGED)
        }
    }

    private fun nextStation(index: Int): ListingCursor? =
        if (index + 1 < directories.size) ListingCursor.Directory(index + 1) else null

    private fun gap(cursor: ListingCursor?) =
        ArchiveReply.Page(CONTRACT_VERSION, emptyList(), cursor?.encode(), skippedListing = true)

    private fun page(entries: List<ArchiveEntry>, cursor: ListingCursor?) =
        ArchiveReply.Page(CONTRACT_VERSION, entries, cursor?.encode())

    companion object {
        /** Cross-instance arbitration includes checkpoint selection, fetch and atomic commit. */
        private val dispatch = Mutex()
        internal const val PLANNER_SCOPE = "public-ledger-v1"
        val NAMESPACE = ArchiveNamespace("polskie-radio-public-web")
        private const val CONTRACT_VERSION = "public-station-listings-v1"

        internal fun withTransport(
            transport: PublicCatalogueTransport,
            directories: List<PublicStationDirectory>,
            clock: Clock = Clock.systemUTC(),
        ): PublicRadioArchive {
            require(directories.isNotEmpty())
            return PublicRadioArchive(transport, directories.toList(), clock)
        }

        /**
         * Translates a stored publisher file identifier, never a URL from the web payload.
         * The caller (#6) must not follow redirects off the approved public HTTPS source.
         * Resolution is at metadata level only. It does not contact the file host.
         */
        fun resolveMp3(episode: Episode): URI? {
            if (episode.id.namespace != NAMESPACE) return null
            val ref = (episode.media as? ArchiveMedia.Reference)?.locator ?: return null
            val id = OPAQUE_MP3.matchEntire(ref)?.groupValues?.get(1) ?: return null
            return URI.create("https://static.prsa.pl/$id.mp3")
        }
    }
}

internal data class PublicImportReceipt(val status: IndexStatus, val committed: EntryKey?)

internal val PUBLIC_DIRECTORIES = listOf(
    PublicStationDirectory(
        "trojka", "Trójka",
        listOf(
            "/trojka/audycje/rocka-klasyka-wedlug-wiernika,9101",
            "/trojka/audycje/strefa-dread,11445",
        ),
        // Verified programme identity from the PRP-4/12 public page observations.
        historicalTitles = mapOf(
            9101 to "Rocka klasyka według Wiernika",
            11445 to "Strefa Dread",
        ),
    ),
    PublicStationDirectory("jedynka", "Jedynka"),
    PublicStationDirectory("dwojka", "Dwójka"),
    PublicStationDirectory("czworka", "Czwórka"),
    PublicStationDirectory("dzieci", "Polskie Radio Dzieciom"),
    PublicStationDirectory("pr24", "Polskie Radio 24"),
    PublicStationDirectory("chopin", "Polskie Radio Chopin"),
)

internal const val EPISODES_PER_PAGE = 10
internal const val MAX_REPORTED_EPISODES = 50_000
internal val UUID_PATTERN = "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"
private val MP3_LINK = Regex("""https://static\.prsa\.pl/($UUID_PATTERN)\.mp3""")
private val OPAQUE_MP3 = Regex("mp3:($UUID_PATTERN)")
internal val PROGRAMME_LINK = Regex("""/([a-z0-9-]+)/audycje/([a-z0-9-]{1,180}),([1-9][0-9]{0,8})""")

internal fun publicMp3Reference(link: String): ArchiveMedia.Reference? =
    MP3_LINK.matchEntire(link)?.let { ArchiveMedia.Reference("mp3:${it.groupValues[1]}") }

internal data class PublicStationDirectory(
    val id: String,
    val title: String,
    val historicalLinks: List<String> = emptyList(),
    val historicalTitles: Map<Int, String> = emptyMap(),
) {
    val path: String get() = "/$id/audycje"
    fun stationId() = ArchiveId(PublicRadioArchive.NAMESPACE, id)
    fun entry() = Station(stationId(), title, ArchiveProvenance("directory:$id"))
}

internal data class PublicProgrammeLink(
    val category: Int,
    val path: String,
    val title: String? = null,
    val presenters: List<String> = emptyList(),
    val supplemental: Boolean = false,
    val artworkRef: String? = null,
    val description: String? = null,
) {
    fun programmeId(station: PublicStationDirectory) = ArchiveId(
        PublicRadioArchive.NAMESPACE, "${station.id}:$category",
    )

    fun entry(station: PublicStationDirectory): Programme? = title?.let {
        Programme(programmeId(station), station.stationId(), it, presenters, provenance(), description)
    }

    fun provenance() = ArchiveProvenance(path, artworkRef)
}

internal data class PublicDirectoryPage(val programmes: List<PublicProgrammeLink>) {
    // Resume across process death without storing a large document or assuming a mutable
    // directory array index still denotes the same programme. Keep FTS rows on mismatch.
    val identity: String = MessageDigest.getInstance("SHA-256").run {
        programmes.forEach {
            listOf(it.category.toString(), it.path, it.title.orEmpty(), *it.presenters.toTypedArray()).forEach { field ->
                update(field.toByteArray(Charsets.UTF_8))
                update(0)
            }
            update(1)
        }
        digest().joinToString("") { "%02x".format(it) }
    }
}

internal val EPISODE_LINK = Regex("""(/[^/]+/audycje/[^/]+)/odcinek/[a-z0-9-]{1,180},($UUID_PATTERN)""")

internal data class PublicCatalogueLink(
    val station: PublicStationDirectory,
    val programme: PublicProgrammeLink,
    val episodePath: String? = null,
) {
    val checkpointScope: String =
        if (episodePath == null) "programme:${programme.path.checkpointDigest()}"
        else "episode:${episodePath.checkpointDigest()}"

    companion object {
        fun parse(url: String, directories: List<PublicStationDirectory>): PublicCatalogueLink? {
            if (url.length > 1_024) return null
            val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
            if (!uri.isAbsolute || !uri.scheme.equals("https", true) ||
                !uri.host.equals("www.polskieradio.pl", true) || uri.port != -1 ||
                uri.rawUserInfo != null || uri.rawFragment != null
            ) return null
            // Only the publisher's encoded comma form is equivalent. Never decode
            // slashes, dot segments, redirects, credentials or arbitrary input.
            val path = uri.rawPath.replace(Regex("%2c", RegexOption.IGNORE_CASE), ",")
            val detail = EPISODE_LINK.matchEntire(path)
            val query = uri.rawQuery
            if (query != null && (detail != null || !Regex("page=[1-9][0-9]{0,3}").matches(query) ||
                query.substringAfter('=').toInt() > MAX_REPORTED_EPISODES / EPISODES_PER_PAGE)
            ) return null
            val programmePath = detail?.groupValues?.get(1) ?: path
            val matched = PROGRAMME_LINK.matchEntire(programmePath) ?: return null
            val station = directories.singleOrNull { it.id == matched.groupValues[1] } ?: return null
            val programme = PublicProgrammeLink(matched.groupValues[3].toInt(), programmePath)
            return PublicCatalogueLink(station, programme, path.takeIf { detail != null })
        }
    }
}

private fun String.checkpointDigest(): String =
    MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

private data class DirectProgrammeCursor(val page: Int, val reportedTotal: Int?) {
    fun encode() = "$page:$reportedTotal"

    companion object {
        fun parse(value: String?): DirectProgrammeCursor {
            if (value == null) return DirectProgrammeCursor(1, null)
            val parts = value.split(':')
            if (parts.size != 2) malformedPublicCatalogue()
            val total = parts[1].toIntOrNull()?.takeIf { it in 1..MAX_REPORTED_EPISODES }
                ?: malformedPublicCatalogue()
            val page = parts[0].toIntOrNull()?.takeIf { it in 2..(MAX_REPORTED_EPISODES / EPISODES_PER_PAGE) }
                ?: malformedPublicCatalogue()
            if ((page - 1) * EPISODES_PER_PAGE >= total) malformedPublicCatalogue()
            return DirectProgrammeCursor(page, total)
        }
    }
}

private sealed interface ListingCursor {
    val station: Int
    fun encode(): String

    data class Directory(override val station: Int) : ListingCursor {
        override fun encode() = "d:$station"
    }

    data class ProgrammePage(
        override val station: Int,
        val directoryIdentity: String,
        val index: Int,
        val page: Int,
        val reportedTotal: Int?,
    ) : ListingCursor {
        override fun encode() = "p:$station:$directoryIdentity:$index:$page:${reportedTotal ?: "-"}"
    }

    companion object {
        private val digest = Regex("[a-f0-9]{64}")

        fun parse(s: String?): ListingCursor {
            if (s == null) return Directory(0)
            val parts = s.split(':', limit = 7)
            val station = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it >= 0 } ?: malformedPublicCatalogue()
            return when {
                parts.size == 2 && parts[0] == "d" -> Directory(station)
                parts.size == 6 && parts[0] == "p" -> {
                    val identity = parts[2].takeIf(digest::matches) ?: malformedPublicCatalogue()
                    val index = parts[3].toIntOrNull()?.takeIf { it in 0 until 500 }
                        ?: malformedPublicCatalogue()
                    val page = parts[4].toIntOrNull()?.takeIf { it in 1..(MAX_REPORTED_EPISODES / EPISODES_PER_PAGE) }
                        ?: malformedPublicCatalogue()
                    val count = parts[5].takeUnless { it == "-" }?.let {
                        it.toIntOrNull()?.takeIf { n -> n in 1..MAX_REPORTED_EPISODES } ?: malformedPublicCatalogue()
                    }
                    if ((page == 1) != (count == null)) malformedPublicCatalogue()
                    ProgrammePage(station, identity, index, page, count)
                }
                else -> malformedPublicCatalogue()
            }
        }
    }
}
