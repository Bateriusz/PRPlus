package pl.prplus.archive.playback

import android.content.Context
import android.graphics.Bitmap
import pl.prplus.archive.ui.ProgrammeArtworkCache
import pl.prplus.archive.ui.ProgrammeArtworkLoader
import androidx.media3.common.Player
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.library.PersonalLibraries

/** Private, in-process seam for instrumentation. This type is absent from the release APK. */
internal object LocalPlaybackFixture {
    data class Configuration(
        val source: ArchiveMp3Source,
        val databaseName: String,
        val onServiceDestroyed: () -> Unit = {},
        val beforeCatalogueLookup: suspend (ArchiveId) -> Unit = {},
        val observePlayer: (Player) -> Unit = {},
        val onServiceCreated: () -> Unit = {},
        val catalogue: PublicRadioArchive? = null,
        val artworkCache: ProgrammeArtworkCache? = null,
    )

    @Volatile
    var configuration: Configuration? = null
}

internal fun createArchiveMp3Source(): ArchiveMp3Source = LocalPlaybackFixture.configuration?.source ?: ArchiveMp3Source()

internal fun openAppArchive(context: Context): ArchiveRepository =
    LocalPlaybackFixture.configuration?.let { ArchiveRepository(context, it.databaseName) } ?: ArchiveRepository(context)


internal fun capturePlaybackServiceDestroyObserver(): () -> Unit {
    val fixture = LocalPlaybackFixture.configuration ?: return {}
    fixture.onServiceCreated()
    return fixture.onServiceDestroyed
}

internal fun libraryNameForTest(databaseName: String) = "$databaseName-personal"

internal fun openAppLibrary(context: Context) =
    PersonalLibraries.get(context, LocalPlaybackFixture.configuration?.let { libraryNameForTest(it.databaseName) } ?: PersonalLibraries.NAME)

internal fun captureCatalogueLookupBarrier(): suspend (ArchiveId) -> Unit =
    LocalPlaybackFixture.configuration?.beforeCatalogueLookup ?: {}

internal fun observeFixturePlayer(player: Player) { LocalPlaybackFixture.configuration?.observePlayer?.invoke(player) }


// Instrumentation marks its process before launching any Activity. Old smoke/playback
// tests remain offline; the startup end-to-end fixture explicitly supplies a transport.
internal object LocalCatalogueTesting { var offlineInstrumentation = false }
internal fun appPublicCatalogue() = LocalPlaybackFixture.configuration?.catalogue ?: PublicRadioArchive()
internal fun startupCatalogueEnabled() = !LocalCatalogueTesting.offlineInstrumentation ||
    LocalPlaybackFixture.configuration?.catalogue != null

internal suspend fun loadAppProgrammeArtwork(reference: String): Bitmap? {
    LocalPlaybackFixture.configuration?.artworkCache?.let { return it.load(reference) }
    if (LocalCatalogueTesting.offlineInstrumentation) return null
    return ProgrammeArtworkLoader.load(reference)
}
