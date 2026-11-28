package pl.prplus.archive.artwork

/** In-process instrumentation seam, absent from the release APK. */
internal object ArtworkFixture {
    @Volatile var configuration: ArtworkConfiguration? = null
}

internal fun artworkConfiguration(): ArtworkConfiguration = ArtworkFixture.configuration ?: ArtworkConfiguration()
