package pl.prplus.archive.playback

import android.content.Context
import pl.prplus.archive.catalog.ArchiveRepository

/** Private, in-process seam for instrumentation. This type is absent from the release APK. */
internal object LocalPlaybackFixture {
    data class Configuration(
        val source: ArchiveMp3Source,
        val databaseName: String,
        val onServiceDestroyed: () -> Unit = {},
    )

    @Volatile
    var configuration: Configuration? = null
}

internal fun createArchiveMp3Source(): ArchiveMp3Source = LocalPlaybackFixture.configuration?.source ?: ArchiveMp3Source()

internal fun openAppArchive(context: Context): ArchiveRepository =
    LocalPlaybackFixture.configuration?.let { ArchiveRepository(context, it.databaseName) } ?: ArchiveRepository(context)


internal fun capturePlaybackServiceDestroyObserver(): () -> Unit =
    LocalPlaybackFixture.configuration?.onServiceDestroyed ?: {}
