package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlaybackUiPolicyTest {

    @Test
    fun `vod hls is not live without player flag or channel type`() {
        assertFalse(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = false,
                contentType = "movie"
            )
        )
        assertFalse(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = false,
                contentType = "series"
            )
        )
        assertFalse(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = false,
                contentType = "tv"
            )
        )
    }

    @Test
    fun `channel catalog type is live even before player reports`() {
        assertTrue(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = false,
                contentType = "channel"
            )
        )
    }

    @Test
    fun `player live window flag marks live hls regardless of movie type`() {
        assertTrue(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = true,
                contentType = "movie"
            )
        )
    }

    @Test
    fun `live latch sticks after the player reported live once`() {
        val latched = LivePlaybackUiPolicy.nextLiveLatch(
            playerReportsLive = true,
            previouslyLatched = false
        )
        assertTrue(latched)
        assertTrue(
            LivePlaybackUiPolicy.isLivePlayback(
                playerReportsLive = false,
                contentType = "movie",
                latchedLive = latched
            )
        )
    }

    @Test
    fun `watch clock accumulates only while playing live`() {
        val clock = LivePlaybackWatchClock()
        assertEquals(
            0L,
            clock.watchedDurationMs(isLive = true, isPlaying = true, nowElapsedMs = 1_000L)
        )
        assertEquals(
            6_000L,
            clock.watchedDurationMs(isLive = true, isPlaying = true, nowElapsedMs = 7_000L)
        )
        assertEquals(
            6_000L,
            clock.watchedDurationMs(isLive = true, isPlaying = false, nowElapsedMs = 7_000L)
        )
        assertEquals(
            6_000L,
            clock.watchedDurationMs(isLive = true, isPlaying = false, nowElapsedMs = 20_000L)
        )
        assertEquals(
            6_000L,
            clock.watchedDurationMs(isLive = true, isPlaying = true, nowElapsedMs = 22_000L)
        )
        assertEquals(
            8_000L,
            clock.watchedDurationMs(isLive = true, isPlaying = true, nowElapsedMs = 24_000L)
        )
    }

    @Test
    fun `watch clock resets when leaving live`() {
        val clock = LivePlaybackWatchClock()
        clock.watchedDurationMs(isLive = true, isPlaying = true, nowElapsedMs = 0L)
        clock.watchedDurationMs(isLive = true, isPlaying = false, nowElapsedMs = 4_000L)
        assertEquals(
            0L,
            clock.watchedDurationMs(isLive = false, isPlaying = true, nowElapsedMs = 10_000L)
        )
    }

    @Test
    fun `live stream with a seekable window can rewind`() {
        assertEquals(false, LivePlaybackUiPolicy.blocksSeeking(isLive = true, playerSeekable = true))
    }

    @Test
    fun `live stream without a seekable window blocks seeking`() {
        assertEquals(true, LivePlaybackUiPolicy.blocksSeeking(isLive = true, playerSeekable = false))
    }

    @Test
    fun `vod never blocks seeking`() {
        assertEquals(false, LivePlaybackUiPolicy.blocksSeeking(isLive = false, playerSeekable = false))
    }

    @Test
    fun `the live edge is the gap the engine plays at, so going back reads as behind live`() {
        val tracker = LiveEdgeTracker(settleTicks = 2)
        // Not known until playback has run.
        assertEquals(0L, tracker.liveEdgeMs(positionMs = 100_000L, durationMs = 120_000L, isPlaying = false))
        // ExoPlayer holds ~20 s behind the end of a two-minute window.
        assertEquals(100_000L, tracker.liveEdgeMs(positionMs = 100_000L, durationMs = 120_000L, isPlaying = true))
        assertEquals(102_000L, tracker.liveEdgeMs(positionMs = 101_000L, durationMs = 122_000L, isPlaying = true))
        // Settled: a rewind of a minute is a minute behind, wherever the window is.
        val edge = tracker.liveEdgeMs(positionMs = 42_000L, durationMs = 124_000L, isPlaying = true)
        assertEquals(104_000L, edge)
        assertEquals(62_000L, LivePlaybackUiPolicy.behindLiveMs(42_000L, edge))
        // A seek preview never moves the edge, and Go live measures it again.
        tracker.reset()
        assertEquals(0L, tracker.liveEdgeMs(positionMs = 0L, durationMs = 123_000L, isPlaying = true, measure = false))
        assertEquals(103_000L, tracker.liveEdgeMs(positionMs = 103_000L, durationMs = 123_000L, isPlaying = true))
    }

    @Test
    fun `go live shows only behind the edge of a seekable live window`() {
        assertTrue(LivePlaybackUiPolicy.showsGoLive(isLive = true, isLiveSeekable = true, behindLiveMs = 60_000L))
        assertFalse(LivePlaybackUiPolicy.showsGoLive(isLive = true, isLiveSeekable = true, behindLiveMs = 2_000L))
        assertFalse(LivePlaybackUiPolicy.showsGoLive(isLive = true, isLiveSeekable = false, behindLiveMs = 60_000L))
        assertFalse(LivePlaybackUiPolicy.showsGoLive(isLive = false, isLiveSeekable = true, behindLiveMs = 60_000L))
        assertEquals(0L, LivePlaybackUiPolicy.behindLiveMs(positionMs = 5_000L, liveEdgeMs = 0L))
    }
}
