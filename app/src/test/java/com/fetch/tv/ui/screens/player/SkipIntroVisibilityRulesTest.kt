package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.repository.SkipInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipIntroVisibilityRulesTest {

    private val intro = SkipInterval(
        startTime = 10.0,
        endTime = 70.0,
        type = "intro",
        provider = "introdb",
    )

    private val intervals = listOf(intro)

    // ── Interval matching (ViewModel) ──────────────────────────────────────

    @Test
    fun `interval is inactive before start`() {
        assertNull(nextActiveSkipInterval(intervals, positionMs = 9_999L))
    }

    @Test
    fun `interval is active at start boundary`() {
        assertEquals(intro, nextActiveSkipInterval(intervals, positionMs = 10_000L))
    }

    @Test
    fun `interval stays active through mid segment`() {
        assertEquals(intro, nextActiveSkipInterval(intervals, positionMs = 40_000L))
    }

    @Test
    fun `interval stays active in the final half-second of the segment`() {
        assertNotNull(nextActiveSkipInterval(intervals, positionMs = 69_600L))
        assertEquals(intro, nextActiveSkipInterval(intervals, positionMs = 69_999L))
    }

    @Test
    fun `interval clears exactly at endTime`() {
        assertNull(nextActiveSkipInterval(intervals, positionMs = 70_000L))
        assertNull(nextActiveSkipInterval(intervals, positionMs = 120_000L))
    }

    @Test
    fun `empty intervals always resolve to null`() {
        assertNull(nextActiveSkipInterval(emptyList(), positionMs = 30_000L))
    }

    @Test
    fun `state transition clears previous active when playhead exits`() {
        val whileInside = nextActiveSkipInterval(intervals, positionMs = 30_000L)
        assertEquals(intro, whileInside)

        val afterExit = nextActiveSkipInterval(intervals, positionMs = 70_000L)
        assertNull(
            "activeSkipInterval must become null once playhead leaves the segment",
            afterExit,
        )
    }

    // ── Button visibility (SkipIntroButton) ────────────────────────────────

    @Test
    fun `button visible when interval active and not dismissed or auto-hidden`() {
        assertTrue(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = false,
                controlsVisible = false,
                autoHidden = false,
            )
        )
    }

    @Test
    fun `button auto-hides after timeout while controls are hidden`() {
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = false,
                controlsVisible = false,
                autoHidden = true,
            )
        )
    }

    @Test
    fun `auto-hidden button reappears only while controls are visible`() {
        assertTrue(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = false,
                controlsVisible = true,
                autoHidden = true,
            )
        )
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = false,
                controlsVisible = false,
                autoHidden = true,
            )
        )
    }

    @Test
    fun `manually dismissed button stays hidden until controls are shown`() {
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = true,
                controlsVisible = false,
                autoHidden = false,
            )
        )
        assertTrue(
            isSkipIntroButtonVisible(
                hasActiveInterval = true,
                dismissed = true,
                controlsVisible = true,
                autoHidden = false,
            )
        )
    }

    @Test
    fun `no active interval means button is never visible`() {
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = false,
                dismissed = false,
                controlsVisible = true,
                autoHidden = false,
            )
        )
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = false,
                dismissed = false,
                controlsVisible = false,
                autoHidden = false,
            )
        )
    }

    @Test
    fun `after interval clears auto-hidden state cannot keep button on screen`() {
        assertFalse(
            isSkipIntroButtonVisible(
                hasActiveInterval = false,
                dismissed = false,
                controlsVisible = false,
                autoHidden = false,
            )
        )
    }

    // ── Focus while overlays open (#2874) ─────────────────────────────────

    @Test
    fun `skip intro can accept focus when subtitle overlay is closed`() {
        assertTrue(isSkipIntroCanFocus(subtitleOverlayVisible = false))
    }

    @Test
    fun `skip intro cannot accept focus while subtitle selection overlay is open`() {
        // DPAD_DOWN past the last subtitle card must not escape onto Skip Intro.
        assertFalse(isSkipIntroCanFocus(subtitleOverlayVisible = true))
    }

    // ── Auto-hide countdown ────────────────────────────────────────────────

    @Test
    fun `auto-hide remaining duration is full timeout at progress zero`() {
        assertEquals(
            SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS,
            skipIntroAutoHideRemainingMs(progress = 0f),
        )
    }

    @Test
    fun `auto-hide remaining duration halves at mid progress`() {
        assertEquals(5_000, skipIntroAutoHideRemainingMs(progress = 0.5f))
    }

    @Test
    fun `auto-hide remaining duration collapses to 1ms when progress already complete`() {
        assertEquals(1, skipIntroAutoHideRemainingMs(progress = 1f))
    }

    // ── Auto-hide timeout (NuvioTV#3748) ───────────────────────────────────

    @Test
    fun `button stays up for the whole segment`() {
        assertEquals(60_000, skipIntroAutoHideTimeoutMs(intro))
    }

    @Test
    fun `short or open-ended segments use the default timeout`() {
        assertEquals(SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS, skipIntroAutoHideTimeoutMs(intro.copy(endTime = 15.0)))
        assertEquals(SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS, skipIntroAutoHideTimeoutMs(intro.copy(endTime = Double.MAX_VALUE)))
        assertEquals(SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS, skipIntroAutoHideTimeoutMs(null))
    }

    @Test
    fun `long credit segments are capped`() {
        assertEquals(
            MAX_SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS,
            skipIntroAutoHideTimeoutMs(intro.copy(type = "outro", endTime = 900.0))
        )
    }

    // ── findActiveSkipInterval ──

    @Test
    fun `post-credits scenes are never offered as a skip`() {
        val scene = SkipInterval(startTime = 100.0, endTime = 160.0, type = "post-credits", provider = "introdb")
        assertNull(findActiveSkipInterval(listOf(scene), positionMs = 120_000L))
    }

    @Test
    fun `a post-credits scene does not hide an overlapping skippable segment`() {
        val scene = SkipInterval(startTime = 100.0, endTime = 160.0, type = "post-credits", provider = "introdb")
        val credits = SkipInterval(startTime = 90.0, endTime = 130.0, type = "outro", provider = "introdb")
        assertEquals(credits, findActiveSkipInterval(listOf(scene, credits), positionMs = 120_000L))
    }

    @Test
    fun `overlapping segments resolve to the first one listed`() {
        val recap = SkipInterval(startTime = 0.0, endTime = 30.0, type = "recap", provider = "introdb")
        val early = intro.copy(startTime = 20.0)
        assertEquals(recap, findActiveSkipInterval(listOf(recap, early), positionMs = 25_000L))
        assertEquals(early, findActiveSkipInterval(listOf(early, recap), positionMs = 25_000L))
    }

    // ── followingPostCreditsScene ──

    private val movieCredits = SkipInterval(startTime = 5_500.0, endTime = 5_900.0, type = "movie-credits", provider = "introdb")
    private val movieDurationMs = 5_903_000L // 3 s after the credits: inside the autoplay gap

    private fun postCredits(start: Double, end: Double) =
        SkipInterval(startTime = start, endTime = end, type = "post-credits", provider = "introdb")

    @Test
    fun `only credits and outro segments can lead into a post-credits scene`() {
        val scene = postCredits(5_910.0, 5_950.0)
        assertNull(intro.followingPostCreditsScene(listOf(intro, scene), durationMs = 0L))
        assertNull(
            intro.copy(type = "recap", startTime = 5_500.0, endTime = 5_900.0)
                .followingPostCreditsScene(listOf(scene), durationMs = 0L)
        )
        for (type in listOf("movie-credits", "outro", "ed", "mixed-ed")) {
            assertEquals(type, scene, movieCredits.copy(type = type).followingPostCreditsScene(listOf(scene), durationMs = 0L))
        }
    }

    @Test
    fun `the earliest explicit scene after the credits is returned`() {
        val later = postCredits(5_960.0, 5_990.0)
        val first = postCredits(5_900.0, 5_930.0)
        assertEquals(first, movieCredits.followingPostCreditsScene(listOf(later, first, movieCredits), 6_000_000L))
    }

    @Test
    fun `an explicit scene that starts before the credits end is ignored`() {
        val overlapping = postCredits(5_850.0, 5_920.0)
        assertNull(movieCredits.followingPostCreditsScene(listOf(overlapping), movieDurationMs))
    }

    @Test
    fun `an explicit scene that starts past this release's end is ignored`() {
        val pastEnd = postCredits(5_910.0, 5_950.0)
        assertNull(movieCredits.followingPostCreditsScene(listOf(pastEnd), movieDurationMs))
    }

    @Test
    fun `an explicit scene that ends past this release's end is still returned`() {
        val runsOver = postCredits(5_901.0, 5_950.0)
        assertEquals(runsOver, movieCredits.followingPostCreditsScene(listOf(runsOver), movieDurationMs))
    }

    @Test
    fun `malformed explicit scenes are ignored`() {
        val malformed = listOf(
            postCredits(Double.NaN, 5_950.0),
            postCredits(5_910.0, Double.POSITIVE_INFINITY),
            postCredits(5_950.0, 5_920.0),
        )
        assertNull(movieCredits.followingPostCreditsScene(malformed, durationMs = 0L))
    }

    @Test
    fun `a long tail after the credits is guessed to be a post-credits scene`() {
        val guessed = movieCredits.followingPostCreditsScene(emptyList(), durationMs = 6_000_000L)
        assertEquals(
            SkipInterval(startTime = 5_900.0, endTime = 6_000.0, type = "post-credits", provider = "heuristic"),
            guessed
        )
    }

    @Test
    fun `a tail no longer than the autoplay gap is not a scene`() {
        val gapEndMs = 5_900_000L + PlayerNextEpisodeRules.POST_OUTRO_AUTOPLAY_GAP_MS
        assertNull(movieCredits.followingPostCreditsScene(emptyList(), durationMs = gapEndMs))
        assertNotNull(movieCredits.followingPostCreditsScene(emptyList(), durationMs = gapEndMs + 1L))
    }

    @Test
    fun `without a duration only explicit scenes are found`() {
        assertNull(movieCredits.followingPostCreditsScene(emptyList(), durationMs = 0L))
        val scene = postCredits(9_000.0, 9_100.0)
        assertEquals(scene, movieCredits.followingPostCreditsScene(listOf(scene), durationMs = 0L))
    }
}
