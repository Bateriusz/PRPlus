package pl.prplus.archive.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import pl.prplus.archive.catalog.ArchiveCounts
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.DirectoryObservation
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.EPISODES_PER_PAGE
import pl.prplus.archive.catalog.MAX_REPORTED_EPISODES
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.library.ListeningHistory
import pl.prplus.archive.library.PersonalLibrary

internal enum class ArchiveScreenKind { HOME, CATALOGUE, SEARCH, STATION, PROGRAMME, EPISODE, IMPORT, FAVOURITES, HISTORY, SETTINGS, CATALOGUE_STATUS }

internal enum class ArchiveTab(val root: ArchiveRoute) {
    HOME(ArchiveRoute.Home), CATALOGUE(ArchiveRoute.Catalogue), FAVOURITES(ArchiveRoute.Favourites), HISTORY(ArchiveRoute.History),
}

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
        val Catalogue = ArchiveRoute(ArchiveScreenKind.CATALOGUE)
        val Settings = ArchiveRoute(ArchiveScreenKind.SETTINGS)
        val CatalogueStatus = ArchiveRoute(ArchiveScreenKind.CATALOGUE_STATUS)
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

internal enum class ArchiveWork { DIRECTORIES, DISCOVERY, IMPORT }

internal data class StartupCatalogue(val retained: ArchiveCounts? = null, val latest: DirectoryObservation? = null)

internal data class PersonalRow(val id: ArchiveId, val title: String, val linked: ArchiveRow?, val history: ListeningHistory? = null)

internal data class ArchiveShelves(
    val recent: List<ArchiveRow> = emptyList(),
    val continued: List<PersonalRow> = emptyList(),
    val favourites: List<PersonalRow> = emptyList(),
    val programmes: List<ArchiveRow> = emptyList(),
    val featured: ArchiveRow? = null,
    val featuredProgramme: Programme? = null,
    val featuredFavourite: Boolean? = null,
)

internal data class ArchiveBrowserState(
    val tab: ArchiveTab = ArchiveTab.HOME,
    val catalogStation: String? = null,
    val shelves: ArchiveShelves = ArchiveShelves(),
    val homeLibraryReady: Boolean = false,
    val route: ArchiveRoute = ArchiveRoute.Home,
    val status: IndexStatus? = null,
    val rows: List<ArchiveRow> = emptyList(),
    val detail: ArchiveRow? = null,
    val loading: Boolean = true,
    val contentReady: Boolean = false,
    val listError: Boolean = false,
    val query: String = "",
    val hasMore: Boolean = false,
    val offset: Int = 0,
    val work: ArchiveWork? = null,
    val startup: StartupCatalogue? = null,
    val startupRecovery: Boolean = false,
    val episodeHandoffPending: Boolean = false,
    val programmeRearmRevision: Int = 0,
    val discoveryPaused: Boolean = false,
    val progress: Int = 0,
    val importText: String = "",
    val preview: ArchiveLinkPreview? = null,
    val linkError: Boolean = false,
    val importError: Boolean = false,
    val checkedEpisode: EntryKey? = null,
    val importStatus: IndexStatus? = null,
    val continuationLink: String? = null,
    // Identifies the last explicit import receipt, including after a failure.
    val activeImportRoute: ArchiveRoute? = null,
    // Non-null only while discovery has queued or is fetching this selection.
    val priorityRoute: ArchiveRoute? = null,
    val programmeImport: ProgrammeImportInfo? = null,
    val programmePlayable: ArchiveRow? = null,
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
    private val beforeHomeLibraryRead: suspend () -> Unit = {},
    private val startupBudgetMillis: Long = 20_000L,
) : ViewModel() {
    private var tab = ArchiveTab.entries.firstOrNull { it.name == saved.get<String>(TAB) } ?: ArchiveTab.HOME
    private var stack = tabStack(tab)
    private val pageOffsets = ArchivePageOffsets(saved)

    private fun tabStack(tab: ArchiveTab): List<ArchiveRoute> =
        (saved.get<ArrayList<String>>("$ROUTES:${tab.name}")
            ?: saved.get<ArrayList<String>>(ROUTES).takeIf { tab == ArchiveTab.HOME })
            .orEmpty().mapNotNull(ArchiveRoute::decode).takeIf { it.firstOrNull() == tab.root }
            ?: listOf(tab.root)

    private val initialText = saved.get<String>(LINK).orEmpty()
    private val _state = MutableStateFlow(
        ArchiveBrowserState(
            route = stack.last(), tab = tab,
            startupRecovery = saved[STARTUP_RECOVERY] ?: false,
            catalogStation = saved[CATALOG_STATION],
            homeLibraryReady = stack.last() != ArchiveRoute.Home || !hasLibrary,
            query = saved.get<String>(QUERY).orEmpty(),
            importText = initialText,
            preview = data.preview(initialText),
        ),
    )
    val state = _state.asStateFlow()

    private var listJob: Job? = null
    private var homeLibraryJob: Job? = null
    private var homeProgrammes: List<ArchiveRow>? = null
    private var workJob: Job? = null

    // Ephemeral consent only. Recreating the ViewModel never starts a network session.
    private data class PriorityProgramme(
        val route: ArchiveRoute, val preview: ArchiveLinkPreview, var restart: Boolean,
    ) {
        var request: Job? = null
    }
    private var priority: PriorityProgramme? = null
        set(value) {
            field = value
            _state.update { it.copy(priorityRoute = value?.route) }
        }

    private var inForeground = false
    private var startupClock: kotlin.time.TimeMark? = null
    private var directoryPreparation: Deferred<Unit>? = null
    private var autoEpisodesPending: Boolean
        get() = _state.value.episodeHandoffPending
        set(pending) { _state.update { it.copy(episodeHandoffPending = pending) } }
    private var autoEpisodesRunning = false

    /** Only the Activity's ordinary launch path may arm this, before composing the screen. */
    fun armStartup(eligible: Boolean) {
        if (!eligible || saved.get<Boolean>(STARTUP_USED) == true) return
        saved[STARTUP_USED] = true
        saved[STARTUP_RECOVERY] = true
        _state.update { it.copy(startup = StartupCatalogue()) }
    }

    fun foregroundStarted() {
        inForeground = true
        if (_state.value.startup == null || _state.value.work != null) return
        val clock = startupClock ?: kotlin.time.TimeSource.Monotonic.markNow().also { startupClock = it }
        beginWork(ArchiveWork.DIRECTORIES) {
            var allDirectoriesAttempted = false
            var degraded = false
            try {
                val remainingMillis = startupBudgetMillis - clock.elapsedNow().inWholeMilliseconds
                val completed = withTimeoutOrNull(remainingMillis) {
                    if (_state.value.startup?.retained == null) {
                        val retained = data.status().counts
                        _state.update { it.copy(startup = it.startup?.copy(retained = retained)) }
                    }
                    // This child performs one local transaction, not a network request. A
                    // rotated Activity can await it again, but must never reset its receipts.
                    val preparation = directoryPreparation ?: viewModelScope.async(start = CoroutineStart.LAZY) {
                        data.prepareDirectories()
                    }.also { directoryPreparation = it }
                    preparation.await()
                    while (true) {
                        val observation = data.refreshDirectory(newAttempt = false)
                        _state.update { it.copy(startup = it.startup?.copy(latest = observation), status = observation.index) }
                        if (observation.index.failure.stopsCatalogue() || observation.index.retryNotBefore != null) break
                        if (observation.remaining == 0) {
                            allDirectoriesAttempted = true
                            degraded = observation.directoryGaps > 0
                            break
                        }
                    }
                    true
                }
                if (completed != true) degraded = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                degraded = true
            }
            autoEpisodesPending = allDirectoriesAttempted
            finishSplash(degraded || !allDirectoriesAttempted)
        }
    }

    private fun finishSplash(degraded: Boolean) {
        saved[STARTUP_RECOVERY] = degraded
        _state.update { it.copy(startup = null, startupRecovery = degraded, contentReady = false) }
        reload()
    }

    private var programmeAutoAttempt: ArchiveRoute? = null
    private var programmeAutoWork: ArchiveRoute? = null
    private data class ProgrammeRearm(val route: ArchiveRoute, val request: Job)
    private var programmeRearm: ProgrammeRearm? = null

    /** The ordinary shell is composed; a retained local snapshot is already visible. */
    fun browseUiVisible() {
        val snapshot = _state.value
        if (!inForeground || snapshot.startup != null || !snapshot.contentReady ||
            snapshot.route == ArchiveRoute.Import || programmeRearm != null
        ) return

        val info = snapshot.programmeImport
        if (snapshot.route.kind == ArchiveScreenKind.PROGRAMME && programmeAutoAttempt != snapshot.route &&
            !snapshot.discoveryPaused && (snapshot.work == null || snapshot.work == ArchiveWork.DISCOVERY) &&
            info != null && !info.complete && info.status.failure == null && info.status.retryNotBefore == null
        ) {
            // One focused attempt per visit. Recomposition/reload cannot
            // restart it; errors and explicitly stopped work require a tap.
            programmeAutoAttempt = snapshot.route
            if (priority?.route != snapshot.route) {
                programmeAutoWork = snapshot.route
                requestProgrammeEpisodes(snapshot, info)
            }
            return
        }
        if (!autoEpisodesPending || snapshot.work != null) return
        autoEpisodesPending = false
        discover(automatic = true)
    }

    fun foregroundStopped(recreating: Boolean) {
        inForeground = false
        if (recreating) {
            if (autoEpisodesRunning) autoEpisodesPending = true
            val snapshot = _state.value
            val interrupted = workJob
            val route = programmeAutoWork?.takeIf { route ->
                interrupted?.isActive == true && route == snapshot.route &&
                    (snapshot.work == ArchiveWork.IMPORT && snapshot.activeImportRoute == route ||
                        snapshot.work == ArchiveWork.DISCOVERY && priority?.route == route) &&
                    !snapshot.discoveryPaused && !snapshot.importError &&
                    snapshot.importStatus?.failure == null && snapshot.importStatus?.retryNotBefore == null
            }
            val rearm = if (route != null && interrupted != null) ProgrammeRearm(route, interrupted) else null
            if (rearm != null) programmeRearm = rearm
            // Cancels transports, not durable receipts. The startup directory
            // budget belongs to the retained model and does not restart.
            clearWork()
            if (rearm != null) viewModelScope.launch {
                rearm.request.join()
                val current = _state.value
                if (programmeRearm === rearm && current.route == rearm.route) {
                    programmeRearm = null
                    if (current.importError || current.importStatus?.retryNotBefore != null) return@launch
                    programmeAutoAttempt = null
                    // Don't reuse the old listing decision: a page may have
                    // committed just before cancellation. Reassess the durable
                    // checkpoint/failure/backoff when the new snapshot is ready.
                    _state.update { it.copy(contentReady = false, programmeRearmRevision = it.programmeRearmRevision + 1) }
                    reload()
                }
            }
        } else pauseNetworkWork()
    }

    init {
        reload()
        if (library != null) viewModelScope.launch {
            library.revision.collect {
                when (_state.value.route.kind) {
                    ArchiveScreenKind.HOME -> reloadHomeLibrary()
                    ArchiveScreenKind.FAVOURITES, ArchiveScreenKind.HISTORY,
                    ArchiveScreenKind.PROGRAMME, ArchiveScreenKind.EPISODE -> reload()
                    else -> Unit
                }
            }
        }
    }

    fun search() = navigate(ArchiveRoute.Search)
    fun settings() = navigate(ArchiveRoute.Settings)
    fun catalogueStatus() = navigate(ArchiveRoute.CatalogueStatus)
    fun open(row: ArchiveRow) = navigate(ArchiveRoute.from(row.key))

    fun selectTab(target: ArchiveTab) {
        if (target == tab && stack.size == 1) return
        if (_state.value.work == ArchiveWork.IMPORT) pauseNetworkWork()
        // Reselect returns to that tab's root; switching restores its independent stack.
        stack = if (target == tab) listOf(target.root) else tabStack(target)
        tab = target
        saved[TAB] = tab.name
        showRoute()
    }

    fun chooseStation(id: String?) {
        if (_state.value.route != ArchiveRoute.Catalogue || _state.value.catalogStation == id) return
        saved[CATALOG_STATION] = id
        _state.update { it.copy(catalogStation = id, shelves = ArchiveShelves()) }
        reload()
    }

    fun toggleFavourite() {
        val programme = _state.value.detail?.entry as? Programme ?: return
        updateLibrary { toggleFavourite(programme) }
    }

    fun toggleFeaturedFavourite() {
        val programme = _state.value.shelves.featuredProgramme ?: return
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
        val selectedTab = tab
        viewModelScope.launch {
            _state.update { it.copy(libraryError = false) }
            try {
                if (resetPage) pageOffsets.put(selectedTab, route, 0)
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
        interruptDiscoveryForImport()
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
        if (stack.size <= 1) {
            selectTab(ArchiveTab.HOME)
            return
        }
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
        val current = _state.value
        val info = current.programmeImport ?: return
        programmeRearm = null
        programmeAutoAttempt = current.route
        if (current.work != ArchiveWork.IMPORT && priority?.route != current.route) programmeAutoWork = null
        requestProgrammeEpisodes(current, info)
    }

    private fun requestProgrammeEpisodes(current: ArchiveBrowserState, info: ProgrammeImportInfo) {
        if (current.route.kind != ArchiveScreenKind.PROGRAMME || current.work == ArchiveWork.IMPORT) return
        val preview = data.preview(info.link)?.takeUnless { it.isEpisode } ?: return
        val retryGaps = info.status.checkpoint == null && info.status.skippedListings > 0
        val selection = PriorityProgramme(current.route, preview, info.complete || retryGaps || info.status.failure.requiresRestart())
        if (current.work == ArchiveWork.DIRECTORIES && current.startup == null) clearWork()
        if (current.work == ArchiveWork.DISCOVERY) {
            // The running session picks this up after at most its single in-flight request.
            if (priority?.route == current.route) return
            priority = selection
            _state.update { it.copy(activeImportRoute = current.route, importStatus = null, importError = false) }
        } else {
            beginWork(ArchiveWork.IMPORT) {
                _state.update { it.copy(activeImportRoute = current.route, importStatus = null) }
                while (true) {
                    val status = fetchSelected(selection)
                    if (status.failure != null || status.retryNotBefore != null || status.checkpoint == null) break
                }
            }
        }
    }

    private fun movePage(delta: Int) {
        val route = _state.value.route
        val offset = (currentOffset().toLong() + delta).coerceIn(0, Int.MAX_VALUE.toLong() - BROWSE_PAGE).toInt()
        pageOffsets.put(tab, route, offset)
        _state.update { it.copy(offset = offset, contentReady = false) }
        reload()
    }

    fun retryLoad() = reload()

    fun discover() {
        if (_state.value.startupRecovery) recoverDirectories() else discover(automatic = false)
    }

    private fun recoverDirectories() {
        if (_state.value.startup != null) return
        beginWork(ArchiveWork.DIRECTORIES) {
            var done = false
            var gaps = true
            withTimeoutOrNull(startupBudgetMillis) {
                data.prepareDirectories(gapsOnly = true)
                while (true) {
                    val observation = data.refreshDirectory(newAttempt = false)
                    _state.update { it.copy(status = observation.index, progress = observation.refreshedStations + observation.directoryGaps) }
                    if (observation.index.failure.stopsCatalogue() || observation.index.retryNotBefore != null) break
                    if (observation.remaining == 0) {
                        done = true
                        gaps = observation.directoryGaps > 0
                        break
                    }
                }
            }
            // A malformed directory must not mask the user's request to retry an
            // independent, already known episode gap. Leave successful pages intact.
            if (done) data.prepareEpisodeGaps()
            autoEpisodesPending = done
            saved[STARTUP_RECOVERY] = !done || gaps
            _state.update { it.copy(startupRecovery = !done || gaps) }
            reload()
        }
    }

    private fun discover(automatic: Boolean) {
        if (_state.value.startup != null) return
        val previous = _state.value.status
        val reset = previous?.failure.requiresRestart() || previous?.let {
            it.checkpoint == null && (it.committedPages > 0 || it.skippedListings > 0)
        } == true
        beginWork(ArchiveWork.DISCOVERY) {
            autoEpisodesRunning = automatic
            if (!automatic) {
                autoEpisodesPending = false
                _state.update { it.copy(startupRecovery = false, discoveryPaused = false) }
            }
            if (automatic && !data.hasEpisodeWork()) return@beginWork
            var requests = 0
            var globalSteps = 0
            var ordinaryFinished = false
            var selectedSteps = 0
            var previousSelection: PriorityProgramme? = null
            do {
                val selection = priority
                if (previousSelection !== selection) selectedSteps = 0
                previousSelection = selection
                if (selection != null && (ordinaryFinished || selectedSteps < PRIORITY_QUANTUM)) {
                    val status = fetchPriority(selection) ?: continue
                    if (status.failure != null || status.checkpoint == null) {
                        if (priority === selection) priority = null
                        selectedSteps = 0
                    } else selectedSteps++
                    // Quota and connectivity failures apply to the entire source.
                    if (status.failure.stopsCatalogue() || status.retryNotBefore != null
                    ) {
                        _state.update { it.copy(status = it.status?.copy(failure=status.failure, retryNotBefore=status.retryNotBefore)) }
                        break
                    }
                } else {
                    val status = if (automatic) data.refreshEpisodes() else data.refresh(restart = globalSteps == 0 && reset)
                    globalSteps++
                    selectedSteps = 0
                    _state.update { it.copy(status = status) }
                    if (status.failure != null) break
                    ordinaryFinished = if (automatic) !data.hasEpisodeWork() else status.checkpoint == null
                }
                requests++
                _state.update { it.copy(progress = requests) }
                // Keep local search/station lists navigable while indexing. A functional
                // page remains on screen; updating it does not navigate or fetch.
                if (requests == 1 || requests % REQUEST_BATCH == 0) reload()
                // Each page is independently committed. Continue the next short batch
                // without requiring another tap; yield to input, lifecycle and pause.
                if (requests % REQUEST_BATCH == 0 && (!ordinaryFinished || priority != null)) delay(250)
            } while (!ordinaryFinished || priority != null)
            reload()
        }
    }

    /** Stop the explicit selection without cancelling unrelated foreground discovery. */
    fun stopPriority(route: ArchiveRoute) {
        val selected = priority ?: return
        if (selected.route != route || _state.value.work != ArchiveWork.DISCOVERY) return
        priority = null
        selected.request?.cancel()
    }

    private suspend fun fetchPriority(selection: PriorityProgramme): IndexStatus? = coroutineScope {
        val request = async(start = CoroutineStart.LAZY) { fetchSelected(selection) }
        selection.request = request
        try {
            request.await()
        } catch (cancelled: CancellationException) {
            // If the whole discovery session was stopped, propagate its cancellation.
            coroutineContext.ensureActive()
            if (priority === selection) throw cancelled
            null
        } finally {
            selection.request = null
        }
    }

    fun checkEpisode() {
        val row = _state.value.detail ?: return
        val episode = row.entry as? Episode ?: return
        if (_state.value.startup != null || row.hasMp3 || !row.canCheckDetail ||
            _state.value.route != ArchiveRoute.from(episode.key)) return
        interruptDiscoveryForImport()
        beginWork(ArchiveWork.IMPORT) {
            _state.update { it.copy(activeImportRoute = ArchiveRoute.from(episode.key), checkedEpisode = null,
                importStatus = null) }
            val receipt = try {
                data.refreshEpisode(episode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            deferAutomaticEpisodesAfterSourceStop(receipt?.status)
            _state.update { it.copy(
                importStatus = receipt?.status, importError = receipt == null || receipt.target != episode.key || receipt.status.failure != null,
                checkedEpisode = episode.key,
            ) }
            reload()
        }
    }

    private suspend fun fetchSelected(selection: PriorityProgramme): IndexStatus {
        val receipt = data.import(selection.preview, restart = selection.restart)
        selection.restart = false
        val status = receipt.status
        _state.update {
            if (it.activeImportRoute != selection.route) it
            else it.copy(
                importStatus = status,
                importError = status.failure != null,
                progress = if (it.work == ArchiveWork.IMPORT) status.committedPages.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                else it.progress,
            )
        }
        reload()
        return status
    }

    fun confirmImport() {
        val current = _state.value
        val preview = current.preview ?: return
        if (current.route != ArchiveRoute.Import || current.startup != null) return
        interruptDiscoveryForImport()
        val reset = current.importStatus?.failure.requiresRestart()
        beginWork(ArchiveWork.IMPORT) {
            var selected: ArchiveRoute? = null
            for (i in 0 until if (preview.isEpisode) 1 else MAX_PROGRAMME_PAGES) {
                val result = data.import(preview, restart = i == 0 && reset)
                val status = result.status
                deferAutomaticEpisodesAfterSourceStop(status)
                _state.update { it.copy(importStatus = status, progress = status.committedPages.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }

                if (selected == null && result.target != null && status.failure == null) {
                    selected = ArchiveRoute.from(result.target)
                    _state.update { it.copy(activeImportRoute = selected) }
                    // Replace the confirmation screen, keeping the originating
                    // list/search in history. Users can read committed rows
                    // while the explicit programme import keeps advancing.
                    stack = stack.dropLast(1).opening(selected)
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

    private fun interruptDiscoveryForImport() {
        val work = _state.value.work
        if (work == ArchiveWork.DIRECTORIES && _state.value.startup == null) {
            clearWork()
            return
        }
        if (work != ArchiveWork.DISCOVERY) return
        if (autoEpisodesRunning) {
            // Behind a preview or confirmed direct work do not run a competing discovery
            // request. Re-arm only the interrupted auto session, not a manual one.
            autoEpisodesPending = true
            clearWork()
        } else pauseNetworkWork()
    }

    private fun deferAutomaticEpisodesAfterSourceStop(status: IndexStatus?) {
        if (status != null && (status.failure.stopsCatalogue() || status.retryNotBefore != null)) {
            autoEpisodesPending = false
            _state.update { it.copy(discoveryPaused = true) }
        }
    }

    fun pauseNetworkWork() {
        programmeRearm = null
        val snapshot = _state.value
        if (snapshot.work == null && snapshot.startup == null && !autoEpisodesPending) return
        autoEpisodesPending = false
        clearWork()
        if (snapshot.startup != null) finishSplash(degraded = true) else {
            if (snapshot.work == ArchiveWork.DISCOVERY)
                _state.update { it.copy(discoveryPaused = true) }
            reload()
        }
    }

    private fun clearWork() {
        priority = null
        autoEpisodesRunning = false
        workJob?.cancel()
        workJob = null
        _state.update { it.copy(work = null, progress = 0) }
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
                    priority = null
                    autoEpisodesRunning = false
                    _state.update { it.copy(work = null) }
                }
            }
        }
        workJob?.start()
    }

    private fun navigate(route: ArchiveRoute) {
        if (stack.last() != route) {
            stack = stack.opening(route)
            showRoute()
        }
    }

    // For example: Search → programme → Search returns to the existing query
    // instead of stacking a second copy. Keep the tab root even on long journeys.
    private fun List<ArchiveRoute>.opening(route: ArchiveRoute): List<ArchiveRoute> {
        val existing = indexOf(route)
        if (existing >= 0) return take(existing + 1)
        return if (size < 20) this + route else listOf(first()) + takeLast(18) + route
    }

    private fun showRoute() {
        val next = stack.last()
        if (next != _state.value.route) {
            programmeRearm = null
            programmeAutoAttempt = null
            val source = programmeAutoWork
            programmeAutoWork = null
            if (source != null && next != source) {
                if (priority?.route == source) stopPriority(source)
                else if (_state.value.work == ArchiveWork.IMPORT && _state.value.activeImportRoute == source) clearWork()
            }
        }
        homeLibraryJob?.cancel()
        homeProgrammes = null
        saved["$ROUTES:${tab.name}"] = ArrayList(stack.map(ArchiveRoute::key))
        _state.update {
            it.copy(
                route = stack.last(), tab = tab, rows = emptyList(), detail = null, hasMore = false,
                offset = pageOffsets.get(tab, stack.last()), shelves = ArchiveShelves(),
                homeLibraryReady = stack.last() != ArchiveRoute.Home || !hasLibrary,
                continuationLink = saved.get<String>("continuation:${stack.last().key}"),
                programmeImport = null, programmePlayable = null,
                personalRows = emptyList(), favourite = null, episodeHistory = null,
                loading = true, contentReady = false, listError = false, libraryError = false, libraryReadError = false,
            )
        }
        reload()
    }

    private fun currentOffset(): Int = pageOffsets.get(tab, _state.value.route)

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
                    ArchiveScreenKind.HOME, ArchiveScreenKind.CATALOGUE -> data.rows(EntryKind.STATION, null, limit + 1, offset)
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
                val home = if (route == ArchiveRoute.Home) data.rows(EntryKind.PROGRAMME, null, SHELF_LIMIT, 0) else null
                val shelves = when (route) {
                    ArchiveRoute.Home -> shelvesForArchive(checkNotNull(home))
                    ArchiveRoute.Catalogue -> {
                        val selected = requested.catalogStation?.let { EntryKey(EntryKind.STATION, ArchiveId(data.namespace, it)) }
                        ArchiveShelves(programmes = data.rows(EntryKind.PROGRAMME, selected, SHELF_LIMIT, 0))
                    }
                    else -> ArchiveShelves()
                }
                if (home != null) homeProgrammes = home
                _state.update {
                    it.copy(
                        status = if (it.work == ArchiveWork.DISCOVERY) it.status ?: status else status, detail = detail,
                        loading = false, contentReady = true,
                        continuationLink = continuation,
                        programmeImport = programmeImport,
                        programmePlayable = if (route.kind == ArchiveScreenKind.PROGRAMME && offset == 0) rows.firstOrNull { it.hasMp3 }
                            else it.programmePlayable,
                        importStatus = scoped ?: it.importStatus,
                        rows = rows.take(if (route.kind == ArchiveScreenKind.SEARCH) SEARCH_LIMIT else limit),
                        personalRows = personal.take(limit), shelves = shelves,
                        favourite = favourite,
                        episodeHistory = history,
                        libraryReadError = personalFailure,
                        hasMore = route.kind != ArchiveScreenKind.SEARCH && maxOf(rows.size, personal.size) > limit,
                    )
                }
                if (home != null) reloadHomeLibrary()
                if (key?.kind == EntryKind.PROGRAMME && (offset != 0 || rows.size > limit && rows.none { it.hasMp3 })) {
                    val selected = try {
                        newestPlayable(key)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // This isolated affordance cannot hide committed rows.
                        null
                    }
                    _state.update { old -> if (old.route == route) old.copy(programmePlayable = selected) else old }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.update { it.copy(loading = false, listError = true) }
            }
        }
    }

    private suspend fun newestPlayable(key: EntryKey): ArchiveRow? {
        // The repository orders newest first. Do not let the currently
        // visible page or unsupported locators change the hero play policy.
        val count = 80
        var offset = 0
        while (true) {
            val rows = data.rows(EntryKind.EPISODE, key, count, offset)
            rows.firstOrNull { it.hasMp3 }?.let { return it }
            if (rows.size < count || offset > Int.MAX_VALUE - count) return null
            offset += count
        }
    }

    private fun shelvesForArchive(programmes: List<ArchiveRow>) = ArchiveShelves(programmes = programmes)

    private fun reloadHomeLibrary() {
        val archive = homeProgrammes ?: return
        if (!hasLibrary) return
        homeLibraryJob?.cancel()
        homeLibraryJob = viewModelScope.launch {
            beforeHomeLibraryRead()
            var failed = false
            val base = shelvesForArchive(archive)
            val continued = readLibrary(emptyList(), { failed = true }) {
                personalRows(it, ArchiveRoute.History, SHELF_LIMIT, 0)
                    .filter { row -> row.linked?.hasMp3 == true &&
                        row.history?.let { !it.completed && it.positionMs > 0 } == true }
            }
            val favourites = readLibrary(emptyList(), { failed = true }) { personalRows(it, ArchiveRoute.Favourites, SHELF_LIMIT, 0) }
            val featured = continued.firstOrNull()?.linked
            val programme = (featured?.entry as? Episode)?.let {
                try {
                    data.row(EntryKey(EntryKind.PROGRAMME, it.programme))?.entry as? Programme
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null // A missing catalogue link does not erase the shelves.
                }
            }
            val favourite = programme?.let { readLibrary<Boolean?>(null, { failed = true }) { store -> store.favourite(it.id) } }
            _state.update {
                // A completed library query cannot populate another route or
                // overwrite a newer local catalogue snapshot.
                if (it.route != ArchiveRoute.Home || homeProgrammes !== archive) it else
                    it.copy(shelves = base.copy(continued = continued, favourites = favourites, featured = featured,
                        featuredProgramme = programme, featuredFavourite = favourite), libraryReadError = failed, homeLibraryReady = true)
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

    private fun SourceFailure?.stopsCatalogue(): Boolean = this in setOf(
        SourceFailure.OFFLINE, SourceFailure.RATE_LIMITED, SourceFailure.NOT_AUTHORIZED,
        SourceFailure.TIMEOUT, SourceFailure.TEMPORARILY_UNAVAILABLE,
    )

    private fun SourceFailure?.requiresRestart(): Boolean = when (this) {
        SourceFailure.NOT_AUTHORIZED, SourceFailure.INVALID_METADATA, SourceFailure.REVISION_CHANGED,
        SourceFailure.COVERAGE_MISMATCH, SourceFailure.CURSOR_CYCLE -> true
        else -> false
    }

    companion object {
        private const val REQUEST_BATCH = 8
        private const val PRIORITY_QUANTUM = 3
        const val SEARCH_LIMIT = 50
        private const val MAX_PROGRAMME_PAGES = MAX_REPORTED_EPISODES / EPISODES_PER_PAGE
        private const val BROWSE_PAGE = 24
        private const val MAX_LINK_CHARS = 1024
        private const val MAX_SEARCH_CHARS = 256
        private const val SHELF_LIMIT = 8
        private const val STARTUP_USED = "startup-catalogue-used"
        private const val STARTUP_RECOVERY = "startup-catalogue-recovery"
        private const val TAB = "archive-tab"
        private const val CATALOG_STATION = "archive-catalog-station"
        private const val ROUTES = "archive-routes"
        private const val QUERY = "archive-query"
        private const val LINK = "archive-link"
    }
}
