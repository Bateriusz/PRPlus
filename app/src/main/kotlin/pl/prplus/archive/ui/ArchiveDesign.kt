package pl.prplus.archive.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onVisibilityChanged
import pl.prplus.archive.R
import pl.prplus.archive.artwork.LocalArchiveArtwork
import pl.prplus.archive.artwork.PublisherArtwork
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.ui.theme.Appearance
import pl.prplus.archive.ui.theme.SignalRed
import java.util.Locale

@Composable
internal fun ArchiveGlyph(@DrawableRes icon: Int, @StringRes label: Int? = null, tint: Color = MaterialTheme.colorScheme.onSurface) {
    Icon(painterResource(icon), label?.let { stringResource(it) }, Modifier.size(22.dp), tint = tint)
}

@Composable
internal fun ArchiveHeader(
    title: String,
    branded: Boolean,
    search: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onSearch: () -> Unit,
) {
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val legacyToolbar = LocalTextToolbar.current
    val editMenu = LocalSearchTextMenu.current
    fun finishSearchEditing() {
        editMenu?.focusChanged(false)
        focus.clearFocus(force = true)
        legacyToolbar.hide()
        keyboard?.hide()
    }
    Surface(color = MaterialTheme.colorScheme.background) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .heightIn(min = 62.dp).padding(horizontal = if (branded) 16.dp else 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!branded) {
                IconButton(onClick = {
                    if (search) finishSearchEditing() else keyboard?.hide()
                    onBack()
                }, modifier = Modifier.testTag("archive-back")) {
                    ArchiveGlyph(R.drawable.prp_back, R.string.archive_back)
                }
            }
            if (search) {
                val label = stringResource(R.string.archive_search_input)
                DisposableEffect(editMenu, legacyToolbar, keyboard) {
                    editMenu?.attach()
                    onDispose {
                        editMenu?.detach()
                        legacyToolbar.hide()
                        keyboard?.hide()
                    }
                }
                TextField(
                    value = query,
                    onValueChange = onQuery,
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(26.dp)).focusRequester(requester)
                        .onFocusChanged {
                            editMenu?.focusChanged(it.isFocused)
                            if (!it.isFocused) legacyToolbar.hide()
                        }.testTag("archive-query")
                        .semantics { contentDescription = label },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.archive_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { finishSearchEditing() }),
                )
                LaunchedEffect(Unit) { if (query.isBlank()) requester.requestFocus() }
            } else if (branded) {
                Row(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black)
                    Box(Modifier.padding(start = 4.dp).size(7.dp).background(SignalRed, CircleShape))
                }
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    IconButton(onClick = onSettings, modifier = Modifier.testTag("archive-settings")) {
                        ArchiveGlyph(R.drawable.prp_settings, R.string.archive_settings)
                    }
                }
                Surface(shape = CircleShape, color = SignalRed) {
                    IconButton(onClick = onSearch, modifier = Modifier.testTag("archive-search")) {
                        ArchiveGlyph(R.drawable.prp_search, R.string.archive_search, Color.White)
                    }
                }
            } else {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (title.isNotBlank()) IconButton(onClick = onSearch, modifier = Modifier.testTag("archive-search")) {
                    ArchiveGlyph(R.drawable.prp_search, R.string.archive_search)
                }
            }
        }
    }
}

@Composable
internal fun ArchiveTabBar(active: ArchiveTab, select: (ArchiveTab) -> Unit) {
    val selected = MaterialTheme.colorScheme.primaryContainer
    val onSelected = MaterialTheme.colorScheme.onPrimaryContainer
    val idle = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp, end = 8.dp, bottom = 5.dp)
            .testTag("archive-tabs"),
    ) {
        Row(Modifier.fillMaxWidth().selectableGroup().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            ArchiveTab.entries.forEach { tab ->
                val chosen = active == tab
                Column(
                    Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(18.dp))
                        .background(if (chosen) selected else Color.Transparent)
                        .selectable(chosen, onClick = { select(tab) }, role = Role.Tab)
                        .testTag("archive-tab-${tab.name.lowercase(Locale.ROOT)}").padding(horizontal = 2.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    ArchiveGlyph(tab.icon(), tint = if (chosen) onSelected else idle)
                    Text(stringResource(tab.label()), color = if (chosen) onSelected else idle, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@DrawableRes
private fun ArchiveTab.icon() = when (this) {
    ArchiveTab.HOME -> R.drawable.prp_home
    ArchiveTab.CATALOGUE -> R.drawable.prp_catalogue
    ArchiveTab.FAVOURITES -> R.drawable.prp_heart
    ArchiveTab.HISTORY -> R.drawable.prp_history
}

@StringRes
private fun ArchiveTab.label() = when (this) {
    ArchiveTab.HOME -> R.string.archive_tab_home
    ArchiveTab.CATALOGUE -> R.string.archive_tab_catalogue
    ArchiveTab.FAVOURITES -> R.string.archive_tab_favourites
    ArchiveTab.HISTORY -> R.string.archive_tab_history
}

@Composable
internal fun AppearanceCard(mode: Appearance, set: (Appearance) -> Unit) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.archive_appearance), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.archive_appearance_summary), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Appearance.entries.forEach { appearance ->
            val label = stringResource(when (appearance) {
                Appearance.SYSTEM -> R.string.archive_theme_system
                Appearance.DARK -> R.string.archive_theme_dark
                Appearance.LIGHT -> R.string.archive_theme_light
            })
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .selectable(appearance == mode, onClick = { set(appearance) }, role = Role.RadioButton)
                    .testTag("appearance-${appearance.name.lowercase(Locale.ROOT)}").padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RadioButton(selected = appearance == mode, onClick = null)
                Text(label)
            }
        }
    }
}

private val coverPalettes = listOf(
    Color(0xFF482938) to Color(0xFF883C55),
    Color(0xFF24374F) to Color(0xFF3D6285),
    Color(0xFF193C41) to Color(0xFF2E726B),
    Color(0xFF482A1E) to Color(0xFF835A2D),
    Color(0xFF34304C) to Color(0xFF695278),
    Color(0xFF343A24) to Color(0xFF646D3A),
)

/** A stable-sized original fallback underneath optional programme-specific raster artwork. */
@Composable
internal fun ArchiveArtwork(
    title: String, modifier: Modifier = Modifier, showMonogram: Boolean = true,
    programme: ArchiveId? = null, fit: Boolean = false, showCredit: Boolean = false,
) {
    val remoteSupported = programme != null && LocalArchiveArtwork.current?.sourceAvailable == true
    var pixels by remember { mutableIntStateOf(0) }
    var visible by remember { androidx.compose.runtime.mutableStateOf(false) }
    val visibility = if (!remoteSupported) Modifier else Modifier
        .onSizeChanged { pixels = maxOf(it.width, it.height) }
        .onVisibilityChanged(minDurationMs = 90, minFractionVisible = .20f) { visible = it }
    val (dark, colour) = coverPalettes[(title.hashCode() and Int.MAX_VALUE) % coverPalettes.size]
    val initial = title.firstOrNull(Char::isLetterOrDigit)?.uppercaseChar()?.toString()
    Box(
        modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(listOf(colour, dark)))
            .then(visibility),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val d = size.minDimension
            val outer = Offset(d * .78f, d * .22f)
            for (radius in listOf(.22f, .31f, .40f)) {
                drawCircle(Color.White.copy(alpha = .15f), d * radius, outer, style = Stroke(d * .009f))
            }
            val bass = listOf(.12f, .21f, .32f, .25f, .40f, .27f, .19f, .12f)
            for ((i, amplitude) in bass.withIndex()) {
                val x = d * (.10f + i * .105f)
                drawLine(Color.White.copy(alpha = .15f), Offset(x, d * .89f), Offset(x, d * (.89f - amplitude)),
                    d * .028f, cap = StrokeCap.Round)
            }
        }
        if (showMonogram && initial != null) Text(
            initial, color = Color.White,
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
        if (remoteSupported) PublisherArtwork(programme, pixels, visible, Modifier.matchParentSize(), fit, showCredit)
    }
}

@Composable
internal fun StationChips(
    stations: List<ArchiveRow>,
    scroll: LazyListState,
    active: String? = null,
    catalogue: Boolean = false,
    select: (ArchiveRow?) -> Unit,
) {
    if (stations.isEmpty()) return
    LazyRow(
        Modifier.fillMaxWidth().testTag("archive-station-chips"),
        state = scroll,
        contentPadding = PaddingValues(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (catalogue) item("all") {
            FilterChip(active == null, onClick = { select(null) },
                label = { Text(stringResource(R.string.archive_all_stations)) }, modifier = Modifier.heightIn(min = 48.dp))
        }
        items(stations, key = { it.key.id.sourceKey }) { station ->
            FilterChip(active == station.key.id.sourceKey, onClick = { select(station) },
                label = { Text(station.entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("station-chip:${station.key.id.sourceKey}"))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeaturedEpisode(
    row: ArchiveRow,
    resumed: Boolean,
    favourite: Boolean?,
    open: () -> Unit,
    play: (() -> Unit)?,
    onFavourite: () -> Unit,
) {
    val episode = row.entry as Episode
    Card(
        Modifier.fillMaxWidth().testTag("archive-featured"),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ArchiveArtwork(row.programme ?: episode.title, Modifier.weight(.36f), programme = episode.programme)
                Column(Modifier.weight(.64f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(if (resumed) R.string.archive_continue_listening else R.string.archive_featured),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                    Text(episode.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        maxLines = 3, overflow = TextOverflow.Ellipsis)
                    (row.programme ?: row.station)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    episode.durationSeconds?.let {
                        Text(stringResource(R.string.archive_duration, formatDuration(it)), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (play != null) Button(play, Modifier.heightIn(min = 48.dp).testTag("featured-play")) {
                    ArchiveGlyph(R.drawable.prp_play, tint = MaterialTheme.colorScheme.onPrimary)
                    Text(stringResource(if (resumed) R.string.archive_continue_listening else R.string.archive_play))
                }
                OutlinedButton(open, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.archive_open_episode)) }
                favourite?.let {
                    TextButton(onFavourite, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(if (it) R.string.library_remove_favourite else R.string.library_add_favourite))
                    }
                }
            }
        }
    }
}

internal data class ShelfTile(
    val id: String, val title: String, val artTitle: String, val note: String?, val programme: ArchiveId?,
    val open: () -> Unit,
)

@Composable
internal fun ArtworkShelf(title: String, tag: String, scroll: LazyListState, tiles: List<ShelfTile>) {
    if (tiles.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 18.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val width = (maxWidth * .43f).coerceIn(118.dp, 180.dp)
            LazyRow(
                modifier = Modifier.fillMaxWidth().testTag("shelf:$tag"),
                state = scroll,
                contentPadding = PaddingValues(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(tiles, key = { it.id }) { tile ->
                    Column(
                        Modifier.width(width)
                            .clip(RoundedCornerShape(15.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .clickable(onClick = tile.open, role = Role.Button).testTag("tile:${tile.id}").padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        ArchiveArtwork(tile.artTitle, Modifier.fillMaxWidth(), programme = tile.programme)
                        Text(tile.title, style = MaterialTheme.typography.titleSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        tile.note?.let { note -> Text(note, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
    }
}
