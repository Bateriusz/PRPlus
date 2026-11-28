package pl.prplus.archive.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp

/** A bounded page of slots is the single source of keys for layout and restoration. */
internal class ArchiveListSlots {
    data class Slot(val key: String, val content: @Composable () -> Unit)

    val slots = mutableListOf<Slot>()

    fun item(key: String, content: @Composable () -> Unit) {
        slots += Slot(key, content)
    }

    fun <T> items(entries: List<T>, key: (T) -> String, content: @Composable (T) -> Unit) {
        entries.forEach { entry -> item(key(entry)) { content(entry) } }
    }
}

@Composable
internal fun RetainedArchiveList(
    content: ArchiveListSlots,
    waitingForHomeLibrary: Boolean,
    modifier: Modifier,
) {
    val keys = content.slots.map { it.key }
    val saved = rememberSaveable(saver = anchorSaver) { VerticalAnchor() }
    val restored = remember { saved.copy() }
    val index = keys.indexOf(restored.key)
    val lazy = remember {
        LazyListState(
            firstVisibleItemIndex = if (index >= 0) index else restored.index.coerceIn(0, keys.lastIndex.coerceAtLeast(0)),
            firstVisibleItemScrollOffset = if (index >= 0) restored.offset else 0,
        )
    }
    var anchored by remember { mutableStateOf(restored.key.isEmpty()) }
    var restoring by remember { mutableStateOf(false) }
    val observeUserDeltas = remember(lazy) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // Touch and wheel input passes through untouched. An attempted
                // navigation owns this viewport even if it hits a scroll edge.
                if (source == NestedScrollSource.UserInput && available.y != 0f) anchored = true
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(keys, waitingForHomeLibrary, anchored) {
        if (anchored) return@LaunchedEffect
        if (lazy.isScrollInProgress) {
            anchored = true
            return@LaunchedEffect
        }
        val optional = restored.key == "home-resume" || restored.key == "home-favourites"
        if (index < 0 && waitingForHomeLibrary && optional) return@LaunchedEffect
        restoring = true
        try {
            if (index >= 0) lazy.scrollToItem(index, restored.offset)
            else lazy.scrollToItem(restored.index.coerceIn(0, keys.lastIndex.coerceAtLeast(0)))
            anchored = true
        } finally {
            restoring = false
        }
    }
    LaunchedEffect(lazy) {
        // Accessibility ScrollBy and keyboard scrolling use the mutable lazy
        // scroll state but need not emit touch-drag interactions. Ignore our
        // own restore and ordinary remeasurement/key-pinning (not a scroll).
        snapshotFlow { lazy.isScrollInProgress && !restoring }.collect { if (it) anchored = true }
    }
    DisposableEffect(lazy) {
        saved.capture = { if (anchored) lazy.currentAnchor() else null }
        onDispose {
            saved.capture?.invoke()?.let(saved::update)
            saved.capture = null
        }
    }
    // Compose also key-pins an already visible entry when the personal rows
    // arrive in this mounted list. Neither layout nor saved state uses a raw
    // numeric position as the authority when the item still exists.
    LazyColumn(
        modifier = modifier.nestedScroll(observeUserDeltas),
        state = lazy,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(content.slots, key = { it.key }) { it.content() }
    }
}

private fun LazyListState.currentAnchor(): VerticalAnchor? {
    val index = firstVisibleItemIndex
    val entry = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    return VerticalAnchor(entry.key as String, index, firstVisibleItemScrollOffset)
}

private data class VerticalAnchor(var key: String = "", var index: Int = 0, var offset: Int = 0) {
    var capture: (() -> VerticalAnchor?)? = null

    fun update(other: VerticalAnchor) {
        key = other.key
        index = other.index
        offset = other.offset
    }
}

private val anchorSaver = listSaver<VerticalAnchor, Any>(
    save = {
        val measured = it.capture?.invoke() ?: it
        listOf(measured.key, measured.index, measured.offset)
    },
    restore = { VerticalAnchor(it[0] as String, it[1] as Int, it[2] as Int) },
)
