package pl.prplus.archive.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.unit.dp
import pl.prplus.archive.R
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.IndexCoverage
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
) {
    val state by model.state.collectAsState()
    val holder = rememberSaveableStateHolder()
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
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    BackHandler(state.route != ArchiveRoute.Home, model::back)
    val screenTitle = when (state.route.kind) {
        ArchiveScreenKind.HOME -> stringResource(R.string.archive_title)
        ArchiveScreenKind.SEARCH -> stringResource(R.string.archive_search)
        ArchiveScreenKind.IMPORT -> stringResource(R.string.archive_add_link)
        ArchiveScreenKind.STATION -> stringResource(R.string.archive_programmes)
        ArchiveScreenKind.PROGRAMME -> stringResource(R.string.archive_episodes)
        ArchiveScreenKind.EPISODE -> stringResource(R.string.archive_episode)
        ArchiveScreenKind.FAVOURITES -> stringResource(R.string.library_favourites)
        ArchiveScreenKind.HISTORY -> stringResource(R.string.library_history)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(screenTitle, Modifier.semantics { heading() }) },
                navigationIcon = {
                    if (state.route != ArchiveRoute.Home) {
                        TextButton(onClick = model::back, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.archive_back))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (player.episodeId != null && playback != null) {
                ArchiveMiniPlayer(player, playback, open = { fullPlayer = true })
            }
        },
    ) { padding ->
        holder.SaveableStateProvider("${state.route.key}:${state.offset}") {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).imePadding().testTag("archive-screen"),
                state = rememberLazyListState(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item("top-space") { Column(Modifier.padding(top = 2.dp)) {} }
                if (state.route.kind == ArchiveScreenKind.HOME) {
                    item("home-menu") {
                        Body {
                            Button(model::search, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.archive_search))
                            }
                            LinkAction(model)
                            if (model.hasLibrary) {
                                FilledTonalButton(model::favourites, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.library_favourites))
                                }
                                FilledTonalButton(model::listeningHistory, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.library_history))
                                }
                            }
                        }
                    }
                }
                if (state.route.kind == ArchiveScreenKind.SEARCH) {
                    item("search-menu") {
                        Body {
                            OutlinedTextField(
                                value = state.query,
                                onValueChange = model::setQuery,
                                label = { Text(stringResource(R.string.archive_search_input)) },
                                modifier = Modifier.fillMaxWidth().testTag("archive-query"),
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }),
                            )
                            Text(stringResource(R.string.archive_search_hint))
                            LinkAction(model)
                        }
                    }
                }
                if (state.work != null) {
                    item("foreground-progress") {
                        Body {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            val message = if (state.work == ArchiveWork.IMPORT) R.string.archive_import_progress
                            else R.string.archive_progress
                            val progressText = if (state.work == ArchiveWork.IMPORT) stringResource(message, state.progress)
                            else stringResource(message, state.progress, ArchiveBrowserModel.REQUEST_BATCH)
                            Text(
                                progressText,
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            TextButton(model::pauseNetworkWork, Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.archive_stop))
                            }
                        }
                    }
                }
                if (state.route in listOf(ArchiveRoute.Home, ArchiveRoute.Search)) {
                    item("index") { Body { IndexCard(state, model, compact = state.route == ArchiveRoute.Search) } }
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
                            }
                            if (state.detail == null && !state.loading && !state.listError) {
                                Text(stringResource(R.string.archive_not_found))
                            }
                        }
                    }
                    else -> {
                        if (state.route.kind == ArchiveScreenKind.STATION ||
                            state.route.kind == ArchiveScreenKind.PROGRAMME ||
                            state.route.kind == ArchiveScreenKind.HOME
                        ) item("collection-title") {
                            Body {
                                when (state.route.kind) {
                                    ArchiveScreenKind.HOME -> Section(stringResource(R.string.archive_stations))
                                    else -> state.detail?.let {
                                        Section(it.entry.title)
                                        it.station?.let { x -> Text(x) }
                                    }
                                }
                                LibraryError(state, model)
                                state.favourite?.let { favourite ->
                                    TextButton(onClick = model::toggleFavourite, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(if (favourite) R.string.library_remove_favourite else R.string.library_add_favourite))
                                    }
                                }
                                state.programmeImport?.let { imported ->
                                    Text(stringResource(R.string.archive_programme_episode_count, imported.indexedEpisodes))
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
                                if (state.continuationLink != null) {
                                    FilledTonalButton(
                                        model::continueImport, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                        enabled = state.work == null,
                                    ) {
                                        Text(stringResource(R.string.archive_continue_link))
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
                if (state.route == ArchiveRoute.Home) {
                    item("independent") {
                        Body {
                            HorizontalDivider()
                            Text(stringResource(R.string.unofficial_notice), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item("bottom-space") { Column(Modifier.padding(bottom = 14.dp)) {} }
            }
        }
    }
}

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
            Text(row.linked?.entry?.title ?: row.title, style = MaterialTheme.typography.titleMedium)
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
        Text(stringResource(R.string.archive_add_link))
    }
}

@Composable
private fun IndexCard(state: ArchiveBrowserState, model: ArchiveBrowserModel, compact: Boolean) {
    val status = state.status
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!compact) Section(stringResource(R.string.archive_index_title))
            Text(stringResource(when (status?.coverage) {
                IndexCoverage.PARTIAL -> R.string.archive_index_partial
                IndexCoverage.COMPLETE -> R.string.archive_index_complete
                IndexCoverage.UNINDEXED -> R.string.archive_index_unindexed
                null -> if (state.loading) R.string.archive_index_loading else R.string.archive_index_unknown
            }))
            if (status != null) {
                val counts = status.counts
                if (!compact) Text(stringResource(R.string.archive_counts, counts.stations, counts.programmes, counts.episodes))
                val observed = status.lastObservedAt ?: status.lastCompleteAt
                Text(if (observed == null) stringResource(R.string.archive_no_freshness)
                else stringResource(R.string.archive_freshness, formatInstant(observed)))
                if (status.skippedListings > 0) {
                    Text(stringResource(R.string.archive_skipped, status.skippedListings))
                }
                SourceError(status)
            }
            if (state.workError) Text(stringResource(R.string.archive_work_error), color = MaterialTheme.colorScheme.error)
            FilledTonalButton(model::discover, Modifier.fillMaxWidth().heightIn(min = 48.dp), enabled = state.work == null) {
                Text(stringResource(when {
                    status?.failure != null || state.workError -> R.string.archive_retry
                    status?.checkpoint != null -> R.string.archive_continue
                    else -> R.string.archive_discover
                }))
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
        ArchiveScreenKind.HOME -> R.string.archive_empty_stations
        ArchiveScreenKind.STATION -> R.string.archive_empty_programmes
        ArchiveScreenKind.PROGRAMME -> R.string.archive_empty_episodes
        ArchiveScreenKind.SEARCH -> if (state.query.isBlank()) return else R.string.archive_empty_search
        else -> return
    }
    Text(stringResource(label))
    if (state.route == ArchiveRoute.Search && state.status?.coverage != IndexCoverage.COMPLETE) {
        Text(stringResource(R.string.archive_partial_search))
    }
}

@Composable
private fun CatalogueRow(row: ArchiveRow, model: ArchiveBrowserModel) {
    Card(
        Modifier.fillMaxWidth().heightIn(min = 52.dp)
            .clickable(role = Role.Button) { model.open(row) }.testTag("row:${row.key.id.sourceKey}"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(row.key.kind.label()), style = MaterialTheme.typography.labelLarge)
            Text(row.entry.title, style = MaterialTheme.typography.titleMedium)
            row.station?.let { Text(it) }
            if (row.entry is Episode) {
                row.programme?.let { Text(it) }
                Text(row.entry.broadcastTime?.local?.let(::formatLocal) ?: stringResource(R.string.archive_date_unknown))
                Text(stringResource(if (row.hasMp3) R.string.archive_mp3 else R.string.archive_no_mp3))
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
    Section(episode.title)
    history?.let { HistoryMark(it) }
    row.station?.let { Text(it) }
    row.programme?.let { Text(it) }
    Text(episode.broadcastTime?.local?.let(::formatLocal) ?: stringResource(R.string.archive_date_unknown))
    episode.durationSeconds?.let { Text(stringResource(R.string.archive_duration, formatDuration(it))) }
    val presenters = episode.presenters
    if (presenters.isNotEmpty()) Text(stringResource(R.string.archive_presenters, presenters.joinToString(", ")))
    Text(stringResource(if (row.hasMp3) R.string.archive_mp3 else R.string.archive_no_mp3))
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
            enabled = state.work == null,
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
private fun formatDuration(seconds: Long): String =
    String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
