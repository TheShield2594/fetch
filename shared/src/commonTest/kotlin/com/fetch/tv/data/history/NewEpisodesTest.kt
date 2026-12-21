package com.fetch.tv.data.history

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NewEpisodesTest {
    private val today = LocalDate(2026, 12, 21) // a Monday

    private fun card(id: String, show: String, aired: String?, upNext: Boolean = true, shuffles: Boolean = false, upcoming: Boolean = false) =
        NewEpisodes.Candidate(id, show, aired, upNext, shuffles, upcoming)

    @Test
    fun `next up episodes out this week - newest first - one per show`() {
        val picked = NewEpisodes.pick(
            listOf(
                card("a", "tt1", "2026-12-19"),
                card("b", "tt2", "2026-12-21"),
                card("c", "tt3", "2026-12-15"),
                card("d", "tt4", "2026-12-14"), // a week ago: out of the window
                card("e", "tt2", "2026-12-20")
            ),
            today
        )
        assertEquals(listOf("b", "a", "c"), picked)
    }

    @Test
    fun `in-progress, shuffled, upcoming and undated cards are left out`() {
        val picked = NewEpisodes.pick(
            listOf(
                card("a", "tt1", "2026-12-20", upNext = false),
                card("b", "tt2", "2026-12-20", shuffles = true),
                card("c", "tt3", "2026-12-22", upcoming = true),
                card("d", "tt4", "2026-12-23"),
                card("e", "tt5", null),
                card("f", "tt6", "not a date")
            ),
            today
        )
        assertEquals(emptyList(), picked)
    }

    @Test
    fun `the card says the day it aired`() {
        assertEquals(NewEpisodes.AirDay.Today, NewEpisodes.airDay("2026-12-21", today))
        assertEquals(NewEpisodes.AirDay.Yesterday, NewEpisodes.airDay("2026-12-20T00:00:00.000Z", today))
        assertEquals(NewEpisodes.AirDay.Weekday(DayOfWeek.THURSDAY), NewEpisodes.airDay("2026-12-17", today))
        assertNull(NewEpisodes.airDay(null, today))
    }
}
