package com.fetch.tv.core.player

import com.fetch.tv.core.player.MpvStartupWatchdogPolicy.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MpvStartupWatchdogPolicyTest {
    /** Polls with the same input until something other than Continue comes, or [ticks] pass. */
    private fun run(
        ticks: Int,
        idleActive: Boolean = false,
        demuxerOpen: Boolean = true,
        cacheFull: Boolean = false,
        progressing: (Int) -> Boolean = { false },
    ): Pair<Action, Int> {
        var counters = MpvStartupWatchdogPolicy.Counters()
        for (tick in 1..ticks) {
            val step = MpvStartupWatchdogPolicy.step(
                MpvStartupWatchdogPolicy.Input(
                    enabled = true,
                    waitingForSurface = false,
                    idleActive = idleActive,
                    cacheProgressing = progressing(tick),
                    counters = counters,
                    demuxerOpen = demuxerOpen,
                    cacheFull = cacheFull,
                )
            )
            if (step.action != Action.Continue) return step.action to tick
            counters = step.counters
        }
        return Action.Continue to ticks
    }

    @Test
    fun `a link whose cache never grows fails after the stall timeout`() {
        val (action, tick) = run(1_000)
        assertEquals(Action.StallTimeout, action)
        assertEquals(MpvStartupWatchdogPolicy.stallTicksLimit, tick)
    }

    @Test
    fun `a link that keeps filling its cache is waited on`() {
        assertEquals(Action.Continue, run(MpvStartupWatchdogPolicy.absoluteTicksLimit * 3) { true }.first)
    }

    @Test
    fun `past the absolute clock a link that stopped growing for a while fails`() {
        // Grows for the first 25 s, then stops: fails once it has been still for the growth window.
        val growUntil = MpvStartupWatchdogPolicy.absoluteTicksLimit - 10
        val (action, tick) = run(1_000) { it <= growUntil }
        assertEquals(Action.AbsoluteTimeout, action)
        assertTrue(tick < growUntil + MpvStartupWatchdogPolicy.stallTicksLimit)
    }

    @Test
    fun `a link that never opens gets the open timeout`() {
        val (action, tick) = run(1_000, demuxerOpen = false)
        assertEquals(Action.StallTimeout, action)
        assertEquals(MpvStartupWatchdogPolicy.openTicksLimit, tick)
    }

    @Test
    fun `mpv going idle after loading is an error soon`() {
        val (action, tick) = run(1_000, idleActive = true)
        assertEquals(Action.IdleError, action)
        assertEquals(MpvStartupWatchdogPolicy.idleTicksLimit, tick)
    }

    @Test
    fun `a full cache holds the stall clock`() {
        // Not a stalled link: stuck only once the absolute clock has run out.
        val (action, tick) = run(1_000, cacheFull = true)
        assertEquals(Action.AbsoluteTimeout, action)
        assertEquals(MpvStartupWatchdogPolicy.absoluteTicksLimit, tick)
    }

    @Test
    fun `slow growth adds up against the baseline`() {
        var baseline = 0.0
        var cache = 0.0
        var counted = 0
        repeat(10) {
            cache += 0.1
            if (MpvStartupWatchdogPolicy.cacheIsProgressing(baseline, cache)) counted++
            baseline = MpvStartupWatchdogPolicy.nextCacheBaselineSec(baseline, cache)
        }
        assertTrue(counted >= 3)
        // A drop (the seek to the resume point) starts again from there.
        assertEquals(0.2, MpvStartupWatchdogPolicy.nextCacheBaselineSec(5.0, 0.2))
        assertFalse(MpvStartupWatchdogPolicy.cacheIsProgressing(5.0, 5.1))
    }

    @Test
    fun `disabled, the watchdog never fires and forgets its counts`() {
        val step = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(false, false, true, false, MpvStartupWatchdogPolicy.Counters(idleTicks = 7))
        )
        assertEquals(Action.Continue, step.action)
        assertEquals(MpvStartupWatchdogPolicy.Counters(), step.counters)
    }
}
