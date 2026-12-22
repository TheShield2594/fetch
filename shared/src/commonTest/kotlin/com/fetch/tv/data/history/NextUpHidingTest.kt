package com.fetch.tv.data.history

import com.fetch.tv.data.local.NextUpDismissals
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NextUpHidingTest {
    private val today = LocalDate(2026, 12, 21)

    private fun card(episode: Int, aired: String? = "2026-12-01", upNext: Boolean = true, id: String = "tt1", type: String = "series") = ProgressEntry(
        contentId = id, contentType = type, name = "Show", videoId = "$id:1:$episode", season = 1, episode = episode,
        positionMs = if (upNext) 0 else 5, durationMs = 10, lastWatched = 1, upNext = upNext, airDate = aired
    )

    private fun dismissing(entry: ProgressEntry) = NextUpDismissals.fromStored(setOf(NextUpHiding.dismissalOf(entry, today, 9)!!.encode()))

    @Test
    fun aDismissalHidesTheShowsNextUpUntilALaterEpisodeIsOffered() {
        val dismissals = dismissing(card(2))
        assertTrue(NextUpHiding.hides(dismissals, card(2), today))
        assertFalse(NextUpHiding.hides(dismissals, card(3), today))
        assertFalse(NextUpHiding.hides(dismissals, card(2, upNext = false), today))
        assertFalse(NextUpHiding.hides(dismissals, card(2, id = "tt2"), today))
    }

    @Test
    fun anUnairedEpisodeDismissedComesBackWhenItAirs() {
        val dismissals = dismissing(card(2, aired = "2026-12-24"))
        assertTrue(NextUpHiding.hides(dismissals, card(2, aired = "2026-12-24"), today))
        assertFalse(NextUpHiding.hides(dismissals, card(2, aired = "2026-12-24"), LocalDate(2026, 12, 24)))
    }

    @Test
    fun removingAPartWatchedEpisodeHidesItsNextUpAndAMovieNothing() {
        assertTrue(NextUpHiding.hides(dismissing(card(2, upNext = false)), card(2), today))
        assertNull(NextUpHiding.dismissalOf(card(1, upNext = false, type = "movie"), today, 9))
    }

    @Test
    fun cardsRemovedHereComeBackOnceTheirDismissalIsGoneOrNoLongerHolds() {
        val file = ProgressFile(entries = listOf(card(2), card(3, id = "tt2")))
        val both = NextUpDismissals.fromStored(
            setOf(NextUpHiding.dismissalOf(card(2), today, 9)!!.encode(), NextUpHiding.dismissalOf(card(2, id = "tt2"), today, 9)!!.encode())
        )
        assertEquals(setOf("tt2"), NextUpHiding.returning(setOf("tt1", "tt2"), file, both, today))
        assertEquals(setOf("tt1", "tt2"), NextUpHiding.returning(setOf("tt1", "tt2"), file, NextUpDismissals.EMPTY, today))
    }
}
