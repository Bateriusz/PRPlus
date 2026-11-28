package pl.prplus.archive.ui

import android.content.Context
import pl.prplus.archive.catalog.ArchiveEntry
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.PublicCatalogueLink
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.playback.openAppArchive
import java.io.Closeable

internal data class ArchiveRow(
    val entry: ArchiveEntry,
    val station: String? = null,
    val programme: String? = null,
    val hasMp3: Boolean = false,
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
    val complete: Boolean get() = status.committedPages > 0 && status.checkpoint == null && status.failure == null
}

internal interface ArchiveBrowserData : Closeable {
    val namespace: ArchiveNamespace
    suspend fun status(): IndexStatus
    suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow>
    suspend fun row(key: EntryKey): ArchiveRow?
    suspend fun search(query: String, limit: Int): List<ArchiveRow>
    fun preview(raw: String): ArchiveLinkPreview?
    suspend fun refresh(restart: Boolean): IndexStatus
    suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport
    suspend fun importStatus(preview: ArchiveLinkPreview): IndexStatus? = null
    suspend fun programmeImport(programme: ArchiveRow): ProgrammeImportInfo? = null
    override fun close() = Unit
}

internal class LocalArchiveBrowserData(
    private val repository: ArchiveRepository,
    private val public: PublicRadioArchive,
) : ArchiveBrowserData {
    constructor(context: Context) : this(openAppArchive(context), PublicRadioArchive())
    override val namespace = PublicRadioArchive.NAMESPACE

    override suspend fun status(): IndexStatus = repository.status(namespace)

    override suspend fun rows(kind: EntryKind, parent: EntryKey?, limit: Int, offset: Int): List<ArchiveRow> =
        decorate(repository.entries(namespace, kind, parent, limit, offset))

    override suspend fun row(key: EntryKey): ArchiveRow? =
        decorate(listOfNotNull(repository.entry(key))).singleOrNull()

    override suspend fun search(query: String, limit: Int): List<ArchiveRow> =
        decorate(repository.search(query, limit))

    override fun preview(raw: String): ArchiveLinkPreview? = public.previewLink(raw)?.asPreview()

    override suspend fun refresh(restart: Boolean): IndexStatus =
        public.refresh(repository, maxPages = 1, restart = restart)

    override suspend fun import(preview: ArchiveLinkPreview, restart: Boolean): ArchiveImport {
        val link = requireNotNull(public.previewLink(preview.url))
        val receipt = public.importForNavigation(repository, link, maxPages = 1, restart = restart)
        return ArchiveImport(receipt.status, receipt.committed)
    }

    override suspend fun importStatus(preview: ArchiveLinkPreview): IndexStatus? =
        public.previewLink(preview.url)?.let { public.importStatus(repository, it) }

    override suspend fun programmeImport(programme: ArchiveRow): ProgrammeImportInfo? {
        val entry = programme.entry as? Programme ?: return null
        val path = repository.programmeImportPath(entry.id) ?: return null
        if (!path.startsWith('/')) return null
        val link = public.previewLink("https://www.polskieradio.pl$path") ?: return null
        if (link.programme.programmeId(link.station) != entry.id) return null
        val observed = public.importStatus(repository, link)
        if (observed.committedPages == 0L && observed.failure == null) return null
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
            val station = (programme ?: it as? Programme)?.station?.let { id ->
                entry(EntryKey(EntryKind.STATION, id))?.title
            }
            ArchiveRow(it, station, programme?.title, it is Episode && PublicRadioArchive.resolveMp3(it) != null)
        }
    }

    private fun PublicCatalogueLink.asPreview() = ArchiveLinkPreview(
        "https://www.polskieradio.pl${episodePath ?: programme.path}", station.title, episodePath != null,
    )

    override fun close() = repository.close()
}
