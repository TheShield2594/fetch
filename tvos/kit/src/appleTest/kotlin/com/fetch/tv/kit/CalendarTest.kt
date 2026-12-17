package com.fetch.tv.kit

import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class CalendarTest {

    private val today = LocalDate(2026, 12, 17)

    private fun entry(
        id: String,
        airDate: String,
        name: String = id,
        season: Int? = 1,
        episode: Int? = 1,
        airsAt: String? = null,
        kind: String? = null,
        finale: String? = null
    ) = WebsiteCalendarEntry(id, name, season = season, episode = episode, airDate = airDate, airsAt = airsAt, kind = kind, finale = finale)

    @Test
    fun `days ahead come first in date order - then an unreadable date - then the past newest first`() {
        val days = groupCalendar(
            listOf(
                entry("tt1", "2026-12-20"),
                entry("tt2", "2026-12-15"),
                entry("tt3", "2026-12-17"),
                entry("tt4", "someday"),
                entry("tt5", "2026-12-18"),
                entry("tt6", "2026-12-12")
            ),
            today,
            TimeZone.UTC
        )
        assertEquals(listOf("2026-12-17", "2026-12-18", "2026-12-20", null, "2026-12-15", "2026-12-12"), days.map { it.date })
        assertEquals(
            listOf(CalendarDayKinds.TODAY, CalendarDayKinds.TOMORROW, CalendarDayKinds.LATER, CalendarDayKinds.LATER, CalendarDayKinds.PAST, CalendarDayKinds.PAST),
            days.map { it.kind }
        )
    }

    @Test
    fun `an air time puts the entry on its local day - and orders the day before untimed entries`() {
        // 02:00 UTC on the 18th is the evening of the 17th in New York.
        val days = groupCalendar(
            listOf(
                entry("tt1", "2026-12-17", name = "Zed"),
                entry("tt2", "2026-12-18", airsAt = "2026-12-18T02:00:00Z"),
                entry("tt3", "2026-12-17", name = "Able")
            ),
            today,
            TimeZone.of("America/New_York")
        )
        assertEquals(listOf("2026-12-17"), days.map { it.date })
        assertEquals(listOf("tt2", "tt3", "tt1"), days.single().entries.map { it.seriesId })
    }

    @Test
    fun `an episode listed twice shows once - and badges follow finales before premieres`() {
        val days = groupCalendar(
            listOf(
                entry("tt1", "2026-12-17", episode = 1, kind = "premiere"),
                entry("tt1", "2026-12-17", episode = 1, kind = "premiere"),
                entry("tt2", "2026-12-17", episode = 10, kind = "premiere", finale = "season"),
                entry("tt3", "2026-12-17", season = null, episode = null)
            ),
            today,
            TimeZone.UTC
        )
        val entries = days.single().entries
        assertEquals(listOf("tt1", "tt2", "tt3"), entries.map { it.seriesId })
        assertEquals(listOf(CalendarBadges.PREMIERE, CalendarBadges.SEASON_FINALE, null), entries.map { it.badge })
        assertEquals(true, entries.last().isMovie)
        assertNull(entries.last().wide)
    }
}
