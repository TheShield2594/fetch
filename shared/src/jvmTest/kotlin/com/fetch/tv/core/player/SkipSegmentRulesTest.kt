package com.fetch.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipSegmentRulesTest {
    private fun span(kind: SkipSegmentKind, start: Double, end: Double) = SkipSpan(kind, start, end)
    private val self: (SkipSpan) -> SkipSpan = { it }

    @Test
    fun `the active segment is never a post-credits scene`() {
        val scene = span(SkipSegmentKind.POST_CREDITS, 100.0, 120.0)
        val intro = span(SkipSegmentKind.INTRO, 10.0, 40.0)
        assertEquals(intro, SkipSegmentRules.active(listOf(scene, intro), 20.0, self))
        assertNull(SkipSegmentRules.active(listOf(scene, intro), 110.0, self))
        assertNull(SkipSegmentRules.active(listOf(intro), 40.0, self))
    }

    @Test
    fun `skipping credits lands on the first reported scene after them`() {
        val credits = span(SkipSegmentKind.MOVIE_CREDITS, 100.0, 200.0)
        val later = span(SkipSegmentKind.POST_CREDITS, 260.0, 280.0)
        val first = span(SkipSegmentKind.POST_CREDITS, 210.0, 230.0)
        assertEquals(
            PostCreditsTarget.Reported(first),
            SkipSegmentRules.followingPostCredits(credits, listOf(credits, later, first), 300.0, self),
        )
    }

    @Test
    fun `a gap after the credits longer than five seconds is guessed to be a scene`() {
        val outro = span(SkipSegmentKind.OUTRO, 100.0, 200.0)
        assertEquals(PostCreditsTarget.Guessed(200.0, 206.0), SkipSegmentRules.followingPostCredits(outro, listOf(outro), 206.0, self))
        assertNull(SkipSegmentRules.followingPostCredits(outro, listOf(outro), 205.0, self))
        val openEnded = span(SkipSegmentKind.OUTRO, 100.0, SkipSpan.OPEN_END)
        assertNull(SkipSegmentRules.followingPostCredits(openEnded, listOf(openEnded), 300.0, self))
    }

    @Test
    fun `only credits lead to a post-credits scene`() {
        val intro = span(SkipSegmentKind.INTRO, 0.0, 30.0)
        assertNull(SkipSegmentRules.followingPostCredits(intro, listOf(intro), 300.0, self))
    }

    @Test
    fun `the button stays up for the segment's length within ten seconds and two minutes`() {
        assertEquals(10_000, SkipSegmentRules.autoHideMs(null))
        assertEquals(10_000, SkipSegmentRules.autoHideMs(span(SkipSegmentKind.INTRO, 0.0, 4.0)))
        assertEquals(30_000, SkipSegmentRules.autoHideMs(span(SkipSegmentKind.INTRO, 0.0, 30.0)))
        assertEquals(120_000, SkipSegmentRules.autoHideMs(span(SkipSegmentKind.OUTRO, 0.0, 600.0)))
        assertEquals(10_000, SkipSegmentRules.autoHideMs(span(SkipSegmentKind.OUTRO, 0.0, SkipSpan.OPEN_END)))
    }

    @Test
    fun `a dismissed or timed-out button comes back only with the controls`() {
        assertTrue(SkipSegmentRules.visible(hasActive = true, dismissed = false, controlsVisible = false, autoHidden = false))
        assertFalse(SkipSegmentRules.visible(hasActive = true, dismissed = true, controlsVisible = false, autoHidden = false))
        assertTrue(SkipSegmentRules.visible(hasActive = true, dismissed = true, controlsVisible = true, autoHidden = true))
        assertFalse(SkipSegmentRules.visible(hasActive = false, dismissed = false, controlsVisible = true, autoHidden = false))
    }
}
