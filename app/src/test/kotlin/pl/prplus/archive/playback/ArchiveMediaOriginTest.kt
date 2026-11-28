package pl.prplus.archive.playback

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.prplus.archive.catalog.ArchiveId
import pl.prplus.archive.catalog.ArchiveMedia
import pl.prplus.archive.catalog.Episode
import pl.prplus.archive.catalog.PublicRadioArchive

class ArchiveMediaOriginTest {
    @Test
    fun onlyTheTypedPublicMp3PathOnTheExactHttpsOriginIsAllowed() {
        val mediaId = "f14f2800-ec58-4223-bae0-dab39be57ac2"
        val namespace = PublicRadioArchive.NAMESPACE
        val episode = Episode(
            ArchiveId(namespace, "fixture-episode"),
            ArchiveId(namespace, "fixture-programme"),
            "Synthetic",
            media = ArchiveMedia.Reference("mp3:$mediaId"),
        )
        assertTrue(ArchiveMediaOrigin.allows(checkNotNull(PublicRadioArchive.resolveMp3(episode)).toString().toHttpUrl()))
        val denied = listOf(
            "http://static.prsa.pl/$mediaId.mp3",
            "https://static.prsa.pl.invalid/$mediaId.mp3",
            "https://foo.static.prsa.pl/$mediaId.mp3",
            "https://static.prsa.pl:8443/$mediaId.mp3",
            "https://name:secret@static.prsa.pl/$mediaId.mp3",
            "https://static.prsa.pl/$mediaId.mp3?x=1",
            "https://static.prsa.pl/$mediaId.mp3#anchor",
            "https://static.prsa.pl/%66${mediaId.drop(1)}.mp3",
            "https://static.prsa.pl/assets/$mediaId.mp3",
            "https://static.prsa.pl/$mediaId.m3u8",
            "https://127.0.0.1/$mediaId.mp3",
        )
        denied.forEach { assertFalse(ArchiveMediaOrigin.allows(it.toHttpUrl())) }
    }
}
