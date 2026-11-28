package pl.prplus.archive.library

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveNamespace
import pl.prplus.archive.catalog.Programme
import java.time.Clock

@Entity(tableName = "favourite_programme", primaryKeys = ["namespace", "programmeId"], indices = [Index("savedAtMs")])
internal data class FavouriteProgramme(val namespace: String, val programmeId: String, val title: String, val savedAtMs: Long) {
    fun archiveId() = ArchiveId(ArchiveNamespace(namespace), programmeId)
}

@Entity(tableName = "listening_history", primaryKeys = ["namespace", "episodeId"], indices = [Index("listenedAtMs")])
internal data class ListeningHistory(
    val namespace: String,
    val episodeId: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long?,
    val completed: Boolean,
    val listenedAtMs: Long,
) {
    fun archiveId() = ArchiveId(ArchiveNamespace(namespace), episodeId)
}

@Dao
internal interface PersonalLibraryDao {
    @Query("SELECT * FROM favourite_programme ORDER BY savedAtMs DESC, namespace, programmeId LIMIT :limit OFFSET :offset")
    suspend fun favourites(limit: Int, offset: Int): List<FavouriteProgramme>

    @Query("SELECT EXISTS(SELECT 1 FROM favourite_programme WHERE namespace = :namespace AND programmeId = :id)")
    suspend fun isFavourite(namespace: String, id: String): Boolean

    @Upsert suspend fun putFavourite(favourite: FavouriteProgramme)

    @Query("DELETE FROM favourite_programme WHERE namespace = :namespace AND programmeId = :id")
    suspend fun deleteFavourite(namespace: String, id: String)

    @Query("DELETE FROM favourite_programme")
    suspend fun clearFavourites()

    @Query("SELECT * FROM listening_history ORDER BY listenedAtMs DESC, namespace, episodeId LIMIT :limit OFFSET :offset")
    suspend fun history(limit: Int, offset: Int): List<ListeningHistory>

    @Query("SELECT * FROM listening_history WHERE namespace = :namespace AND episodeId = :id")
    suspend fun findHistory(namespace: String, id: String): ListeningHistory?

    @Upsert suspend fun saveHistory(history: ListeningHistory)

    @Query("DELETE FROM listening_history WHERE namespace = :namespace AND episodeId = :id")
    suspend fun deleteHistory(namespace: String, id: String)

    @Query("DELETE FROM listening_history")
    suspend fun clearHistory()
}

@Database(entities = [FavouriteProgramme::class, ListeningHistory::class], version = 1, exportSchema = true)
internal abstract class PersonalLibraryDatabase : RoomDatabase() {
    abstract fun library(): PersonalLibraryDao
}

internal class ListeningLease(val id: ArchiveId, title: String? = null) {
    var title: String? = title
        private set
    @Volatile var revoked = false
        private set

    @Synchronized fun revoke() { revoked = true }

    @Synchronized fun bindTitle(snapshot: String): Boolean {
        if (revoked) return false
        title = snapshot
        return true
    }

    // The short main-thread Media3 action and the erase boundary cannot interleave.
    @Synchronized fun whileValid(action: () -> Unit) {
        if (!revoked) action()
    }
}
internal data class ListeningProgress(val positionMs: Long, val durationMs: Long?, val completed: Boolean)

/** One process-wide FIFO for service saves and UI erasures; the catalogue has a different database. */
internal class PersonalLibrary(private val database: PersonalLibraryDatabase, private val clock: Clock = Clock.systemUTC()) {
    private val dao = database.library()
    private val commands = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    // A prepared selection may coexist with the current player until its pre-reset snapshot.
    private val leases = mutableSetOf<ListeningLease>() // worker only
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        for (command in commands) command()
    }

    // Reserve before any catalogue suspension. A provisional lease cannot write.
    fun reserveListening(id: ArchiveId): ListeningLease = register(ListeningLease(id))

    // An explicit Play on an already loaded item has trusted metadata synchronously.
    fun startListening(id: ArchiveId, title: String): ListeningLease = register(ListeningLease(id, title))

    private fun register(lease: ListeningLease): ListeningLease = lease.also {
        enqueue { if (!it.revoked) leases.add(it) }
    }

    suspend fun bindListening(lease: ListeningLease, title: String, restore: Boolean): ListeningHistory? = serial {
        if (lease !in leases || !lease.bindTitle(title)) return@serial null
        if (!restore) null else try {
            dao.findHistory(lease.id.namespace.value, lease.id.sourceKey)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // personal storage failure must not prevent explicitly selected audio
        }
    }

    fun record(lease: ListeningLease, progress: ListeningProgress) {
        enqueue {
            if (lease !in leases || lease.revoked) return@enqueue
            val title = lease.title ?: return@enqueue
            try {
                dao.saveHistory(
                    ListeningHistory(
                        lease.id.namespace.value, lease.id.sourceKey, title,
                        progress.positionMs, progress.durationMs, progress.completed, clock.millis(),
                    ),
                )
                changed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Storage failure must not interrupt audio or log personal data.
            }
        }
    }

    fun endListening(lease: ListeningLease) = enqueue {
        leases.remove(lease)
        lease.revoke()
    }

    fun cancelReservation(lease: ListeningLease) {
        lease.revoke()
        endListening(lease)
    }

    suspend fun favourite(id: ArchiveId) = dao.isFavourite(id.namespace.value, id.sourceKey)
    suspend fun favourites(limit: Int, offset: Int) = dao.favourites(limit, offset)
    suspend fun history(limit: Int, offset: Int) = dao.history(limit, offset)
    suspend fun history(id: ArchiveId) = serial { dao.findHistory(id.namespace.value, id.sourceKey) }

    suspend fun toggleFavourite(programme: Programme) = serial {
        val ns = programme.id.namespace.value
        val id = programme.id.sourceKey
        if (dao.isFavourite(ns, id)) dao.deleteFavourite(ns, id)
        else dao.putFavourite(FavouriteProgramme(ns, id, programme.title, clock.millis()))
        changed()
    }

    suspend fun removeFavourite(id: ArchiveId) = serial {
        dao.deleteFavourite(id.namespace.value, id.sourceKey)
        changed()
    }

    suspend fun clearFavourites() = serial { dao.clearFavourites(); changed() }

    suspend fun removeHistory(id: ArchiveId) = serial {
        leases.removeAll { if (it.id != id) false else { it.revoke(); true } }
        dao.deleteHistory(id.namespace.value, id.sourceKey)
        changed()
    }

    suspend fun clearHistory() = serial {
        leases.forEach(ListeningLease::revoke)
        leases.clear()
        dao.clearHistory()
        changed()
    }

    /** Explicitly available to tests that close and reopen the database. */
    suspend fun close() {
        commands.close()
        worker.join()
        database.close()
    }

    private fun enqueue(block: suspend () -> Unit) {
        check(commands.trySend(block).isSuccess)
    }

    private suspend fun <T> serial(block: suspend () -> T): T {
        val result = CompletableDeferred<T>()
        enqueue {
            try {
                result.complete(block())
            } catch (cancelled: CancellationException) {
                result.cancel(cancelled)
                throw cancelled
            } catch (failure: Exception) {
                result.completeExceptionally(failure)
            }
        }
        return result.await()
    }

    private fun changed() { changes.value++ }
}

internal object PersonalLibraries {
    const val NAME = "personal-library.db"
    private val open = mutableMapOf<String, PersonalLibrary>()

    @Synchronized fun get(context: Context, name: String = NAME): PersonalLibrary =
        open.getOrPut(name) { openFile(context, name) }

    @Synchronized fun takeForTest(name: String): PersonalLibrary? = open.remove(name)

    fun openFile(context: Context, name: String): PersonalLibrary =
        PersonalLibrary(Room.databaseBuilder(context.applicationContext, PersonalLibraryDatabase::class.java, name).build())
}
