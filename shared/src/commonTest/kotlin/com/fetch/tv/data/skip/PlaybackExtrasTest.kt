package com.fetch.tv.data.skip

import com.fetch.tv.core.player.NextEpisodeCardRules
import com.fetch.tv.core.player.PlayerExtrasSettings
import com.fetch.tv.core.player.SkipSegmentKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackExtrasTest {
    private val intro = SkipSegment(SkipSegmentKind.INTRO, 60.0, 150.0, "introdb")
    private val credits = SkipSegment(SkipSegmentKind.OUTRO, 1300.0, 1380.0, "introdb")

    @Test
    fun `the Skip button shows during a segment with the TV's wording`() {
        val extras = PlaybackExtras(listOf(intro), PlayerExtrasSettings(), hasNext = false)
        assertNull(extras.at(30.0, 1400.0).button)
        val button = extras.at(70.0, 1400.0).button!!
        assertEquals("Skip Intro", button.label)
        assertEquals(150.0, button.targetSec)
        assertEquals(90_000, button.autoHideMs)
        assertNull(extras.at(70.0, 1400.0).autoSkipTo)
    }

    @Test
    fun `turning the button off hides it`() {
        val extras = PlaybackExtras(listOf(intro), PlayerExtrasSettings(skipButton = false), hasNext = false)
        assertNull(extras.at(70.0, 1400.0).button)
    }

    @Test
    fun `an auto-skipped segment is skipped once`() {
        val extras = PlaybackExtras(listOf(intro), PlayerExtrasSettings(autoSkip = setOf(SkipSegmentKind.INTRO)), hasNext = false)
        val first = extras.at(61.0, 1400.0)
        assertEquals(150.0, first.autoSkipTo)
        assertEquals(intro, first.autoSkipped)
        assertNull(extras.at(62.0, 1400.0).autoSkipTo)
    }

    @Test
    fun `credits that end well before the file go to the scene after them`() {
        val extras = PlaybackExtras(listOf(credits), PlayerExtrasSettings(), hasNext = true)
        val state = extras.at(1310.0, 1500.0)
        assertEquals("Skip to Post-Credits", state.button?.label)
        assertEquals(1380.0, state.button?.targetSec)
    }

    @Test
    fun `Up Next shows when the credits start and its countdown runs at once`() {
        val extras = PlaybackExtras(listOf(credits), PlayerExtrasSettings(), hasNext = true)
        assertFalse(extras.at(1200.0, 1385.0).upNext)
        val state = extras.at(1301.0, 1385.0)
        assertTrue(state.upNext)
        assertTrue(state.countdownMayStart)
    }

    @Test
    fun `without credits the threshold shows the card and the countdown waits for the end`() {
        val settings = PlayerExtrasSettings(threshold = NextEpisodeCardRules.Threshold.MinutesBeforeEnd(2f), countdownSeconds = 8)
        val extras = PlaybackExtras(emptyList(), settings, hasNext = true)
        assertFalse(extras.at(1270.0, 1400.0).upNext)
        val early = extras.at(1290.0, 1400.0)
        assertTrue(early.upNext)
        assertFalse(early.countdownMayStart)
        assertTrue(extras.at(1393.0, 1400.0).countdownMayStart)
    }

    @Test
    fun `with no next episode Up Next never shows`() {
        val extras = PlaybackExtras(emptyList(), PlayerExtrasSettings(), hasNext = false)
        assertFalse(extras.at(1399.0, 1400.0).upNext)
    }

    @Test
    fun `a movie looks up its recommendation ahead of the card and shows it at the credits`() {
        val movieCredits = SkipSegment(SkipSegmentKind.MOVIE_CREDITS, 5500.0, 5950.0, "introdb")
        val extras = PlaybackExtras(listOf(movieCredits), PlayerExtrasSettings(), hasNext = false, isMovie = true)
        assertTrue(extras.usesPostPlay)
        assertFalse(extras.at(1000.0, 6000.0).postPlayPrefetch)
        val ahead = extras.at(5300.0, 6000.0)
        assertTrue(ahead.postPlayPrefetch)
        assertFalse(ahead.postPlay)
        assertTrue(extras.at(5500.0, 6000.0).postPlay)
        assertFalse(extras.at(5500.0, 6000.0).upNext)
    }

    @Test
    fun `a show's last episode ends on a recommendation where Up Next would show`() {
        val last = PlaybackExtras(listOf(credits), PlayerExtrasSettings(), hasNext = false)
        assertFalse(last.at(1200.0, 1385.0).postPlay)
        assertTrue(last.at(1301.0, 1385.0).postPlay)
        val more = PlaybackExtras(listOf(credits), PlayerExtrasSettings(), hasNext = true)
        assertFalse(more.usesPostPlay)
        assertFalse(more.at(1301.0, 1385.0).postPlay)
        assertFalse(more.at(1301.0, 1385.0).postPlayPrefetch)
    }

    @Test
    fun `turning recommendations off keeps them away`() {
        val extras = PlaybackExtras(emptyList(), PlayerExtrasSettings(postPlay = false), hasNext = false, isMovie = true)
        assertFalse(extras.usesPostPlay)
        assertFalse(extras.at(5990.0, 6000.0).postPlay)
    }

    @Test
    fun `the next episode's sources are asked for the lead time before its card would show`() {
        // Minutes before the end (2 min) is the default: the card shows at 1380 s of 1500.
        val settings = PlayerExtrasSettings(preloadNextEpisode = true, sourceTimeoutSeconds = 20)
        val extras = PlaybackExtras(emptyList(), settings, hasNext = true)
        assertFalse(extras.at(1359.0, 1500.0).preloadNext)
        assertTrue(extras.at(1360.0, 1500.0).preloadNext)
        assertFalse(extras.at(1360.0, 1500.0).upNext)
    }

    @Test
    fun `the preload lead is the auto-play wait - between 10 and 30 seconds`() {
        assertEquals(10.0, PlayerExtrasSettings(sourceTimeoutSeconds = 0).preloadLeadSec)
        assertEquals(15.0, PlayerExtrasSettings(sourceTimeoutSeconds = 15).preloadLeadSec)
        // The Android TV's Unlimited.
        assertEquals(30.0, PlayerExtrasSettings(sourceTimeoutSeconds = Int.MAX_VALUE).preloadLeadSec)
    }

    @Test
    fun `nothing is preloaded with the setting off - without a next episode - or before the length is known`() {
        val on = PlayerExtrasSettings(preloadNextEpisode = true)
        assertFalse(PlaybackExtras(emptyList(), PlayerExtrasSettings(), hasNext = true).at(1490.0, 1500.0).preloadNext)
        assertFalse(PlaybackExtras(emptyList(), on, hasNext = false).at(1490.0, 1500.0).preloadNext)
        assertFalse(PlaybackExtras(emptyList(), on, hasNext = true).at(10.0, 0.0).preloadNext)
    }

    @Test
    fun `a file shorter than the card's window preloads near its end`() {
        // Percent 100 shows the card only at the very end: the end of the file still preloads.
        val settings = PlayerExtrasSettings(preloadNextEpisode = true, threshold = NextEpisodeCardRules.Threshold.Percent(100f))
        val extras = PlaybackExtras(emptyList(), settings, hasNext = true)
        assertFalse(extras.at(1400.0, 1500.0).preloadNext)
        assertTrue(extras.at(1490.0, 1500.0).preloadNext)
    }
}
