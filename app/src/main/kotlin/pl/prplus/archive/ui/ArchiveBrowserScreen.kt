package pl.prplus.archive.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.IndexCoverage
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.Unavailability
import pl.prplus.archive.catalog.IndexStatus
import pl.prplus.archive.catalog.Programme
import pl.prplus.archive.catalog.SourceFailure
import pl.prplus.archive.library.ListeningHistory
import pl.prplus.archive.playback.ArchiveMiniPlayer
import pl.prplus.archive.playback.ArchivePlayerController
import pl.prplus.archive.playback.ArchivePlayerState
import pl.prplus.archive.playback.FullArchivePlayer
import pl.prplus.archive.playback.PlayerPanelRequest
import pl.prplus.archive.playback.PlayerPhase
import pl.prplus.archive.ui.theme.Appearance
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArchiveBrowserScreen(
    model: ArchiveBrowserModel,
    playback: ArchivePlayerController? = null,
    playerPanel: PlayerPanelRequest = PlayerPanelRequest(),
    appearance: Appearance = Appearance.DARK,
    setAppearance: (Appearance) -> Unit = {},
) {
    val state by model.state.collectAsState()
    val startup = state.startup
    if (startup != null) {
        ArchiveStartupScreen(startup, model::pauseNetworkWork)
        return
    }
    // A fast retry can enter and leave its work state between Compose frames.
    // Observe the handoff itself, not only the transient work/idle transition.
    LaunchedEffect(state.episodeHandoffPending, state.contentReady, state.work, state.route) { model.browseUiVisible() }
    val holder = rememberSaveableStateHolder()
    val recentScrollKeys = rememberSaveable { arrayListOf<String>() }
    val player = playback?.state?.collectAsState()?.value ?: ArchivePlayerState()
    var fullPlayer by rememberSaveable { mutableStateOf(false) }
    var consumedOpening by rememberSaveable { mutableIntStateOf(0) }
    var clearPersonal by rememberSaveable { mutableStateOf<Boolean?>(null) }
    clearPersonal?.let { history ->
        AlertDialog(
            onDismissRequest = { clearPersonal = null },
            title = { Text(stringResource(if (history) R.string.library_clear_history else R.string.library_clear_favourites)) },
            text = { Text(stringResource(if (history) R.string.library_clear_history_explain else R.string.library_clear_favourites_explain)) },
            confirmButton = {
                TextButton(onClick = { clearPersonal = null; model.clearPersonal(history) }) {
                    Text(stringResource(R.string.library_clear_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { clearPersonal = null }) { Text(stringResource(R.string.library_cancel)) }
            },
        )
    }
    LaunchedEffect(playerPanel) {
        if (playerPanel.revision > consumedOpening) {
            consumedOpening = playerPanel.revision
            fullPlayer = playerPanel.show
        }
    }
    if (fullPlayer && playback != null) {
        BackHandler { fullPlayer = false }
        FullArchivePlayer(player, playback, close = { fullPlayer = false })
        return
    }
    BackHandler(state.route != ArchiveRoute.Home || state.tab != ArchiveTab.HOME, model::back)
    val screenTitle = when (state.route.kind) {
        ArchiveScreenKind.HOME -> stringResource(R.string.archive_title)
        ArchiveScreenKind.CATALOGUE, ArchiveScreenKind.STATION -> stringResource(R.string.archive_programmes)
        ArchiveScreenKind.SEARCH -> stringResource(R.string.archive_search)
        ArchiveScreenKind.IMPORT -> stringResource(R.string.archive_add_link)
        ArchiveScreenKind.PROGRAMME -> stringResource(R.string.archive_episodes)
        ArchiveScreenKind.EPISODE -> stringResource(R.string.archive_episode)
        ArchiveScreenKind.FAVOURITES -> stringResource(R.string.library_favourites)
        ArchiveScreenKind.HISTORY -> stringResource(R.string.library_history)
        ArchiveScreenKind.SETTINGS -> stringResource(R.string.archive_settings)
        ArchiveScreenKind.CATALOGUE_STATUS -> stringResource(R.string.archive_index_title)
    }
    Scaffold(
        modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ArchiveHeader(
                title = screenTitle,
                branded = state.route in listOf(ArchiveRoute.Home, ArchiveRoute.Catalogue),
                search = state.route == ArchiveRoute.Search,
                query = state.query,
                onQuery = model::setQuery,
                onBack = model::back,
                onSettings = model::settings,
                onSearch = model::search,
            )
        },
        bottomBar = {
            // One owner for the whole mini+tabs region, including when only the
            // keyboard or navigation bar is visible. Both insets are consumed once.
            Column(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom))
                    .testTag("archive-bottom"),
            ) {
                if (player.episodeId != null && playback != null) {
                    ArchiveMiniPlayer(player, playback, open = { fullPlayer = true })
                }
                if (!state.overlay) ArchiveTabBar(state.tab, model::selectTab)
            }
        },
    ) { padding ->
        // Keep the viewport subcomposition above the route's saveable provider.
        // Otherwise removing a route can dispose the measured list before the
        // provider snapshots its live vertical anchor.
        ArchiveCoverViewport {
            if (!state.contentReady && state.route !in listOf(ArchiveRoute.Import, ArchiveRoute.Settings, ArchiveRoute.CatalogueStatus)) {
                // Do not mount a saved deep list with placeholder items. A lazy
                // measure would clamp the restored index before real rows arrive.
                Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).testTag("archive-loading-pane")) {
                    Body {
                        StatusErrors(state, model)
                        if (state.route in listOf(ArchiveRoute.Home, ArchiveRoute.Search)) LinkAction(model)
                    }
                }
                return@ArchiveCoverViewport
            }
            val scrollKey = "${state.tab.name}:${state.route.key}:${state.offset}"
            LaunchedEffect(scrollKey) {
                recentScrollKeys.remove(scrollKey)
                recentScrollKeys.add(scrollKey)
                while (recentScrollKeys.size > 64) holder.removeState(recentScrollKeys.removeAt(0))
            }
            holder.SaveableStateProvider(scrollKey) {
                // Horizontal viewports belong to the retained route, not to a
                // virtualized vertical item's shorter composition lifetime.
                val rails = when (state.route) {
                    ArchiveRoute.Home -> mapOf(
                        "chips" to rememberLazyListState(),
                        "resume" to rememberLazyListState(),
                        "programmes" to rememberLazyListState(),
                        "favourites" to rememberLazyListState(),
                    )
                    ArchiveRoute.Catalogue -> mapOf(
                        "chips" to rememberLazyListState(),
                        "catalogue" to key(state.catalogStation) { rememberLazyListState() },
                    )
                    else -> emptyMap()
                }
                val layout = ArchiveListSlots().apply {
                    item("top-space") { Column(Modifier.padding(top = 2.dp)) {} }
                    if (state.route == ArchiveRoute.Home) {
                        item("home-intro") {
                            Body {
                                Text(stringResource(R.string.archive_home_eyebrow),
                                    color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.archive_home_intro), Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                                Text(stringResource(R.string.unofficial_notice), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (state.rows.isNotEmpty()) item("home-station-chips") {
                            StationChips(state.rows, rails.getValue("chips")) { station -> station?.let(model::open) }
                        }
                        if (state.shelves.programmes.isNotEmpty()) item("home-programmes") {
                            ArtworkShelf(
                                stringResource(R.string.archive_programmes), "programmes", rails.getValue("programmes"),
                                state.shelves.programmes.map { it.tile(model, it.station) },
                            )
                        }
                        item("home-tools") {
                            Body {
                                LinkAction(model)
                                LibraryError(state, model)
                            }
                        }
                        if (state.shelves.continued.isNotEmpty()) item("home-resume") {
                            ArtworkShelf(
                                stringResource(R.string.archive_continue_listening), "resume", rails.getValue("resume"),
                                state.shelves.continued.mapNotNull { personal ->
                                    personal.linked?.let { row ->
                                        row.tile(model, personal.history?.let { formatDuration(it.positionMs / 1000) })
                                    }
                                },
                            )
                        }
                        if (state.shelves.favourites.isNotEmpty()) item("home-favourites") {
                            ArtworkShelf(
                                stringResource(R.string.library_favourites), "favourites", rails.getValue("favourites"),
                                state.shelves.favourites.map { personal ->
                                    ShelfTile(personal.id.sourceKey, personal.title, personal.title, personal.linked?.station,
                                        personal.linked?.artworkProgramme ?: personal.id, personal.linked?.artworkRef) {
                                        val row = personal.linked
                                        if (row == null) model.selectTab(ArchiveTab.FAVOURITES) else model.open(row)
                                    }
                                },
                            )
                        }
                    }
                    if (state.route == ArchiveRoute.Catalogue) {
                        item("catalogue-intro") { Body { Section(stringResource(R.string.archive_catalogue_intro)) } }
                        item("catalogue-chip-row") {
                            StationChips(state.rows, rails.getValue("chips"), state.catalogStation, catalogue = true) { station -> model.chooseStation(station?.key?.id?.sourceKey) }
                        }
                        if (state.shelves.programmes.isNotEmpty()) item("catalogue-sample") {
                            ArtworkShelf(
                                stringResource(R.string.archive_catalogue_samples), "catalogue", rails.getValue("catalogue"),
                                state.shelves.programmes.map { it.tile(model, it.station) },
                            )
                        }
                    }
                    if (state.route == ArchiveRoute.Search) {
                        item("search-menu") {
                            Body {
                                if (state.query.isBlank()) Section(stringResource(R.string.archive_search_intro))
                                Text(stringResource(R.string.archive_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                LinkAction(model)
                            }
                        }
                    }
                    val globalProgress = state.route == ArchiveRoute.CatalogueStatus &&
                        state.work in listOf(ArchiveWork.DIRECTORIES, ArchiveWork.DISCOVERY)
                    val scopedProgress = state.work == ArchiveWork.IMPORT &&
                        (state.route == ArchiveRoute.Import || state.route == state.activeImportRoute)
                    val selectedProgress = state.work == ArchiveWork.DISCOVERY &&
                        state.priorityRoute == state.route
                    if (globalProgress || scopedProgress || selectedProgress) {
                        item("foreground-progress") {
                            Body {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                val message = if (globalProgress) R.string.archive_progress else R.string.archive_import_progress
                                val progress = if (selectedProgress) state.importStatus?.committedPages?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0
                                else state.progress
                                val progressText = stringResource(message, progress)
                                Text(
                                    progressText,
                                    Modifier.testTag(if (globalProgress) "archive-catalogue-progress" else "archive-import-progress").semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                TextButton({
                                    if (selectedProgress) model.stopPriority(state.route) else model.pauseNetworkWork()
                                }, Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.archive_stop))
                                }
                            }
                        }
                    }
                     when (state.route.kind) {
                        ArchiveScreenKind.FAVOURITES, ArchiveScreenKind.HISTORY -> {
                            val history = state.route == ArchiveRoute.History
                            item("library-actions") {
                                Body {
                                    StatusErrors(state, model)
                                    LibraryError(state, model)
                                    if (!state.loading && !state.listError && !state.libraryReadError && state.personalRows.isEmpty()) {
                                        Text(stringResource(if (history) R.string.library_empty_history else R.string.library_empty_favourites))
                                    }
                                    if (state.personalRows.isNotEmpty()) {
                                        TextButton(onClick = { clearPersonal = history }, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(if (history) R.string.library_clear_history else R.string.library_clear_favourites))
                                        }
                                    }
                                }
                            }
                            items(state.personalRows, key = { "personal:${it.id.namespace.value}:${it.id.sourceKey}" }) { row ->
                                Body { PersonalCard(row, model) }
                            }
                            if (state.hasMore || state.offset > 0) item("library-page") { Body { BrowsePage(state, model) } }
                        }
                        ArchiveScreenKind.SETTINGS -> {
                            item("settings") { Body { AppearanceCard(appearance, setAppearance) } }
                            item("catalogue-status-settings") {
                                Body {
                                    Section(stringResource(R.string.archive_index_title))
                                    FilledTonalButton(model::catalogueStatus,
                                        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive-catalogue-status")) {
                                        Text(stringResource(R.string.archive_index_view))
                                    }
                                }
                            }
                        }
                        ArchiveScreenKind.CATALOGUE_STATUS -> item("index") {
                            Body {
                                StatusErrors(state, model)
                                IndexCard(state, model)
                            }
                        }
                        ArchiveScreenKind.IMPORT -> item("link-import") { Body { ImportForm(state, model) } }
                        ArchiveScreenKind.EPISODE -> item("detail") {
                            Body {
                                StatusErrors(state, model)
                                LibraryError(state, model)
                                state.detail?.let { row ->
                                    EpisodeDetail(
                                        row, playback, player, state.episodeHistory,
                                        openPlayer = { fullPlayer = true },
                                    )
                                    if (!row.hasMp3 && row.canCheckDetail) {
                                        FilledTonalButton(model::checkEpisode, enabled = state.work != ArchiveWork.IMPORT,
                                            modifier = Modifier.heightIn(min = 48.dp).testTag("episode-check-source")) {
                                            Text(stringResource(R.string.archive_check_detail))
                                        }
                                        if (state.checkedEpisode == row.key && state.work == null) {
                                            if (state.importError) {
                                                SourceError(state.importStatus)
                                                if (state.importStatus?.failure == null) Text(stringResource(R.string.archive_work_error))
                                            } else Text(stringResource(R.string.archive_checked_no_reference))
                                        }
                                    }
                                }
                                if (state.detail == null && !state.loading && !state.listError) {
                                    Text(stringResource(R.string.archive_not_found))
                                }
                            }
                        }
                        else -> {
                            if (state.route.kind == ArchiveScreenKind.STATION ||
                                state.route.kind == ArchiveScreenKind.PROGRAMME ||
                                state.route.kind in listOf(ArchiveScreenKind.HOME, ArchiveScreenKind.CATALOGUE)
                            ) item("collection-title") {
                                Body {
                                    when (state.route.kind) {
                                        ArchiveScreenKind.HOME, ArchiveScreenKind.CATALOGUE -> Section(stringResource(R.string.archive_stations))
                                        else -> state.detail?.let {
                                            if (it.key.kind == EntryKind.STATION) {
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                                                    ArchiveEntryArtwork(it, Modifier.widthIn(max = 90.dp).weight(.30f).testTag("archive-station-art"))
                                                    Column(Modifier.weight(.70f)) {
                                                        Section(it.entry.title)
                                                        it.station?.let { x -> Text(x, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                                    }
                                                }
                                            } else {
                                                ArchiveCoverRow(gap = 13.dp, artwork = { modifier ->
                                                    ArchiveEntryArtwork(it, modifier.testTag("archive-programme-art"))
                                                }) {
                                                    Section(it.entry.title)
                                                    it.station?.let { x -> Text(x, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                                }
                                            }
                                        }
                                    }
                                    if (state.route != ArchiveRoute.Home) LibraryError(state, model)
                                    state.favourite?.let { favourite ->
                                        TextButton(onClick = model::toggleFavourite, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text(stringResource(if (favourite) R.string.library_remove_favourite else R.string.library_add_favourite))
                                        }
                                    }
                                    state.programmeImport?.let { imported ->
                                        Text(stringResource(R.string.archive_programme_episode_count, imported.indexedEpisodes))
                                        imported.status.inventory?.let { inventory ->
                                            Text(stringResource(R.string.archive_programme_references, inventory.references))
                                            inventory.reportedArticles?.let { total ->
                                                Text(stringResource(R.string.archive_programme_pages, inventory.observedPages,
                                                    inventory.expectedPages, total))
                                            }
                                            if (inventory.pending > 0 || inventory.gaps > 0)
                                                Text(stringResource(R.string.archive_pending_pages, inventory.pending, inventory.gaps))
                                            if (inventory.missing > 0 || inventory.unsupported > 0)
                                                Text(stringResource(R.string.archive_missing_media, inventory.missing, inventory.unsupported))
                                        }
                                        if (imported.complete) {
                                            Text(
                                                stringResource(R.string.archive_programme_import_complete),
                                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                            )
                                            Text(stringResource(R.string.archive_programme_import_scope))
                                        } else if (!state.importError) SourceError(imported.status)
                                    }
                                    if (state.route == state.activeImportRoute && state.importError) {
                                        SourceError(state.importStatus)
                                        Text(stringResource(R.string.archive_import_partial_failed), color = MaterialTheme.colorScheme.error)
                                    }
                                    state.programmeImport?.let { info ->
                                        FilledTonalButton(
                                            model::continueImport,
                                            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("programme-fetch"),
                                            enabled = state.work != ArchiveWork.IMPORT && !selectedProgress,
                                        ) {
                                            Text(stringResource(when {
                                                info.complete -> R.string.archive_refresh_programme
                                                info.status.committedPages == 0L -> R.string.archive_fetch_programme
                                                else -> R.string.archive_continue_programme
                                            }))
                                        }
                                    }
                                }
                            }
                            if (state.loading || state.listError) item("loading") { Body { StatusErrors(state, model) } }
                            if (!state.loading && !state.listError && state.rows.isEmpty()) item("empty") {
                                Body { EmptyList(state) }
                            }
                            items(state.rows, key = { "${it.key.kind}:${it.key.id.namespace.value}:${it.key.id.sourceKey}" }) { row ->
                                Body { CatalogueRow(row, model) }
                            }
                            if (state.hasMore || state.offset > 0) item("browse-page") { Body { BrowsePage(state, model) } }
                            if (state.route == ArchiveRoute.Search && state.rows.size == ArchiveBrowserModel.SEARCH_LIMIT) {
                                item("search-limit") { Body { Text(stringResource(R.string.archive_search_limit, ArchiveBrowserModel.SEARCH_LIMIT)) } }
                            }
                        }
                    }
                     item("bottom-space") { Column(Modifier.padding(bottom = 14.dp)) {} }
                }
                RetainedArchiveList(
                    layout,
                    waitingForHomeLibrary = state.route == ArchiveRoute.Home && !state.homeLibraryReady,
                    modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).testTag("archive-screen"),
                )
            }
        }
    }
}

private fun ArchiveRow.tile(model: ArchiveBrowserModel, note: String? = null) = ShelfTile(
    key.id.sourceKey, entry.title, programme ?: entry.title, note, artworkProgramme, artworkRef,
) { model.open(this) }

@Composable
private fun BrowsePage(state: ArchiveBrowserState, model: ArchiveBrowserModel) {
    if (state.offset > 0) FilledTonalButton(
        model::previousPage, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.loading,
    ) { Text(stringResource(R.string.archive_previous_page)) }
    if (state.hasMore) FilledTonalButton(
        model::loadMore, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = !state.loading,
    ) { Text(stringResource(R.string.archive_next_page)) }
}

@Composable
private fun LibraryError(state: ArchiveBrowserState, model: ArchiveBrowserModel) {
    if (state.libraryError || state.libraryReadError) Text(
        stringResource(if (state.libraryError) R.string.library_storage_error else R.string.library_read_error),
        color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (state.libraryReadError) TextButton(onClick = model::retryLoad, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.archive_retry))
    }
}

@Composable
private fun PersonalCard(row: PersonalRow, model: ArchiveBrowserModel) {
    Card(Modifier.fillMaxWidth().testTag("personal:${row.id.namespace.value}:${row.id.sourceKey}")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ArchiveCoverRow(artwork = { modifier ->
                ArchiveArtwork(
                    row.linked?.programme ?: row.title, modifier.testTag("archive-personal-art"),
                    row.linked?.artworkProgramme ?: row.id.takeIf { row.history == null }, row.linked?.artworkRef,
                )
            }) {
                Text(row.linked?.entry?.title ?: row.title, style = MaterialTheme.typography.titleMedium)
            }
            row.history?.let { HistoryMark(it) }
            val linked = row.linked
            if (linked == null || (row.history != null && !linked.hasMp3)) {
                Text(stringResource(if (row.history == null) R.string.library_favourite_unavailable else R.string.library_episode_unavailable))
            }
            if (linked != null) {
                TextButton(onClick = { model.open(linked) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.library_open))
                }
            }
            TextButton(onClick = { model.removePersonal(row) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (row.history == null) R.string.library_remove_favourite else R.string.library_remove_history_entry))
            }
        }
    }
}

@Composable
private fun HistoryMark(history: ListeningHistory) {
    if (history.completed) Text(stringResource(R.string.library_completed))
    else if (history.positionMs > 0) Text(stringResource(R.string.library_saved_position, formatDuration(history.positionMs / 1_000)))
}

@Composable
private fun Body(content: @Composable () -> Unit) {
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun Section(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
private fun LinkAction(model: ArchiveBrowserModel) {
    FilledTonalButton({ model.openLink() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        ArchiveGlyph(R.drawable.prp_link, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Text(stringResource(R.string.archive_add_link), Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun IndexCard(state: ArchiveBrowserState, model: ArchiveBrowserModel) {
    val status = state.status
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
             Text(stringResource(when (status?.coverage) {
                IndexCoverage.PARTIAL -> R.string.archive_index_partial
                IndexCoverage.COMPLETE -> R.string.archive_index_complete
                IndexCoverage.UNINDEXED -> R.string.archive_index_unindexed
                null -> if (state.loading) R.string.archive_index_loading else R.string.archive_index_unknown
            }))
            if (status != null) {
                val counts = status.counts
                Text(stringResource(R.string.archive_counts, counts.stations, counts.programmes, counts.episodes))
                status.inventory?.let {
                    Text(stringResource(R.string.archive_inventory, it.directories, it.touched, it.programmes, it.completed,
                        (it.programmes - it.completed).coerceAtLeast(0), it.gaps))
                    Text(stringResource(R.string.archive_pending_pages, it.pending, it.gaps))
                    Text(stringResource(R.string.archive_inventory_locators, it.references, counts.episodes))
                    if (it.supplementalPending > 0)
                        Text(stringResource(R.string.archive_startup_supplemental, it.supplementalPending))
                    if (it.missing > 0 || it.unsupported > 0)
                        Text(stringResource(R.string.archive_missing_media, it.missing, it.unsupported))
                }
                val observed = status.lastObservedAt ?: status.lastCompleteAt
                Text(if (observed == null) stringResource(R.string.archive_no_freshness)
                else stringResource(R.string.archive_freshness, formatInstant(observed)))
                if (status.skippedListings > 0) {
                    Text(stringResource(R.string.archive_skipped, status.skippedListings))
                }
                SourceError(status)
            }
            if (state.workError) Text(stringResource(R.string.archive_work_error), color = MaterialTheme.colorScheme.error)
            if (state.startupRecovery) Text(stringResource(R.string.archive_startup_partial))
            val retry = status?.failure != null || state.workError || state.startupRecovery ||
                (status?.skippedListings ?: 0) > 0
            val pending = status?.checkpoint != null || state.discoveryPaused
            if (state.work == null) {
                FilledTonalButton(model::discover, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("archive-recover-index")) {
                    Text(stringResource(when {
                        retry -> R.string.archive_retry
                        pending -> R.string.archive_continue
                        else -> R.string.archive_discover
                    }))
                }
            }
        }
    }
}

@Composable
private fun SourceError(status: IndexStatus?) {
    val failure = status?.failure ?: return
    Text(
        stringResource(when (failure) {
            SourceFailure.OFFLINE -> R.string.archive_offline
            SourceFailure.TIMEOUT -> R.string.archive_timeout
            SourceFailure.RATE_LIMITED -> R.string.archive_rate_limit
            SourceFailure.TEMPORARILY_UNAVAILABLE -> R.string.archive_temporary
            SourceFailure.NOT_AUTHORIZED -> R.string.archive_denied
            SourceFailure.INVALID_METADATA -> R.string.archive_bad_metadata
            SourceFailure.REVISION_CHANGED, SourceFailure.COVERAGE_MISMATCH, SourceFailure.CURSOR_CYCLE ->
                R.string.archive_changed
        }),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error,
    )
    status.retryNotBefore?.let { Text(stringResource(R.string.archive_retry_after, formatInstant(it))) }
}

@Composable
private fun StatusErrors(state: ArchiveBrowserState, model: ArchiveBrowserModel) {
    if (state.loading) {
        Text(
            stringResource(R.string.archive_loading),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    } else if (state.listError) {
        Text(stringResource(R.string.archive_load_error), color = MaterialTheme.colorScheme.error)
        TextButton(model::retryLoad, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.archive_retry)) }
    }
}

@Composable
private fun EmptyList(state: ArchiveBrowserState) {
    @StringRes val label = when (state.route.kind) {
        ArchiveScreenKind.HOME, ArchiveScreenKind.CATALOGUE -> R.string.archive_empty_stations
        ArchiveScreenKind.STATION -> R.string.archive_empty_programmes
        ArchiveScreenKind.PROGRAMME -> when {
            state.programmeImport?.let { it.complete && it.status.inventory?.reportedArticles == 0 } == true ->
                R.string.archive_empty_programme_confirmed
            state.programmeImport?.let { it.status.committedPages == 0L && it.status.failure == null } == true ->
                R.string.archive_programme_not_fetched
            else -> R.string.archive_empty_episodes
        }
        ArchiveScreenKind.SEARCH -> if (state.query.isBlank()) return else R.string.archive_empty_search
        else -> return
    }
    Text(stringResource(label))
    if (state.route == ArchiveRoute.Search && state.status?.coverage != IndexCoverage.COMPLETE) {
        Text(stringResource(R.string.archive_partial_search))
    }
}

@StringRes
private fun ArchiveRow.mediaLabel(): Int = when {
    hasMp3 -> R.string.archive_mp3
    ((entry as? Episode)?.media as? ArchiveMedia.Unavailable)?.reason in setOf(Unavailability.UNSUPPORTED_LOCATOR, Unavailability.AMBIGUOUS_RECORDINGS) ->
        R.string.archive_unsupported_locator
    else -> R.string.archive_no_mp3
}

@Composable
private fun CatalogueRow(row: ArchiveRow, model: ArchiveBrowserModel) {
    Card(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(role = Role.Button) { model.open(row) }.testTag("row:${row.key.id.sourceKey}"),
    ) {
        Box(Modifier.padding(13.dp)) {
            ArchiveCoverRow(
                coverSize = if (row.key.kind == EntryKind.STATION) 64.dp else LocalArchiveCoverSize.current,
                artwork = { modifier -> ArchiveEntryArtwork(row, modifier.testTag("archive-row-art")) },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(row.key.kind.label()), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(row.entry.title, style = MaterialTheme.typography.titleMedium)
                    row.station?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (row.entry is Episode) {
                        row.programme?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        Text(row.entry.broadcastTime?.local?.let(::formatLocal) ?: stringResource(R.string.archive_date_unknown),
                            style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(row.mediaLabel()), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeDetail(
    row: ArchiveRow,
    playback: ArchivePlayerController?,
    player: ArchivePlayerState,
    history: ListeningHistory?,
    openPlayer: () -> Unit,
) {
    val episode = row.entry as? Episode ?: return
    Box(Modifier.fillMaxWidth().testTag("archive-episode-cover-area"), contentAlignment = Alignment.Center) {
        ArchiveArtwork(row.programme ?: episode.title, Modifier.size(LocalArchiveCoverSize.current).testTag("archive-episode-art"), episode.programme, row.artworkRef)
    }
    Section(episode.title)
    history?.let { HistoryMark(it) }
    row.station?.let { Text(it) }
    row.programme?.let { Text(it) }
    Text(episode.broadcastTime?.local?.let(::formatLocal) ?: stringResource(R.string.archive_date_unknown))
    episode.durationSeconds?.let { Text(stringResource(R.string.archive_duration, formatDuration(it))) }
    val presenters = episode.presenters
    if (presenters.isNotEmpty()) Text(stringResource(R.string.archive_presenters, presenters.joinToString(", ")))
    Text(stringResource(row.mediaLabel()))
    if (row.hasMp3) {
        val active = player.episodeId == episode.id.sourceKey
        Button(
            onClick = {
                when {
                    !active || player.phase == PlayerPhase.ENDED -> {
                        playback?.play(episode.id.sourceKey)
                        openPlayer()
                    }
                    player.phase == PlayerPhase.ERROR -> openPlayer()
                    else -> playback?.toggle()
                }
            },
            enabled = player.connected,
            modifier = Modifier.heightIn(min = 48.dp).testTag("playback-entry"),
        ) {
            val label = when {
                active && player.phase == PlayerPhase.ERROR -> R.string.player_title
                active && player.playRequested && player.phase != PlayerPhase.ENDED -> R.string.player_pause
                else -> R.string.archive_play
            }
            Text(stringResource(label))
        }
        if (player.connectionFailed && playback != null) {
            Text(stringResource(R.string.player_connection_error), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = playback::connect) { Text(stringResource(R.string.archive_retry)) }
        }
    }
}

@Composable
private fun ImportForm(state: ArchiveBrowserState, model: ArchiveBrowserModel) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    Text(stringResource(R.string.archive_link_description))
    OutlinedTextField(
        value = state.importText,
        onValueChange = { model.setLinkText(it) },
        enabled = state.work != ArchiveWork.IMPORT,
        modifier = Modifier.fillMaxWidth().testTag("archive-link"),
        label = { Text(stringResource(R.string.archive_link_field)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus(); keyboard?.hide() }),
        isError = state.linkError,
    )
    if (state.linkError) Text(stringResource(R.string.archive_link_invalid), color = MaterialTheme.colorScheme.error)
    state.preview?.let { link ->
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Section(stringResource(R.string.archive_link_preview))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (link.isEpisode) R.string.archive_episode else R.string.archive_programme))
                    Text(link.station)
                }
                Text(link.url)
                Text(stringResource(if (link.isEpisode) R.string.archive_link_episode_only else R.string.archive_link_all_pages))
                if (state.importStatus == null || state.importStatus.committedPages == 0L) {
                    Text(stringResource(R.string.archive_link_explain))
                }
            }
        }
        SourceError(state.importStatus)
        if (state.importError) Text(stringResource(R.string.archive_link_not_added), color = MaterialTheme.colorScheme.error)
        Button(
            model::confirmImport, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("confirm-link"),
            enabled = state.work != ArchiveWork.IMPORT,
        ) {
            Text(stringResource(if (state.importError || state.importStatus?.failure != null) R.string.archive_retry else R.string.archive_link_confirm))
        }
    }
}

@StringRes
private fun EntryKind.label(): Int = when (this) {
    EntryKind.STATION -> R.string.archive_station
    EntryKind.PROGRAMME -> R.string.archive_programme
    EntryKind.EPISODE -> R.string.archive_episode
}

private val Polish = Locale.forLanguageTag("pl-PL")
private val formatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Polish)
private fun formatLocal(date: LocalDateTime): String = date.format(formatter)
private fun formatInstant(instant: Instant): String = formatLocal(LocalDateTime.ofInstant(instant, ZoneId.systemDefault()))
internal fun formatDuration(seconds: Long): String =
    String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
