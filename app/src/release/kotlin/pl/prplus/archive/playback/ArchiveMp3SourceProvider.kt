package pl.prplus.archive.playback

import android.content.Context
import pl.prplus.archive.catalog.ArchiveRepository

internal fun createArchiveMp3Source(): ArchiveMp3Source = ArchiveMp3Source()
internal fun openAppArchive(context: Context): ArchiveRepository = ArchiveRepository(context)
internal fun capturePlaybackServiceDestroyObserver(): () -> Unit = {}
