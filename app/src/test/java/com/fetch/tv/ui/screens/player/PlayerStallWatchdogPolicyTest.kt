package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import com.fetch.tv.ui.screens.player.PlayerStallWatchdogPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerStallWatchdogPolicyTest {

    private val threshold = PlayerRuntimeController.STALL_WATCHDOG_THRESHOLD_MS

    private fun evaluate(
        bufferedPositionMs: Long = 62_000L,
        playheadMs: Long = 60_000L,
        durationMs: Long = 600_000L,
        stalledForMs: Long = threshold,
    ) = PlayerStallWatchdogPolicy.evaluate(
        PlayerStallWatchdogPolicy.Input(
            bufferedPositionMs = bufferedPositionMs,
            playheadMs = playheadMs,
            durationMs = durationMs,
            stalledForMs = stalledForMs,
        )
    )

    @Test
    fun `keeps waiting while the stall is shorter than the threshold`() {
        assertEquals(Decision.KeepWaiting, evaluate(stalledForMs = threshold - 1L))
    }

    @Test
    fun `acts once the stall reaches the threshold exactly`() {
        assertEquals(
            Decision.SeekPastBufferedEdge(62_000L + PlayerStallWatchdogPolicy.SKIP_PAST_BUFFERED_MS),
            evaluate(stalledForMs = threshold)
        )
    }

    @Test
    fun `a short stall waits even when nothing else would allow a seek`() {
        assertEquals(
            Decision.KeepWaiting,
            evaluate(durationMs = C.TIME_UNSET, bufferedPositionMs = 0L, stalledForMs = 0L)
        )
    }

    @Test
    fun `an unknown duration is skipped`() {
        assertEquals(Decision.SkipUnknownDuration, evaluate(durationMs = C.TIME_UNSET))
    }

    @Test
    fun `a zero or negative duration is skipped as unknown`() {
        assertEquals(Decision.SkipUnknownDuration, evaluate(durationMs = 0L))
        assertEquals(Decision.SkipUnknownDuration, evaluate(durationMs = -5L))
    }

    @Test
    fun `a buffer that is not ahead of the playhead is skipped`() {
        assertEquals(Decision.SkipBufferedNotAhead, evaluate(bufferedPositionMs = 60_000L))
        assertEquals(Decision.SkipBufferedNotAhead, evaluate(bufferedPositionMs = 59_000L))
    }

    @Test
    fun `a negative playhead is treated as the start of the file`() {
        assertEquals(Decision.SkipBufferedNotAhead, evaluate(playheadMs = -500L, bufferedPositionMs = 0L))
        assertEquals(
            Decision.SeekPastBufferedEdge(1_000L + PlayerStallWatchdogPolicy.SKIP_PAST_BUFFERED_MS),
            evaluate(playheadMs = -500L, bufferedPositionMs = 1_000L)
        )
    }

    @Test
    fun `seeks a little past the buffered edge`() {
        assertEquals(
            Decision.SeekPastBufferedEdge(120_250L),
            evaluate(playheadMs = 100_000L, bufferedPositionMs = 120_000L)
        )
    }

    @Test
    fun `honours a custom skip distance`() {
        val decision = PlayerStallWatchdogPolicy.evaluate(
            PlayerStallWatchdogPolicy.Input(
                bufferedPositionMs = 10_000L,
                playheadMs = 5_000L,
                durationMs = 60_000L,
                stalledForMs = 1_000L,
                thresholdMs = 1_000L,
                skipPastBufferedMs = 2_000L,
            )
        )
        assertEquals(Decision.SeekPastBufferedEdge(12_000L), decision)
    }

    @Test
    fun `the seek target is clamped to just before the end of the file`() {
        assertEquals(
            Decision.SeekPastBufferedEdge(599_999L),
            evaluate(playheadMs = 590_000L, bufferedPositionMs = 599_900L, durationMs = 600_000L)
        )
    }

    @Test
    fun `a clamped target that does not move forward is skipped`() {
        // Buffered past the end, playhead already on the last millisecond.
        assertEquals(
            Decision.SkipTargetNotForward,
            evaluate(playheadMs = 599_999L, bufferedPositionMs = 600_000L, durationMs = 600_000L)
        )
    }

    @Test
    fun `a buffered position near Long MAX_VALUE does not overflow`() {
        assertEquals(
            Decision.SeekPastBufferedEdge(599_999L),
            evaluate(bufferedPositionMs = Long.MAX_VALUE - 1L)
        )
    }

    @Test
    fun `a one millisecond file never produces a forward seek`() {
        assertEquals(
            Decision.SkipTargetNotForward,
            evaluate(playheadMs = 0L, bufferedPositionMs = 1L, durationMs = 1L)
        )
    }
}
