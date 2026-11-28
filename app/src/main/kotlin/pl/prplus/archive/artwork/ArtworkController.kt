package pl.prplus.archive.artwork

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ArtworkBackfill
import pl.prplus.archive.catalog.ArtworkCatalogueChanges
import pl.prplus.archive.catalog.EntryKey
import pl.prplus.archive.catalog.EntryKind
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.catalog.programmeArtworkPath
import java.io.File

internal data class ArtworkConfiguration(
    val access: ArtworkAccess = ArtworkAccess.Disabled,
    val transport: ArtworkTransport = ArtworkHttp(),
    val catalogue: PublicRadioArchive = PublicRadioArchive(),
    val scopeName: String = "programme-artwork",
)

internal data class ArtworkViewState(
    val sourceAvailable: Boolean = false,
    val enabled: Boolean = false,
    val consentReady: Boolean = false,
    val foreground: Boolean = false,
    val revision: Long = 0,
    val scan: ArtworkBackfill? = null,
    val scanning: Boolean = false,
    val clearing: Boolean = false,
    val localFailure: Boolean = false,
)

internal class ArtworkController(
    context: Context,
    private val repository: ArchiveRepository,
    private val config: ArtworkConfiguration,
) : ViewModel() {
    private val access = config.access
    val sourceAvailable: Boolean get() = access.sourceAvailable
    private var prefs: SharedPreferences? = null // preloaded on IO, published on the main thread
    private val loader = ArtworkLoader({ File(context.cacheDir, config.scopeName) }, config.transport)
    private val mutable = MutableStateFlow(ArtworkViewState(sourceAvailable = access.sourceAvailable))
    val state = mutable.asStateFlow()
    private var scanJob: Job? = null

    init {
        if (access.sourceAvailable) viewModelScope.launch {
            ArtworkCatalogueChanges.revision.drop(1).collect { mutable.update { it.copy(revision = it.revision + 1) } }
        }
        if (access.sourceAvailable) viewModelScope.launch {
            guarded {
                val prepared = withContext(Dispatchers.IO) {
                    val store = context.getSharedPreferences(config.scopeName, Context.MODE_PRIVATE)
                    store to store.getBoolean("consented", false)
                }
                prefs = prepared.first
                loader.setEnabled(prepared.second)
                mutable.update { it.copy(enabled = prepared.second, consentReady = true) }
                mutable.update { it.copy(scan = repository.artworkScan(PublicRadioArchive.NAMESPACE)) }
            }
        }
    }

    fun foreground(visible: Boolean) {
        loader.setForeground(visible)
        mutable.update { it.copy(foreground = visible) }
        if (!visible) {
            cancelScan()
            viewModelScope.launch { loader.cancelPending() }
        }
    }

    fun enabled(enabled: Boolean) {
        val store = prefs ?: return
        val allowed = enabled && access.sourceAvailable
        loader.setEnabled(allowed)
        // The loaded preference changes in memory before this UI action returns.
        // Android owns the asynchronous disk write across ViewModel teardown.
        store.edit { putBoolean("consented", allowed) }
        mutable.update { it.copy(enabled = allowed, revision = it.revision + 1, localFailure = false) }
        if (!allowed) {
            cancelScan()
            viewModelScope.launch { loader.cancelPending() }
        }
    }

    fun clear() {
        if (mutable.value.clearing) return
        mutable.update { it.copy(clearing = true, revision = it.revision + 1) }
        val removal = ArtworkCacheRemovals.start(config.scopeName, loader::clear)
        viewModelScope.launch {
            try { guarded { removal.await() } }
            finally { mutable.update { it.copy(clearing = false, revision = it.revision + 1) } }
        }
    }

    fun refresh() {
        val prior = mutable.value
        if (!prior.enabled || !prior.foreground || prior.scanning || prior.clearing) return
        mutable.update { it.copy(scanning = true, localFailure = false) }
        scanJob = viewModelScope.launch {
            try {
                guarded {
                    // Explicit re-scan also revalidates cached bytes if a publisher
                    // reuses a locator; continue/resume does not repeatedly clear.
                    if (prior.scan?.complete == true) loader.clear()
                    val scan = config.catalogue.refreshArtwork(repository, restart = prior.scan?.complete == true)
                    mutable.update { it.copy(scan = scan, revision = it.revision + 1) }
                }
            } finally {
                // A committed prefix also remains visible after cancellation.
                try {
                    withContext(NonCancellable) {
                        guarded {
                            val scan = repository.artworkScan(PublicRadioArchive.NAMESPACE)
                            mutable.update { it.copy(scan = scan, revision = it.revision + 1) }
                        }
                    }
                } finally { mutable.update { it.copy(scanning = false) } }
            }
        }
    }

    fun cancelScan() { scanJob?.cancel() }

    suspend fun bitmap(programme: ArchiveId, pixels: Int): RenderedArtwork? {
        val before = mutable.value
        if (!before.enabled || before.clearing) return null
        return try {
            ArtworkCacheRemovals.pending(config.scopeName)?.await()
            val art = repository.artwork(programme) ?: return null
            val grant = access.authorize(art) ?: return null
            loader.load(art, grant, pixels)?.takeIf {
                mutable.value.enabled && !mutable.value.clearing && mutable.value.revision == before.revision
            }?.let { RenderedArtwork(it, grant.attribution ?: art.credit) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // a local optional art failure never hides catalogue or audio controls
        }
    }

    suspend fun officialProgramme(programme: ArchiveId): String? {
        return try {
            listOfNotNull(repository.programmeImportPath(programme), repository.artwork(programme)?.programmePath,
                repository.entry(EntryKey(EntryKind.PROGRAMME, programme))?.provenance?.catalogueRef)
                .firstOrNull { programmeArtworkPath(programme, it) && config.catalogue.previewLink("https://www.polskieradio.pl$it") != null }
                ?.let { "https://www.polskieradio.pl$it" }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

    private suspend fun guarded(action: suspend () -> Unit) {
        try { action() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { mutable.update { it.copy(localFailure = true) } }
    }

    override fun onCleared() {
        loader.close()
        // ArchiveRepository follows the existing SQLiteOpenHelper ownership rule.
        repository.close()
    }
}


/** Optional credit travels with exactly the bitmap that was actually decoded and admitted. */
internal data class RenderedArtwork(val bitmap: Bitmap, val credit: String?)

private object ArtworkCacheRemovals {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableMapOf<String, Deferred<Unit>>()

    @Synchronized fun pending(scopeName: String): Deferred<Unit>? = jobs[scopeName]

    @Synchronized fun start(scopeName: String, remove: suspend () -> Unit): Deferred<Unit> {
        val previous = jobs[scopeName]
        val next = scope.async(start = CoroutineStart.LAZY) {
            // A failed earlier removal must not prevent a new explicit attempt.
            if (previous != null) runCatching { previous.await() }
            remove()
        }
        jobs[scopeName] = next
        next.invokeOnCompletion {
            synchronized(this) {
                if (jobs[scopeName] === next) jobs.remove(scopeName)
            }
        }
        next.start()
        return next
    }
}
