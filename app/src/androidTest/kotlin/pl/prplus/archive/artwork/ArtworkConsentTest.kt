package pl.prplus.archive.artwork

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.ProgrammeArtwork
import pl.prplus.archive.playback.eventually
import pl.prplus.archive.playback.onMain
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ArtworkConsentTest {
    @Test fun revocationAndClearSurviveImmediateControllerTeardownAndReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = "artwork-consent-${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(scope, Context.MODE_PRIVATE)
        // Pre-seed an earlier user opt-in; never use the production source.
        assertTrue(prefs.edit().putBoolean("consented", true).commit())
        val requests = AtomicInteger()
        val config = ArtworkConfiguration(
            access = object : ArtworkAccess {
                override val sourceAvailable = true
                override fun authorize(art: ProgrammeArtwork): ArtworkGrant? = null
            },
            transport = ArtworkTransport { requests.incrementAndGet(); error("No authorized asset") },
            scopeName = scope,
        )
        val folder = File(context.cacheDir, scope)
        assertTrue(folder.mkdirs())
        val retained = File(folder, "synthetic-art.art").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val first = Owner()
        val second = Owner()
        try {
            val active = onMain { first.open(context, config) }
            eventually { active.state.value.consentReady && active.state.value.enabled && active.state.value.scan != null }
            onMain {
                active.foreground(true)
                active.enabled(false)
                active.clear()
                first.viewModelStore.clear()
                assertFalse("Revocation must update the loaded preference in the same action turn",
                    prefs.getBoolean("consented", true))
            }
            val reopened = onMain { second.open(context, config).also { it.foreground(true) } }
            eventually { reopened.state.value.consentReady && !retained.exists() }
            assertFalse(reopened.state.value.enabled)
            assertTrue(requests.get() == 0)
            // Wait for Android's pending SharedPreferences writer, then
            // re-read the on-disk file, not just the in-process cached value.
            assertTrue(prefs.edit().putBoolean("flush-test", true).commit())
            val xml = File(context.applicationInfo.dataDir, "shared_prefs/$scope.xml").readText()
            assertTrue("Expected persisted revocation", Regex("""name="consented"\s+value="false"""").containsMatchIn(xml))
        } finally {
            onMain { first.viewModelStore.clear(); second.viewModelStore.clear() }
            context.deleteSharedPreferences(scope)
            folder.deleteRecursively()
        }
    }

    private class Owner : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
        fun open(context: Context, config: ArtworkConfiguration): ArtworkController =
            ViewModelProvider(this, viewModelFactory {
                initializer { ArtworkController(context.applicationContext, ArchiveRepository(context, null), config) }
            })[ArtworkController::class.java]
    }
}
