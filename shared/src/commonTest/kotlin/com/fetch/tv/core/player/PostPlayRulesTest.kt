package com.fetch.tv.core.player

import com.fetch.tv.core.player.PostPlayRules.Span
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PostPlayRulesTest {
    private val twoMinutes = NextEpisodeCardRules.Threshold.MinutesBeforeEnd(2f)

    @Test
    fun `a movie ends on a recommendation and a show only without a next episode`() {
        assertTrue(PostPlayRules.uses(isMovie = true, hasNextEpisode = false, enabled = true))
        assertTrue(PostPlayRules.uses(isMovie = false, hasNextEpisode = false, enabled = true))
        assertFalse(PostPlayRules.uses(isMovie = false, hasNextEpisode = true, enabled = true))
        assertFalse(PostPlayRules.uses(isMovie = true, hasNextEpisode = false, enabled = false))
    }

    @Test
    fun `without credits a movie's card shows at its threshold within the TV's limits`() {
        assertEquals(5760.0, PostPlayRules.movieTriggerSec(6000.0, 96, emptyList(), emptyList(), twoMinutes))
        assertEquals(4800.0, PostPlayRules.movieTriggerSec(6000.0, 50, emptyList(), emptyList(), twoMinutes))
    }

    @Test
    fun `credits that run to the end show the card as they start`() {
        val credits = listOf(Span(5500.0, 5950.0))
        assertEquals(5500.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, emptyList(), twoMinutes))
    }

    @Test
    fun `a long tail after the credits waits for the episode threshold's window`() {
        val credits = listOf(Span(5000.0, 5300.0))
        assertEquals(5880.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, emptyList(), twoMinutes))
        val percent = NextEpisodeCardRules.Threshold.Percent(99f)
        assertEquals(5940.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, emptyList(), percent), 0.001)
    }

    @Test
    fun `a post-credits scene plays out before the card even past the runtime`() {
        val credits = listOf(Span(5500.0, 5800.0))
        assertEquals(5900.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, listOf(Span(5810.0, 5900.0)), twoMinutes))
        assertEquals(6000.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, listOf(Span(5810.0, 6100.0)), twoMinutes))
        // A scene before the credits is a mid-film segment, not the ending.
        val toTheEnd = listOf(Span(5500.0, 5950.0))
        assertEquals(5500.0, PostPlayRules.movieTriggerSec(6000.0, 96, toTheEnd, listOf(Span(3000.0, 3100.0)), twoMinutes))
    }

    @Test
    fun `broken segments are ignored`() {
        val credits = listOf(Span(5900.0, 5800.0), Span(Double.NaN, 5000.0), Span(7000.0, 7100.0))
        assertEquals(5760.0, PostPlayRules.movieTriggerSec(6000.0, 96, credits, emptyList(), twoMinutes))
    }

    @Test
    fun `the lookup starts ahead of the card`() {
        // A movie: five percent before its card.
        assertFalse(PostPlayRules.prefetches(1000.0, 10_000.0, movieTriggerSec = 9600.0))
        assertTrue(PostPlayRules.prefetches(9100.0, 10_000.0, movieTriggerSec = 9600.0))
        // Ten minutes left is enough on its own.
        assertTrue(PostPlayRules.prefetches(9400.0, 10_000.0, movieTriggerSec = 9990.0))
        // An episode: from ninety percent.
        assertFalse(PostPlayRules.prefetches(1000.0, 2400.0, movieTriggerSec = null))
        assertTrue(PostPlayRules.prefetches(1800.0, 2400.0, movieTriggerSec = null))
        assertFalse(PostPlayRules.prefetches(10.0, 0.0, movieTriggerSec = null))
    }

    @Test
    fun `the card shows from its trigger`() {
        assertFalse(PostPlayRules.movieShows(5000.0, 6000.0, 5760.0))
        assertTrue(PostPlayRules.movieShows(5760.0, 6000.0, 5760.0))
        assertTrue(PostPlayRules.movieShows(7000.0, 6000.0, 5760.0))
        assertFalse(PostPlayRules.movieShows(10.0, 0.0, 0.0))
    }

    private data class Title(val id: String, val backdrop: Boolean = true)

    @Test
    fun `the card offers four unwatched titles led by one with a backdrop`() {
        val titles = listOf(
            Title("tt0", backdrop = false), Title("TT1"), Title("tt1"), Title("tt2"),
            Title("tt3"), Title("tt4"), Title("tt5"), Title("tt6"),
        )
        val chosen = PostPlayRules.choose(titles, { "movie:" + it.id }, setOf("movie:tt2", "movie:tt9"), { it.backdrop })
        assertEquals(listOf("TT1", "tt0", "tt3", "tt4"), chosen.map { it.id })
    }

    @Test
    fun `nothing left offers nothing`() {
        assertEquals(emptyList(), PostPlayRules.choose(listOf(Title("tt1")), { "movie:" + it.id }, setOf("MOVIE:TT1"), { it.backdrop }))
    }
}
