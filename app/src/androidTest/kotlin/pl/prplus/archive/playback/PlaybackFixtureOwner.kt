package pl.prplus.archive.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import pl.prplus.archive.library.PersonalLibraries
import java.io.Closeable
import java.util.concurrent.TimeUnit

/** Owns private fixture stores until every service that acquired them actually destroys itself. */
internal class PlaybackFixtureOwner(private val context: Context) {
    // Service callbacks and all state access are on the main thread.
    private var created = 0
    private var destroyed = 0
    private var installed: LocalPlaybackFixture.Configuration? = null

    fun install(configuration: LocalPlaybackFixture.Configuration) = onMain {
        val current = LocalPlaybackFixture.configuration
        check(current == null || current === installed) { "Another fixture owner must finish cleanup before replacement" }
        check(created == destroyed) { "Cannot replace a configuration held by a live playback service" }
        val scoped = configuration.copy(
            onServiceCreated = {
                created++
                configuration.onServiceCreated()
            },
            onServiceDestroyed = {
                destroyed++
                configuration.onServiceDestroyed()
            },
        )
        installed = scoped
        LocalPlaybackFixture.configuration = scoped
    }

    fun stopAndAwaitDestruction(afterStopRequested: () -> Unit = {}) {
        onMain {
            check(ownsConfiguration()) { "Cannot stop a playback service owned by another fixture" }
            context.stopService(Intent(context, ArchivePlaybackService::class.java))
        }
        afterStopRequested()
        // stopService sends a request to ActivityManager. An idle main looper
        // can still precede delivery of the stop/unbind, especially with a bound controller.
        val deadline = SystemClock.elapsedRealtime() + 8_000L
        var generations = onMain { created to destroyed }
        while (generations.first != generations.second && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(40)
            generations = onMain { created to destroyed }
        }
        assertTrue("Playback fixture service not destroyed (created/destroyed=$generations)", generations.first == generations.second)
    }

    fun closeAndDelete(databaseName: String) {
        stopAndAwaitDestruction()
        onMain {
            check(ownsConfiguration() && installed?.databaseName == databaseName) { "Cannot close a store owned by another fixture" }
            check(created == destroyed) { "Playback service still owns the fixture" }
            LocalPlaybackFixture.configuration = null
            installed = null
        }
        val personal = libraryNameForTest(databaseName)
        runBlocking { PersonalLibraries.takeForTest(personal)?.close() }
        context.deleteDatabase(personal)
        context.deleteDatabase(databaseName)
    }

    private fun ownsConfiguration() = installed != null && LocalPlaybackFixture.configuration === installed
}

/** Own the future immediately, including when obtaining the connected controller fails. */
internal class PlaybackFixtureController(private val pending: ListenableFuture<MediaController>) : Closeable {
    private var closed = false // main thread only

    fun await(timeoutMs: Long = 8_000): MediaController = pending.get(timeoutMs, TimeUnit.MILLISECONDS)

    override fun close() = onMain {
        if (!closed) {
            closed = true
            MediaController.releaseFuture(pending)
        }
    }
}

internal fun connectPlaybackFixture(context: Context): PlaybackFixtureController = onMain {
    val token = SessionToken(context, ComponentName(context, ArchivePlaybackService::class.java))
    PlaybackFixtureController(MediaController.Builder(context, token).buildAsync())
}

internal inline fun <T> withPlaybackFixtureController(context: Context, block: (MediaController) -> T): T =
    connectPlaybackFixture(context).use { block(it.await()) }
