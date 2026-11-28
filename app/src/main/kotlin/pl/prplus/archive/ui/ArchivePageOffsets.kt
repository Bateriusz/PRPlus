package pl.prplus.archive.ui

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle

/** Keep revisitable pages, not an unbounded key for every programme ever visited. */
internal class ArchivePageOffsets(private val saved: SavedStateHandle) {
    private val remembered = linkedMapOf<String, Int>()

    init {
        val previous = saved.get<Bundle>(STORAGE_KEY)
        previous?.getStringArrayList(ORDER).orEmpty().takeLast(LIMIT).forEach { id ->
            val offset = previous?.getInt(id) ?: 0
            if (offset > 0) remembered[id] = offset
        }
        // Older app builds persisted independent offset entries on the handle.
        // Consolidate them without keeping tombstone keys in the next bundle.
        for (old in saved.keys().filter { it.startsWith("offset:") }) {
            val offset = saved.remove<Int>(old) ?: continue
            if (offset > 0) {
                val name = old.removePrefix("offset:")
                val route = if (ArchiveTab.entries.any { name.startsWith("${it.name}:") }) name else "${ArchiveTab.HOME.name}:$name"
                remembered.putIfAbsent(route, offset)
            }
        }
        trim()
        publish()
    }

    fun get(tab: ArchiveTab, route: ArchiveRoute): Int = remembered[idFor(tab, route)] ?: 0

    fun put(tab: ArchiveTab, route: ArchiveRoute, offset: Int) {
        val id = idFor(tab, route)
        remembered.remove(id)
        if (offset > 0) remembered[id] = offset
        trim()
        publish()
    }

    private fun trim() {
        while (remembered.size > LIMIT) remembered.remove(remembered.keys.first())
    }

    private fun publish() {
        saved[STORAGE_KEY] = Bundle().apply {
            putStringArrayList(ORDER, ArrayList(remembered.keys))
            remembered.forEach { (key, offset) -> putInt(key, offset) }
        }
    }

    private fun idFor(tab: ArchiveTab, route: ArchiveRoute) = "${tab.name}:${route.key}"

    companion object {
        const val LIMIT = 64
        const val STORAGE_KEY = "archive-page-offsets"
        const val ORDER = "order"
    }
}
