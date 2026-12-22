package com.fetch.tv.data.calendar

import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime

enum class CalendarDayKind { PAST, TODAY, TOMORROW, LATER }

/** What an episode opens or ends. */
enum class CalendarBadge { PREMIERE, SEASON_FINALE, SERIES_FINALE, MID_SEASON_FINALE }

/** One day of the calendar. [date] is null for entries whose date couldn't be read. */
data class CalendarDay(val date: LocalDate?, val kind: CalendarDayKind, val entries: List<WebsiteCalendarEntry>)

/** The calendar's days as the Android TV groups them, for the Apple TV and the desktop. */
object CalendarDays {
    /** Names [entry], for a watched mark. */
    fun key(entry: WebsiteCalendarEntry): String = "${entry.seriesImdbId}:${entry.season ?: 0}:${entry.episode ?: 0}"

    /** When [entry] airs, in ms since 1970; null when only the day is known. */
    fun airsAtMillis(entry: WebsiteCalendarEntry): Long? =
        entry.airsAt?.takeIf { it.isNotBlank() }?.let { parseIsoInstantMillis(it.trim()) }

    fun badge(entry: WebsiteCalendarEntry): CalendarBadge? = when {
        entry.isMovie -> null
        entry.finale == "series" -> CalendarBadge.SERIES_FINALE
        entry.finale == "season" -> CalendarBadge.SEASON_FINALE
        entry.finale == "mid_season" -> CalendarBadge.MID_SEASON_FINALE
        entry.kind == "premiere" -> CalendarBadge.PREMIERE
        else -> null
    }

    /** The local day [entry] airs: from its air time where known, else its `airDate`. */
    private fun day(entry: WebsiteCalendarEntry, zone: TimeZone): LocalDate? =
        airsAtMillis(entry)?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).date } ?: try {
            LocalDate.parse(entry.airDate.trim())
        } catch (_: IllegalArgumentException) {
            null
        }

    private fun kind(date: LocalDate, today: LocalDate): CalendarDayKind = when (val offset = today.daysUntil(date)) {
        0 -> CalendarDayKind.TODAY
        1 -> CalendarDayKind.TOMORROW
        else -> if (offset < 0) CalendarDayKind.PAST else CalendarDayKind.LATER
    }

    /**
     * The entries grouped by local air day: the days ahead earliest first, then the past days
     * newest first; within a day, those with a known air time first in time order, then by series
     * name. An entry's day is its local air day where its air time is known (so a 02:00 UTC
     * premiere sits on the evening before in the Americas). An air date in a shape this can't read
     * is kept, under a day of its own after the days ahead. An episode listed twice appears once.
     */
    fun group(entries: List<WebsiteCalendarEntry>, today: LocalDate, zone: TimeZone): List<CalendarDay> {
        val (dated, undated) = entries.distinctBy(::key).partition { day(it, zone) != null }
        val order = compareBy<WebsiteCalendarEntry, Long?>(nullsLast()) { airsAtMillis(it) }
            .thenBy { it.seriesName.lowercase() }
            .thenBy { it.season ?: 0 }
            .thenBy { it.episode ?: 0 }
        val days = dated.groupBy { day(it, zone)!! }
            .toList()
            .sortedBy { it.first }
            .map { (date, of) -> CalendarDay(date, kind(date, today), of.sortedWith(order)) }
        val (past, ahead) = days.partition { it.kind == CalendarDayKind.PAST }
        val unknown = if (undated.isEmpty()) emptyList() else listOf(CalendarDay(null, CalendarDayKind.LATER, undated))
        return ahead + unknown + past.reversed()
    }
}
