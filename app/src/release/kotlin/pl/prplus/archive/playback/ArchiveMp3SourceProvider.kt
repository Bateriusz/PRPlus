package pl.prplus.archive.playback

import android.content.Context
import android.graphics.Bitmap
import pl.prplus.archive.ui.ProgrammeArtworkLoader
import androidx.media3.common.Player
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveRepository
import pl.prplus.archive.catalog.PublicRadioArchive
import pl.prplus.archive.library.PersonalLibraries

internal fun createArchiveMp3Source(): ArchiveMp3Source = ArchiveMp3Source()
internal fun openAppArchive(context: Context): ArchiveRepository = ArchiveRepository(context)
internal fun capturePlaybackServiceDestroyObserver(): () -> Unit = {}
internal fun openAppLibrary(context: Context) = PersonalLibraries.get(context)
internal fun captureCatalogueLookupBarrier(): suspend (ArchiveId) -> Unit = {}
internal fun observeFixturePlayer(@Suppress("UNUSED_PARAMETER") player: Player) = Unit


internal fun appPublicCatalogue() = PublicRadioArchive()
internal fun startupCatalogueEnabled() = true

internal suspend fun loadAppProgrammeArtwork(reference: String): Bitmap? =
    ProgrammeArtworkLoader.load(reference)
