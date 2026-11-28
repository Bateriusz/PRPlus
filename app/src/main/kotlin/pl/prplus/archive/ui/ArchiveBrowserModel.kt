package pl.prplus.archive.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.EPISODES_PER_PAGE
import pl.prplus.archive.catalog.MAX_REPORTED_EPISODES
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.library.ListeningHistory
import pl.prplus.archive.library.PersonalLibrary

internal enum class ArchiveScreenKind { HOME, SEARCH, STATION, PROGRAMME, EPISODE, IMPORT, FAVOURITES, HISTORY }

internal data class ArchiveRoute(val kind: ArchiveScreenKind, val id: String? = null) {
    init {
        require((id != null) == (kind in listOf(ArchiveScreenKind.STATION, ArchiveScreenKind.PROGRAMME, ArchiveScreenKind.EPISODE)))
    }

    val key: String get() = id?.let { "${kind.name}:$it" } ?: kind.name

    fun entry(namespace: ArchiveNamespace): EntryKey? = id?.let { stable ->
        EntryKey(EntryKind.valueOf(kind.name), ArchiveId(namespace, stable))
    }

    companion object {
        val Home = ArchiveRoute(ArchiveScreenKind.HOME)
        val Search = ArchiveRoute(ArchiveScreenKind.SEARCH)
        val Import = ArchiveRoute(ArchiveScreenKind.IMPORT)
        val Favourites = ArchiveRoute(ArchiveScreenKind.FAVOURITES)
        val History = ArchiveRoute(ArchiveScreenKind.HISTORY)

        fun from(key: EntryKey): ArchiveRoute = ArchiveRoute(ArchiveScreenKind.valueOf(key.kind.name), key.id.sourceKey)

        fun decode(key: String?): ArchiveRoute? = key?.let {
            runCatching {
                ArchiveRoute(ArchiveScreenKind.valueOf(it.substringBefore(':')), it.substringAfter(':', "").ifEmpty { null })
            }.getOrNull()
        }
    }
}

internal enum class ArchiveWork { DISCOVERY, IMPORT }

internal data class PersonalRow(val id: ArchiveId, val title: String, val linked: ArchiveRow?, val history: ListeningHistory? = null)

internal data class ArchiveBrowserState(
    val route: ArchiveRoute = ArchiveRoute.Home,
    val status: IndexStatus? = null,
    val rows: List<ArchiveRow> = emptyList(),
    val detail: ArchiveRow? = null,
    val loading: Boolean = true,
    val listError: Boolean = false,
    val query: String = "",
    val hasMore: Boolean = false,
    val offset: Int = 0,
    val work: ArchiveWork? = null,
    val progress: Int = 0,
    val importText: String = "",
    val preview: ArchiveLinkPreview? = null,
    val linkError: Boolean = false,
    val importError: Boolean = false,
    val importStatus: IndexStatus? = null,
    val continuationLink: String? = null,
    val activeImportRoute: ArchiveRoute? = null,
    val programmeImport: ProgrammeImportInfo? = null,
    val workError: Boolean = false,
    val personalRows: List<PersonalRow> = emptyList(),
    val favourite: Boolean? = null,
    val episodeHistory: ListeningHistory? = null,
    val libraryError: Boolean = false,
    val libraryReadError: Boolean = false,
)

internal class ArchiveBrowserModel(
    private val data: ArchiveBrowserData,
    private val saved: SavedStateHandle = SavedStateHandle(),
    private val library: PersonalLibrary? = null,
    val hasLibrary: Boolean = library != null,
) : ViewModel() {
    private var stack = saved.get<ArrayList<String>>(ROUTES).orEmpty().mapNotNull(ArchiveRoute::decode)
        .takeIf { it.firstOrNull() == ArchiveRoute.Home }.orEmpty().ifEmpty { listOf(ArchiveRoute.Home) }
    private val initialText = saved.get<String>(LINK).orEmpty()
    private val _state = MutableStateFlow(
        ArchiveBrowserState(
            route = stack.last(),
            query = saved.get<String>(QUERY).orEmpty(),
            importText = initialText,
            preview = data.preview(initialText),
        ),
    )
    val state = _state.asStateFlow()

    private var listJob: Job? = null
    private var workJob: Job? = null

    init {
        reload()
        if (library != null) viewModelScope.launch {
            library.revision.collect {
                if (_state.value.route.kind in listOf(
                        ArchiveScreenKind.FAVOURITES, ArchiveScreenKind.HISTORY, ArchiveScreenKind.PROGRAMME, ArchiveScreenKind.EPISODE,
                    )
                ) reload()
            }
        }
    }

    fun search() = navigate(ArchiveRoute.Search)
    fun open(row: ArchiveRow) = navigate(ArchiveRoute.from(row.key))
    fun favourites() = navigate(ArchiveRoute.Favourites)
    fun listeningHistory() = navigate(ArchiveRoute.History)

    fun toggleFavourite() {
        val programme = _state.value.detail?.entry as? Programme ?: return
        updateLibrary { toggleFavourite(programme) }
    }

    fun removePersonal(row: PersonalRow) = updateLibrary(resetPage = true) {
        if (row.history == null) removeFavourite(row.id) else removeHistory(row.id)
    }

    fun clearPersonal(history: Boolean) = updateLibrary(resetPage = true) {
        if (history) clearHistory() else clearFavourites()
    }

    private fun updateLibrary(resetPage: Boolean = false, action: suspend PersonalLibrary.() -> Unit) {
        val store = library ?: return
        val route = _state.value.route
        viewModelScope.launch {
            _state.update { it.copy(libraryError = false) }
            try {
                if (resetPage) saved["offset:${route.key}"] = 0
                store.action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(libraryError = true) }
            }
        }
    }

    fun openLink(raw: String = "") {
        if (_state.value.work == ArchiveWork.IMPORT) pauseNetworkWork()
        setLinkText(raw, validateEmpty = false)
        navigate(ArchiveRoute.Import)
    }

    fun setLinkText(raw: String, validateEmpty: Boolean = true) {
        val text = raw.take(MAX_LINK_CHARS)
        val preview = if (raw.length <= MAX_LINK_CHARS) data.preview(text) else null
        saved[LINK] = preview?.url
        _state.update {
            it.copy(
                importText = text, preview = preview,
                linkError = preview == null && (raw.isNotBlank() || validateEmpty),
                importStatus = null, importError = false,
            )
        }
        if (_state.value.route == ArchiveRoute.Import) reload()
    }

    fun setQuery(raw: String) {
        val query = raw.take(MAX_SEARCH_CHARS)
        saved[QUERY] = query
        _state.update { it.copy(query = query, rows = emptyList()) }
        reload(debounce = true)
    }

    fun back() {
        if (stack.size <= 1) return
        if (_state.value.route == ArchiveRoute.Import && _state.value.work == ArchiveWork.IMPORT) pauseNetworkWork()
        stack = stack.dropLast(1)
        showRoute()
    }

    fun loadMore() {
        if (!_state.value.hasMore || _state.value.loading) return
        movePage(BROWSE_PAGE)
    }

    fun previousPage() {
        if (_state.value.offset > 0 && !_state.value.loading) movePage(-BROWSE_PAGE)
    }

    fun continueImport() {
        _state.value.continuationLink?.let(::openLink)
    }

    private fun movePage(delta: Int) {
        val key = _state.value.route.key
        val offset = (currentOffset().toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong() - BROWSE_PAGE).toInt()
        saved["offset:$key"] = offset
        _state.update { it.copy(offset = offset) }
        reload()
    }

    fun retryLoad() = reload()

    fun discover() {
        val reset = _state.value.status?.failure.requiresRestart()
        beginWork(ArchiveWork.DISCOVERY) {
            for (i in 0 until REQUEST_BATCH) {
                val status = data.refresh(restart = i == 0 && reset)
                _state.update { it.copy(status = status, progress = i + 1) }
                if (status.failure != null || status.checkpoint == null) break
            }
            reload()
        }
    }

    fun confirmImport() {
        val current = _state.value
        val preview = current.preview ?: return
        if (current.route != ArchiveRoute.Import) return
        val reset = current.importStatus?.failure.requiresRestart()
        beginWork(ArchiveWork.IMPORT) {
            var selected: ArchiveRoute? = null
            for (i in 0 until if (preview.isEpisode) 1 else MAX_PROGRAMME_PAGES) {
                val result = data.import(preview, restart = i == 0 && reset)
                val status = result.status
                _state.update { it.copy(importStatus = status, progress = status.committedPages.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }

                if (selected == null && result.target != null && status.failure == null) {
                    selected = ArchiveRoute.from(result.target)
                    _state.update { it.copy(activeImportRoute = selected) }
                    // Replace the confirmation screen, keeping the originating
                    // list/search in history. Users can read committed rows
                    // while the explicit programme import keeps advancing.
                    stack = stack.dropLast(1)
                    if (stack.last() != selected) stack = stack + selected
                    // Even when the preceding screen already equals the target,
                    // publish it after replacing the confirmation screen.
                    showRoute()
                }
                if (selected != null) {
                    val pending = preview.url.takeIf { status.checkpoint != null }
                    saved["continuation:${selected.key}"] = pending
                    _state.update { if (it.route == selected) it.copy(continuationLink = pending) else it }
                }
                if (status.failure != null || status.checkpoint == null) {
                    if (selected == null || status.failure != null) _state.update { it.copy(importError = true) }
                    reload()
                    break
                }
                reload()
            }
        }
    }

    fun pauseNetworkWork() {
        workJob?.cancel()
        workJob = null
        _state.update { it.copy(work = null, progress = 0) }
        reload()
    }

    override fun onCleared() {
        data.close()
    }

    private fun beginWork(kind: ArchiveWork, action: suspend () -> Unit) {
        if (_state.value.work != null) return
        _state.update {
            it.copy(work = kind, progress = 0, workError = false, importError = false, activeImportRoute = null)
        }
        workJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update {
                    if (kind == ArchiveWork.IMPORT) it.copy(importError = true)
                    else it.copy(workError = true)
                }
            } finally {
                // A cancelled coroutine must not clear the state of a new user action.
                if (workJob === coroutineContext[Job]) {
                    _state.update { it.copy(work = null) }
                }
            }
        }
        workJob?.start()
    }

    private fun navigate(route: ArchiveRoute) {
        if (stack.last() != route) {
            // Keep system Back deterministic and bound the saved navigation history.
            stack = (stack + route).let { if (it.size <= 20) it else listOf(ArchiveRoute.Home) + it.takeLast(19) }
            showRoute()
        }
    }

    private fun showRoute() {
        saved[ROUTES] = ArrayList(stack.map(ArchiveRoute::key))
        _state.update {
            it.copy(
                route = stack.last(), rows = emptyList(), detail = null, hasMore = false,
                offset = saved.get<Int>("offset:${stack.last().key}") ?: 0,
                continuationLink = saved.get<String>("continuation:${stack.last().key}"),
                programmeImport = null,
                personalRows = emptyList(), favourite = null, episodeHistory = null,
                loading = true, listError = false, libraryError = false, libraryReadError = false,
            )
        }
        reload()
    }

    private fun currentOffset(): Int = saved.get<Int>("offset:${_state.value.route.key}") ?: 0

    private fun reload(debounce: Boolean = false) {
        val requested = _state.value
        val route = requested.route
        val limit = BROWSE_PAGE
        val offset = currentOffset()
        listJob?.cancel()
        _state.update { it.copy(loading = true, listError = false, offset = offset) }
        listJob = viewModelScope.launch {
            try {
                if (debounce && requested.query.isNotBlank()) delay(170)
                val status = if (route in listOf(ArchiveRoute.Favourites, ArchiveRoute.History)) requested.status else data.status()
                val key = route.entry(data.namespace)
                val detail = key?.let { data.row(it) }
                val programmeImport = if (route.kind == ArchiveScreenKind.PROGRAMME) detail?.let { data.programmeImport(it) } else null
                val continuation =
                    if (programmeImport != null) programmeImport.link.takeIf { !programmeImport.complete }
                    else if (route.kind == ArchiveScreenKind.PROGRAMME) saved.get<String>("continuation:${route.key}")
                    else null
                val scoped = if (route == ArchiveRoute.Import && requested.work != ArchiveWork.IMPORT) {
                    requested.preview?.let { data.importStatus(it) }
                } else null
                val rows = when (route.kind) {
                    ArchiveScreenKind.HOME -> data.rows(EntryKind.STATION, null, limit + 1, offset)
                    ArchiveScreenKind.STATION -> data.rows(EntryKind.PROGRAMME, key, limit + 1, offset)
                    ArchiveScreenKind.PROGRAMME -> data.rows(EntryKind.EPISODE, key, limit + 1, offset)
                    ArchiveScreenKind.SEARCH -> if (requested.query.isBlank()) emptyList() else data.search(requested.query, SEARCH_LIMIT)
                    else -> emptyList()
                }
                var personalFailure = false
                fun failed() { personalFailure = true }
                val personal = if (route in listOf(ArchiveRoute.Favourites, ArchiveRoute.History)) {
                    readLibrary(emptyList(), ::failed) { personalRows(it, route, limit + 1, offset) }
                } else emptyList()
                val favourite = if (key?.kind == EntryKind.PROGRAMME && detail != null) {
                    readLibrary<Boolean?>(null, ::failed) { it.favourite(key.id) }
                } else null
                val history = if (key?.kind == EntryKind.EPISODE) {
                    readLibrary<ListeningHistory?>(null, ::failed) { it.history(key.id) }
                } else null
                _state.update {
                    it.copy(
                        status = if (it.work == ArchiveWork.DISCOVERY) it.status ?: status else status, detail = detail, loading = false,
                        continuationLink = continuation,
                        programmeImport = programmeImport,
                        importStatus = scoped ?: it.importStatus,
                        rows = rows.take(if (route.kind == ArchiveScreenKind.SEARCH) SEARCH_LIMIT else limit),
                        personalRows = personal.take(limit),
                        favourite = favourite,
                        episodeHistory = history,
                        libraryReadError = personalFailure,
                        hasMore = route.kind != ArchiveScreenKind.SEARCH && maxOf(rows.size, personal.size) > limit,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, listError = true) }
            }
        }
    }

    private suspend fun <T> readLibrary(fallback: T, failure: () -> Unit, read: suspend (PersonalLibrary) -> T): T {
        if (!hasLibrary) return fallback
        return try {
            read(checkNotNull(library))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure()
            fallback
        }
    }

    private suspend fun personalRows(store: PersonalLibrary, route: ArchiveRoute, limit: Int, offset: Int): List<PersonalRow> {
        suspend fun linked(kind: EntryKind, id: ArchiveId): ArchiveRow? {
            if (id.namespace != data.namespace) return null
            return try {
                data.row(EntryKey(kind, id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null // personal actions remain usable even if the separate catalogue is unavailable
            }
        }
        return when (route) {
            ArchiveRoute.Favourites -> store.favourites(limit, offset).map {
                val id = it.archiveId()
                PersonalRow(id, it.title, linked(EntryKind.PROGRAMME, id))
            }
            ArchiveRoute.History -> store.history(limit, offset).map {
                val id = it.archiveId()
                PersonalRow(id, it.title, linked(EntryKind.EPISODE, id), it)
            }
            else -> emptyList()
        }
    }

    private fun SourceFailure?.requiresRestart(): Boolean = when (this) {
        SourceFailure.NOT_AUTHORIZED, SourceFailure.INVALID_METADATA, SourceFailure.REVISION_CHANGED,
        SourceFailure.COVERAGE_MISMATCH, SourceFailure.CURSOR_CYCLE -> true
        else -> false
    }

    companion object {
        const val REQUEST_BATCH = 8
        const val SEARCH_LIMIT = 50
        private const val MAX_PROGRAMME_PAGES = MAX_REPORTED_EPISODES / EPISODES_PER_PAGE
        private const val BROWSE_PAGE = 24
        private const val MAX_LINK_CHARS = 1024
        private const val MAX_SEARCH_CHARS = 256
        private const val ROUTES = "archive-routes"
        private const val QUERY = "archive-query"
        private const val LINK = "archive-link"
    }
}
