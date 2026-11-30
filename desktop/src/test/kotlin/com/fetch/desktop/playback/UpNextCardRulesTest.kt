package com.fetch.desktop.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpNextCardRulesTest {

    private fun card(hasNext: Boolean = true, dismissed: Boolean = false, threshold: Boolean = true, auto: Boolean) =
        UpNextCardRules.card(hasNext, dismissed, threshold, auto, positionSec = 2_370.0, durationSec = 2_400.0)

    @Test
    fun `with autoplay the card counts down`() {
        assertEquals(UpNextCardRules.Card(30, countsDown = true), card(auto = true))
    }

    @Test
    fun `without autoplay the card still shows, but doesn't count down`() {
        assertEquals(UpNextCardRules.Card(30, countsDown = false), card(auto = false))
    }

    @Test
    fun `no card before the threshold, once dismissed, or with nothing next`() {
        assertNull(card(threshold = false, auto = false))
        assertNull(card(dismissed = true, auto = false))
        assertNull(card(hasNext = false, auto = true))
    }

    @Test
    fun `only autoplay without an end-of-title sleep timer advances`() {
        assertTrue(UpNextCardRules.advancesAutomatically(autoplay = true, sleepTimerStopsAtEnd = false))
        assertFalse(UpNextCardRules.advancesAutomatically(autoplay = false, sleepTimerStopsAtEnd = false))
        assertFalse(UpNextCardRules.advancesAutomatically(autoplay = true, sleepTimerStopsAtEnd = true))
    }

    @Test
    fun `live streams have no seek bar of length zero`() {
        assertTrue(LivePlayback.isLive(0.0, started = true, contentType = "movie"))
        assertFalse(LivePlayback.isLive(0.0, started = false, contentType = "movie"))
        assertTrue(LivePlayback.isLive(0.0, started = false, contentType = "channel"))
        assertFalse(LivePlayback.isLive(2_400.0, started = true, contentType = "series"))
        assertFalse(LivePlayback.canSeek(isLive = true, seekable = true, durationSec = 0.0))
        assertTrue(LivePlayback.canSeek(isLive = true, seekable = true, durationSec = 3_600.0)) // a DVR window
        assertFalse(LivePlayback.canSeek(isLive = false, seekable = false, durationSec = 2_400.0))
        assertTrue(LivePlayback.canSeek(isLive = false, seekable = true, durationSec = 2_400.0))
    }

    @Test
    fun `a held key ramps the scrub step, a tap doesn't`() {
        val ramp = ScrubRamp()
        assertEquals(10.0, ramp.press(forward = true, nowMs = 0), 0.0)
        // Taps far apart stay at 10 s.
        assertEquals(10.0, ramp.press(forward = true, nowMs = 1_000), 0.0)
        // Held: auto-repeat every 30 ms.
        var t = 1_000L
        val steps = (1..20).map { t += 30; ramp.press(forward = true, nowMs = t) }
        assertEquals(10.0, steps[1], 0.0) // 2nd repeat
        assertEquals(20.0, steps[2], 0.0) // 3rd repeat
        assertEquals(30.0, steps[7], 0.0) // 8th
        assertEquals(60.0, steps[14], 0.0) // 15th
        // The other way, or after letting go, starts again.
        assertEquals(-10.0, ramp.press(forward = false, nowMs = t + 30), 0.0)
        ramp.release()
        assertEquals(-10.0, ramp.press(forward = false, nowMs = t + 60), 0.0)
    }
}
