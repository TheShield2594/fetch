package com.fetch.desktop.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    private var now = 1_000_000L
    private val timer = SleepTimer { now }

    private fun minutes(n: Int) = n * SleepTimer.MINUTE_MS

    @Test
    fun `off by default, and Off is the menu's first row`() {
        assertNull(timer.setting)
        assertNull(timer.currentChoice())
        assertNull(SleepTimer.MENU.first())
        assertEquals(SleepTimerChoice.EndOfTitle, SleepTimer.MENU.last())
        assertEquals(SleepTimer.Tick.NOTHING, timer.tick())
    }

    @Test
    fun `a minutes timer counts down, rounded up`() {
        timer.set(SleepTimerChoice.Minutes(30))
        assertEquals(SleepTimerChoice.Minutes(30), timer.currentChoice())
        assertEquals(30, timer.minutesLeft)
        now += minutes(10) + 1
        timer.tick()
        assertEquals(20, timer.minutesLeft)
        now += minutes(20) - 2
        timer.tick()
        assertEquals(1, timer.minutesLeft)
        assertFalse(timer.hasExpired())
    }

    @Test
    fun `when the time is up it asks, then closes after a minute unanswered`() {
        timer.set(SleepTimerChoice.Minutes(15))
        now += minutes(15)
        assertEquals(SleepTimer.Tick.SHOW_PROMPT, timer.tick())
        assertEquals(SleepTimer.PROMPT_SECONDS, timer.promptSecondsLeft)
        now += 30_000
        assertEquals(SleepTimer.Tick.NOTHING, timer.tick())
        assertEquals(30, timer.promptSecondsLeft)
        now += 30_000
        assertEquals(SleepTimer.Tick.CLOSE, timer.tick())
        assertNull(timer.promptSecondsLeft)
        assertNull(timer.setting)
    }

    @Test
    fun `keep watching turns it off, 15 more minutes sets a fresh one`() {
        timer.set(SleepTimerChoice.Minutes(15))
        now += minutes(15)
        timer.tick()
        timer.extend()
        assertNull(timer.promptSecondsLeft)
        assertEquals(SleepTimerChoice.Minutes(SleepTimer.EXTEND_MINUTES), timer.currentChoice())
        assertEquals(15, timer.minutesLeft)
        now += minutes(15)
        assertEquals(SleepTimer.Tick.SHOW_PROMPT, timer.tick())
        timer.keepWatching()
        assertNull(timer.setting)
        assertEquals(SleepTimer.Tick.NOTHING, timer.tick())
    }

    @Test
    fun `a timer that ran out while nothing played is dropped when a player opens`() {
        timer.set(SleepTimerChoice.Minutes(15))
        now += minutes(20)
        timer.clearIfExpired()
        assertNull(timer.setting)
        assertEquals(SleepTimer.Tick.NOTHING, timer.tick())
    }

    @Test
    fun `end of this title never prompts, and says so`() {
        timer.set(SleepTimerChoice.EndOfTitle)
        assertTrue(timer.stopsAtEndOfTitle)
        now += minutes(600)
        assertEquals(SleepTimer.Tick.NOTHING, timer.tick())
        assertEquals("Sleep timer: end of this episode", SleepTimer.buttonLabel(timer.setting, timer.minutesLeft, isMovie = false))
        assertEquals("Sleep timer: end of this movie", SleepTimer.buttonLabel(timer.setting, timer.minutesLeft, isMovie = true))
    }

    @Test
    fun `labels use the TV's wording`() {
        assertEquals("Sleep timer", SleepTimer.buttonLabel(null, null, isMovie = false))
        assertEquals("Sleep timer: 12 min left", SleepTimer.buttonLabel(SleepTimerSetting.Minutes(15, 0), 12, isMovie = false))
        assertEquals("Off", SleepTimer.choiceLabel(null, isMovie = false))
        assertEquals("45 minutes", SleepTimer.choiceLabel(SleepTimerChoice.Minutes(45), isMovie = false))
        assertEquals("End of this movie", SleepTimer.choiceLabel(SleepTimerChoice.EndOfTitle, isMovie = true))
    }

    @Test
    fun `prompt seconds round up from the deadline`() {
        assertEquals(60, SleepTimer.promptSecondsLeft(60_000, 0))
        assertEquals(1, SleepTimer.promptSecondsLeft(60_000, 59_001))
        assertNull(SleepTimer.promptSecondsLeft(60_000, 60_000))
        assertEquals(1, SleepTimer.minutesLeft(1))
        assertEquals(2, SleepTimer.minutesLeft(SleepTimer.MINUTE_MS + 1))
    }
}
