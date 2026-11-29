package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** TheShield2594/fetch#730: a resumed file is not "started" just because it opened at its resume point. */
class MpvFirstFrameReadyTest {

    @Test
    fun `an opened file still restarting at its resume point has no first frame`() {
        // start=+X: time-pos already reads X, the core is idle while it restarts there.
        assertFalse(
            isMpvFirstFrameReady(
                playbackRestarted = false,
                playingUnbuffered = false,
                readyWhilePaused = false,
                durationMs = 3_600_000L
            )
        )
    }

    @Test
    fun `playback-restart is the first frame`() {
        assertTrue(
            isMpvFirstFrameReady(
                playbackRestarted = true,
                playingUnbuffered = false,
                readyWhilePaused = false,
                durationMs = 0L
            )
        )
    }

    @Test
    fun `a playing core with a known duration has its first frame`() {
        assertTrue(
            isMpvFirstFrameReady(
                playbackRestarted = false,
                playingUnbuffered = true,
                readyWhilePaused = false,
                durationMs = 1_000L
            )
        )
        assertFalse(
            isMpvFirstFrameReady(
                playbackRestarted = false,
                playingUnbuffered = true,
                readyWhilePaused = false,
                durationMs = 0L
            )
        )
    }

    @Test
    fun `a loaded file started paused is ready`() {
        assertTrue(
            isMpvFirstFrameReady(
                playbackRestarted = false,
                playingUnbuffered = false,
                readyWhilePaused = true,
                durationMs = 1_000L
            )
        )
    }

    @Test
    fun `the retry budget comes back only once the position has moved`() {
        assertFalse(mpvPlaybackAdvancedSteadily(startPositionMs = 600_000L, currentPositionMs = 600_000L))
        assertFalse(mpvPlaybackAdvancedSteadily(startPositionMs = 600_000L, currentPositionMs = 600_400L))
        assertTrue(mpvPlaybackAdvancedSteadily(startPositionMs = 600_000L, currentPositionMs = 605_000L))
        // A seek back is not progress.
        assertFalse(mpvPlaybackAdvancedSteadily(startPositionMs = 600_000L, currentPositionMs = 10_000L))
    }
}
