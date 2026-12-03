package pl.prplus.archive.ui

import android.content.Context
import pl.prplus.archive.catalog.ArchiveEntry
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.DirectoryObservation
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicCatalogueLink
import pl.prplus.archive.catalog.PublicArtwork
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.playback.openAppArchive
import java.io.Closeable

internal data class ArchiveRow(
    val entry: ArchiveEntry,
    val station: String? = null,
    val programme: String? = null,
    val hasMp3: Boolean = false,
    val canCheckDetail: Boolean = false,
    val artworkRef: String? = null,
    val stationId: ArchiveId? = (entry as? Programme)?.station,
    val fallbackArtworkRef: String? = null,
    val sharedProgrammeArtwork: Boolean = false,
) {
    val key get() = entry.key
    val artworkProgramme: ArchiveId? get() = when (val value = entry) {
        is Programme -> value.id
        is Episode -> value.programme
        else -> null
    }
}

internal data class ArchiveLinkPreview(
    val url: String,
    val station: String,
    val isEpisode: Boolean,
)

internal data class ArchiveImport(val status: IndexStatus, val target: EntryKey?)

internal data class ProgrammeImportInfo(val link: String, val status: IndexStatus, val indexedEpisodes: Long) {
    val complete: Boolean get() = status.committedPages > 0 && status.checkpoint == null && status.failure == null && status.skippedListings == 0L
}

internal interface ArchiveBrowserData : Closeable {
    val namespace: ArchiveNamespace
    suspend fun status(): IndexStatus
    suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow>
    suspend fun row(key: EntryKey): ArchiveRow?
    suspend fun search(query: String, limit: Int): List<ArchiveRow>
    fun preview(raw: String): ArchiveLinkPreview?
    suspend fun refresh(restart: Boolean): IndexStatus
    suspend fun prepareDirectories(gapsOnly: Boolean = false) = Unit
    suspend fun refreshDirectory(newAttempt: Boolean): DirectoryObservation = error("No startup source")
    suspend fun refreshEpisodes(): IndexStatus = refresh(restart = false)
    suspend fun prepareEpisodeGaps() = Unit
    suspend fun hasEpisodeWork(): Boolean = false
    suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport
    suspend fun refreshEpisode(episode: Episode): ArchiveImport? = null
    suspend fun importStatus(preview: ArchiveLinkPreview): IndexStatus? = null
    suspend fun programmeImport(programme: ArchiveRow): ProgrammeImportInfo? = null
    override fun close() = Unit
}

internal class LocalArchiveBrowserData(
    private val repository: ArchiveRepository,
    private val public: PublicRadioArchive,
) : ArchiveBrowserData {
    constructor(context: Context, public: PublicRadioArchive) : this(openAppArchive(context), public)
    override val namespace = PublicRadioArchive.NAMESPACE

    override suspend fun status(): IndexStatus = public.catalogueStatus(repository)

    override suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow> {
        val rows = decorate(repository.entries(namespace, kind, parent, limit, offset))
        if (kind != EntryKind.PROGRAMME || parent?.kind != EntryKind.STATION) return rows
        val shared = repository.sharedProgrammeArtwork(namespace, rows.map(ArchiveRow::artworkRef))
        return rows.map { row -> row.copy(sharedProgrammeArtwork = PublicArtwork.identity(row.artworkRef)?.let(shared::contains) == true) }
    }

    override suspend fun row(key: EntryKey): ArchiveRow? =
        decorate(listOfNotNull(repository.entry(key))).singleOrNull()

    override suspend fun search(query: String, limit: Int): List<ArchiveRow> =
        decorate(repository.searchProgrammes(namespace, query, limit))

    override fun preview(raw: String): ArchiveLinkPreview? = public.previewLink(raw)?.asPreview()

    override suspend fun refresh(restart: Boolean): IndexStatus =
        public.refresh(repository, maxPages = 1, restart = restart)

    override suspend fun prepareDirectories(gapsOnly: Boolean) = public.prepareDirectories(repository, gapsOnly)
    override suspend fun refreshDirectory(newAttempt: Boolean): DirectoryObservation = public.refreshDirectory(repository, newAttempt)
    override suspend fun refreshEpisodes(): IndexStatus = public.refreshEpisodes(repository)
    override suspend fun prepareEpisodeGaps() = public.prepareEpisodeGaps(repository)
    override suspend fun hasEpisodeWork(): Boolean = public.hasEpisodeWork(repository)

    override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
        val link = requireNotNull(public.previewLink(preview.url))
        val receipt = if (link.episodePath == null) public.refreshProgramme(repository, link, restart)
        else public.importForNavigation(repository, link, maxPages = 1, restart = restart)
        return ArchiveImport(receipt.status, receipt.committed)
    }

    override suspend fun refreshEpisode(episode: Episode): ArchiveImport? =
        public.refreshEpisode(repository, episode)?.let { ArchiveImport(it.status, it.committed) }

    override suspend fun importStatus(preview: ArchiveLinkPreview): IndexStatus? =
        public.previewLink(preview.url)?.let {
            if (it.episodePath == null) public.programmeStatus(repository, it) else public.importStatus(repository, it)
        }

    override suspend fun programmeImport(programme: ArchiveRow): ProgrammeImportInfo? {
        val entry = programme.entry as? Programme ?: return null
        // A newly published directory route supersedes an older direct import. Prefer the current
        // admitted route, falling back to the confirmed v4 route or the route actually observed
        // in the directory. Never synthesize paths from names or category numbers.
        val link = sequenceOf(repository.publicProgrammePath(entry.id), repository.programmeImportPath(entry.id), entry.provenance?.catalogueRef)
            .filterNotNull().filter { it.startsWith('/') }
            .mapNotNull { public.previewLink("https://www.polskieradio.pl$it") }
            .firstOrNull { it.episodePath == null && it.programme.programmeId(it.station) == entry.id }
            ?: return null
        val observed = public.programmeStatus(repository, link)
        return ProgrammeImportInfo(link.asPreview().url, observed, repository.programmeEpisodeCount(entry.id))
    }

    private suspend fun decorate(entries: List<ArchiveEntry>): List<ArchiveRow> {
        val cache = entries.associateBy(ArchiveEntry::key).toMutableMap<EntryKey, ArchiveEntry?>()
        suspend fun entry(key: EntryKey): ArchiveEntry? {
            if (key !in cache) cache[key] = repository.entry(key)
            return cache[key]
        }
        return entries.map {
            val programme = (it as? Episode)?.let { episode ->
                entry(EntryKey(EntryKind.PROGRAMME, episode.programme)) as? Programme
            }
            val stationId = (programme ?: it as? Programme)?.station
            val station = stationId?.let { id -> entry(EntryKey(EntryKind.STATION, id))?.title }
            val detailPath = it.provenance?.catalogueRef?.takeIf { ref -> it is Episode && ref.startsWith('/') }
            val link = detailPath?.let { path -> public.previewLink("https://www.polskieradio.pl$path") }
            val confirmedDetail = it is Episode && link?.episodePath != null && link.programme.programmeId(link.station) == it.programme
            val parentProgramme = programme ?: it as? Programme
            val inherited = parentProgramme?.takeIf { p -> p.id.namespace == PublicRadioArchive.NAMESPACE }
                ?.provenance?.artworkRef?.takeIf { ref -> PublicArtwork.url(ref) != null }
            val specific = (it as? Episode)?.takeIf { episode -> episode.id.namespace == PublicRadioArchive.NAMESPACE }
                ?.provenance?.artworkRef?.takeIf { ref -> PublicArtwork.url(ref) != null }
            ArchiveRow(it, station, programme?.title, it is Episode && PublicRadioArchive.resolveMp3(it) != null,
                confirmedDetail, specific ?: inherited, stationId, inherited.takeIf { specific != null && specific != inherited })
        }
    }

    private fun PublicCatalogueLink.asPreview() = ArchiveLinkPreview(
        "https://www.polskieradio.pl${episodePath ?: programme.path}", station.title, episodePath != null,
    )

    override fun close() = repository.close()
}
