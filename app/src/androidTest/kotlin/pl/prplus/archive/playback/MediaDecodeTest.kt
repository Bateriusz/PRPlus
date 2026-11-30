package pl.prplus.archive.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class MediaDecodeTest {
    @Test
    fun realAudioDecoderPositionSeekAndPauseUseAValidatedNonzeroRange() = withPlayer { server, player, decoded ->
        eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
        assertTrue(onMain { player.duration > 13_000 && player.isCurrentMediaItemSeekable })
        onMain { player.seekTo(12_000) }
        eventually { server.requests.any { it.second > 0 } && onMain { player.isPlaying && player.currentPosition >= 12_000 } }
        assertTrue(server.requests.all { it.first == LoopbackMp3.PATH })
        assertEquals(listOf("", LoopbackMp3.FIXTURE_ETAG), server.ifRangeHeaders.toList())
        onMain { player.pause() }
        eventually { onMain { !player.isPlaying } }
        val paused = onMain { player.currentPosition }
        Thread.sleep(250)
        assertEquals(paused, onMain { player.currentPosition })
    }

    @Test
    fun sequentialPlaybackDecodesWithoutRangeAndDoesNotAdvertiseSeek() = withPlayer(LoopbackMp3.Mode.NO_RANGE) { server, player, decoded ->
        eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
        assertFalse(onMain { player.isCurrentMediaItemSeekable })
        assertEquals(listOf(LoopbackMp3.PATH to 0L), server.requests.toList())
    }

    @Test
    fun ignoredOrContradictoryNonzeroRangesAreCancelledBeforeReadingTheirPrefix() {
        for (mode in listOf(
            LoopbackMp3.Mode.IGNORES_NONZERO, LoopbackMp3.Mode.WRONG_OFFSET,
            LoopbackMp3.Mode.SHORT_SPAN, LoopbackMp3.Mode.LENGTH_MISMATCH,
        )) {
            withPlayer(mode) { server, player, decoded ->
                eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
                assertTrue(onMain { player.isCurrentMediaItemSeekable })
                onMain { player.seekTo(12_000) }
                eventually { onMain { player.playerError?.playbackIssue() == PlaybackIssue.NO_SEEK } }
                val seek = server.requests.filter { it.second > 0 }.single()
                assertTrue(seek.second > 25_000)
                assertTrue("The invalid exchange was cancelled, not drained", seek.second in server.cancelled)
                val seekBody = server.bytesRead.filter { it.first == seek.second }.sumOf { it.second }
                assertTrue("No hidden prefix discard: read $seekBody for seek byte ${seek.second}", seekBody < 256)
                onMain {
                    val item = checkNotNull(player.currentMediaItem)
                    player.setMediaSource(server.source.create(item, allowSeek = false))
                    player.prepare()
                    player.play()
                }
                eventually { onMain { player.isPlaying && player.currentPosition > 300 } }
                assertFalse(onMain { player.isCurrentMediaItemSeekable })
                assertEquals(listOf(0L, seek.second, 0L), server.requests.map { it.second })
                assertEquals(listOf("bytes=0-", "bytes=${seek.second}-", ""), server.rangeHeaders.toList())
            }
        }
    }

    @Test
    fun permanentErrorsHaveNoAutomaticRetryAndAllowExplicitRetry() {
        for ((mode, issue) in listOf(
            LoopbackMp3.Mode.GONE to PlaybackIssue.UNAVAILABLE,
            LoopbackMp3.Mode.ESCAPE to PlaybackIssue.BLOCKED,
        )) {
            withPlayer(mode) { server, player, decoded ->
                eventually { onMain { player.playerError?.playbackIssue() == issue } }
                assertEquals(listOf(LoopbackMp3.PATH to 0L), server.requests.toList())
                // Permanent errors must remain terminal until the user acts.
                Thread.sleep(350)
                assertEquals("A failed item must not load again by itself", listOf(LoopbackMp3.PATH to 0L), server.requests.toList())
                server.mode = LoopbackMp3.Mode.REDIRECT
                onMain { player.prepare(); player.play() }
                eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
                assertEquals(
                    listOf(LoopbackMp3.PATH to 0L, LoopbackMp3.PATH to 0L, LoopbackMp3.REDIRECT_PATH to 0L),
                    server.requests.toList(),
                )
            }
        }
    }

    @Test
    fun twoBrokenResponseBodiesResumeAtIncreasingValidatedOffsetsWithoutReset() =
        withPlayer(LoopbackMp3.Mode.INTERRUPT_TWICE) { server, player, decoded ->
            eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
            var previous = 0L
            eventually(25_000) {
                val position = onMain {
                    assertEquals("fixture", player.currentMediaItem?.mediaId)
                    assertEquals(null, player.playerError)
                    player.currentPosition
                }
                assertTrue("Unexpected rewind: $previous -> $position", position + 100 >= previous)
                previous = maxOf(previous, position)
                server.requests.size >= 3 && position >= 10_000
            }
            val offsets = server.requests.map { it.second }
            assertEquals(3, offsets.size)
            assertEquals(0L, offsets[0])
            assertTrue(offsets[1] > 0L && offsets[2] > offsets[1])
            assertEquals(listOf("", LoopbackMp3.FIXTURE_ETAG, LoopbackMp3.FIXTURE_ETAG), server.ifRangeHeaders.toList())
            assertTrue(server.requests.all { it.first == LoopbackMp3.PATH })
        }

    @Test
    fun transient503HonoursRetryAfterAndRecovers() = withPlayer(LoopbackMp3.Mode.RETRY_AFTER_ONCE) { server, player, decoded ->
        eventually(15_000) { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
        assertEquals(listOf(0L, 0L), server.requests.map { it.second })
        assertTrue("Retry-After was shortened", server.requestTimes[1] - server.requestTimes[0] >= 950L)
    }

    @Test
    fun sustainedConnectionFailureExhaustsBoundedBudgetThenManualRetryWorks() =
        withPlayer(LoopbackMp3.Mode.DISCONNECT) { server, player, decoded ->
            eventually(25_000) { onMain { player.playerError?.playbackIssue() == PlaybackIssue.CONNECTION } }
            assertEquals(List(5) { 0L }, server.requests.map { it.second })
            Thread.sleep(500)
            assertEquals(5, server.requests.size)
            server.mode = LoopbackMp3.Mode.RANGE
            onMain { player.prepare(); player.play() }
            eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
            assertEquals(6, server.requests.size)
        }

    @Test
    fun nonRangeMidstreamFailureDoesNotReplayThePrefixAutomatically() =
        withPlayer(LoopbackMp3.Mode.NON_RANGE_INTERRUPT) { server, player, _ ->
            eventually(15_000) { onMain { player.playerError?.playbackIssue() == PlaybackIssue.NO_SEEK } }
            assertEquals(listOf(0L), server.requests.map { it.second })
            Thread.sleep(600)
            assertEquals(1, server.requests.size)
            server.mode = LoopbackMp3.Mode.NO_RANGE
            onMain {
                player.setMediaSource(server.source.create(checkNotNull(player.currentMediaItem), allowSeek = false))
                player.prepare()
                player.play()
            }
            eventually { onMain { player.isPlaying && player.currentPosition > 300 } }
            assertEquals(listOf(0L, 0L), server.requests.map { it.second })
        }

    @Test
    fun pauseSuspendsNewReconnectsAndStopCancelsThePendingLoad() =
        withPlayer(LoopbackMp3.Mode.DISCONNECT) { server, player, _ ->
            eventually { server.requests.isNotEmpty() }
            onMain { player.pause() }
            val requestsAtPause = server.requests.size
            Thread.sleep(1_200)
            assertEquals(requestsAtPause, server.requests.size)
            assertFalse(onMain { player.isPlaying || player.playWhenReady })
            onMain { player.stop() }
            Thread.sleep(1_200)
            assertEquals(requestsAtPause, server.requests.size)
            assertEquals(Player.STATE_IDLE, onMain { player.playbackState })
        }

    @Test
    fun seekCannotSwitchResolvedArchiveObjectLengthOrStrongValidator() {
        for (mode in listOf(
            LoopbackMp3.Mode.CHANGED_LOCATION, LoopbackMp3.Mode.CHANGED_TOTAL, LoopbackMp3.Mode.CHANGED_ETAG,
            LoopbackMp3.Mode.MISSING_ETAG, LoopbackMp3.Mode.WEAK_ETAG,
        )) {
            withPlayer(mode) { server, player, decoded ->
                eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
                assertTrue(onMain { player.isCurrentMediaItemSeekable })
                onMain { player.seekTo(12_000) }
                eventually { onMain { player.playerError?.playbackIssue() == PlaybackIssue.NO_SEEK } }
                val failureRequests = server.requests.filter { it.second > 0 }
                val offset = failureRequests.first().second
                val expectedPaths = if (mode == LoopbackMp3.Mode.CHANGED_LOCATION) {
                    listOf(LoopbackMp3.PATH, LoopbackMp3.REDIRECT_PATH)
                } else listOf(LoopbackMp3.PATH)
                assertEquals(expectedPaths, failureRequests.map { it.first })
                assertEquals(listOf(offset), server.cancelled.filter { it > 0 })
                assertEquals(0L, server.bytesRead.filter { it.first == offset }.sumOf { it.second })
                assertEquals(listOf("") + List(expectedPaths.size) { LoopbackMp3.FIXTURE_ETAG }, server.ifRangeHeaders.toList())

                onMain {
                    val item = checkNotNull(player.currentMediaItem)
                    player.setMediaSource(server.source.create(item, allowSeek = false))
                    player.prepare()
                    player.play()
                }
                eventually { onMain { player.isPlaying && player.currentPosition > 300 } }
                assertFalse(onMain { player.isCurrentMediaItemSeekable })
                assertEquals("", server.rangeHeaders.last())
                assertEquals("", server.ifRangeHeaders.last())
            }
        }
    }

    @Test
    fun followsTwoProvenEmptySameOriginRedirectsButNeverReadsAnUnprovedBody() {
        val chain = listOf(LoopbackMp3.PATH, LoopbackMp3.REDIRECT_PATH, LoopbackMp3.SECOND_PATH)
        withPlayer(LoopbackMp3.Mode.TWO_REDIRECTS) { server, player, decoded ->
            eventually { decoded.get() && onMain { player.isPlaying && player.currentPosition > 300 } }
            assertEquals(chain, server.requests.map { it.first })
            assertTrue(server.cancelled.isEmpty())
        }
        for (mode in listOf(LoopbackMp3.Mode.REDIRECT_BODY, LoopbackMp3.Mode.REDIRECT_CHUNKED, LoopbackMp3.Mode.THREE_REDIRECTS)) {
            withPlayer(mode) { server, player, _ ->
                eventually { onMain { player.playerError?.playbackIssue() == PlaybackIssue.BLOCKED } }
                assertEquals(if (mode == LoopbackMp3.Mode.THREE_REDIRECTS) chain else chain.take(1), server.requests.map { it.first })
                assertEquals(listOf(0L), server.cancelled.toList())
                assertEquals(0L, server.bytesRead.sumOf { it.second })
            }
        }
    }

    private fun withPlayer(
        mode: LoopbackMp3.Mode = LoopbackMp3.Mode.RANGE,
        assertions: (LoopbackMp3, ExoPlayer, AtomicBoolean) -> Unit,
    ) = LoopbackMp3().use { server ->
        server.mode = mode
        val decoded = AtomicBoolean()
        val retryAllowed = AtomicBoolean()
        val player = onMain {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            ExoPlayer.Builder(context).build().apply {
                addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        retryAllowed.set(player.playWhenReady &&
                            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE)
                    }
                })
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                        decoded.set(true)
                    }
                })
                val item = MediaItem.Builder().setMediaId("fixture").setUri(Uri.parse(LoopbackMp3.URL)).setMimeType(MimeTypes.AUDIO_MPEG).build()
                setMediaSource(server.source.create(item, retryAllowed = retryAllowed::get))
                prepare()
                play()
            }
        }
        try { assertions(server, player, decoded) } finally { onMain { player.release() } }
    }
}

internal fun eventually(timeoutMs: Long = 10_000, condition: () -> Boolean) {
    val end = System.nanoTime() + timeoutMs * 1_000_000
    while (System.nanoTime() < end) {
        if (condition()) return
        Thread.sleep(40)
    }
    assertTrue("Device/player condition did not become true in ${timeoutMs}ms", condition())
}

internal fun <T> onMain(block: () -> T): T {
    val action = FutureTask(block)
    InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    return action.get()
}
