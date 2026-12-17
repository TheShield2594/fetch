package com.fetch.tv.kit

import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime

/**
 * One row of the calendar: an episode ([season] and [episode] above 0) or a film's release.
 * [airsAt] is when it airs, in ms since 1970, 0 when only the day is known. [badge] is one of
 * [CalendarBadges] or null. [key] names the entry for a watched mark.
 */
class CalendarEntrySummary(
    val seriesId: String,
    val seriesName: String,
    val poster: String?,
    /** The episode's still, else the title's backdrop; null when neither. */
    val wide: String?,
    val season: Int,
    val episode: Int,
    val episodeName: String?,
    val overview: String?,
    val isMovie: Boolean,
    val airsAt: Long,
    val watched: Boolean,
    val badge: String?,
    val key: String
)

/**
 * One day of the calendar. [date] is `YYYY-MM-DD`, null for entries whose date couldn't be read
 * (shown last). [kind] is one of [CalendarDayKinds].
 */
class CalendarDaySummary(val date: String?, val kind: String, val entries: List<CalendarEntrySummary>)

object CalendarDayKinds {
    const val PAST = "past"
    const val TODAY = "today"
    const val TOMORROW = "tomorrow"
    const val LATER = "later"
}

object CalendarBadges {
    const val PREMIERE = "premiere"
    const val SEASON_FINALE = "season_finale"
    const val SERIES_FINALE = "series_finale"
    const val MID_SEASON_FINALE = "mid_season_finale"
}

/** How many days back the calendar also reads, for what aired recently and whether it was watched. */
internal const val CALENDAR_PAST_DAYS = 7

internal fun calendarEntryKey(seriesId: String, season: Int?, episode: Int?): String = "$seriesId:${season ?: 0}:${episode ?: 0}"

private fun parseAirDate(value: String): LocalDate? = try {
    LocalDate.parse(value.trim())
} catch (_: IllegalArgumentException) {
    null
}

private fun airsAtMillis(entry: WebsiteCalendarEntry): Long? = entry.airsAt?.takeIf { it.isNotBlank() }?.let { parseIsoInstantMillis(it.trim()) }

/** The local day [entry] airs: from its air time where known, else its `airDate`. */
private fun calendarDay(entry: WebsiteCalendarEntry, zone: TimeZone): LocalDate? =
    airsAtMillis(entry)?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(zone).date } ?: parseAirDate(entry.airDate)

private fun dayKind(date: LocalDate, today: LocalDate): String = when (val offset = today.daysUntil(date)) {
    0 -> CalendarDayKinds.TODAY
    1 -> CalendarDayKinds.TOMORROW
    else -> if (offset < 0) CalendarDayKinds.PAST else CalendarDayKinds.LATER
}

private fun badgeOf(entry: WebsiteCalendarEntry): String? = when {
    entry.isMovie -> null
    entry.finale == "series" -> CalendarBadges.SERIES_FINALE
    entry.finale == "season" -> CalendarBadges.SEASON_FINALE
    entry.finale == "mid_season" -> CalendarBadges.MID_SEASON_FINALE
    entry.kind == "premiere" -> CalendarBadges.PREMIERE
    else -> null
}

private fun WebsiteCalendarEntry.toSummary(): CalendarEntrySummary {
    val key = calendarEntryKey(seriesImdbId, season, episode)
    return CalendarEntrySummary(
        seriesId = seriesImdbId,
        seriesName = seriesName,
        poster = poster?.takeIf { it.isNotBlank() },
        wide = still?.takeIf { it.isNotBlank() } ?: backdrop?.takeIf { it.isNotBlank() },
        season = season ?: 0,
        episode = episode ?: 0,
        episodeName = episodeName?.takeIf { it.isNotBlank() },
        overview = overview?.takeIf { it.isNotBlank() },
        isMovie = isMovie,
        airsAt = airsAtMillis(this) ?: 0,
        watched = watched,
        badge = badgeOf(this),
        key = key
    )
}

/**
 * The entries grouped by local air day, as the Android TV groups them: the days ahead earliest
 * first, then the past days newest first; within a day, those with a known air time first in
 * time order, then by series name. An entry's day is its local air day where its air time is
 * known (so a 02:00 UTC premiere sits on the evening before in the Americas). An air date in a
 * shape this can't read is kept, under a day of its own after the days ahead. An episode listed
 * twice appears once.
 */
internal fun groupCalendar(
    entries: List<WebsiteCalendarEntry>,
    today: LocalDate,
    zone: TimeZone
): List<CalendarDaySummary> {
    val unique = entries.distinctBy { calendarEntryKey(it.seriesImdbId, it.season, it.episode) }
    val (dated, undated) = unique.partition { calendarDay(it, zone) != null }
    val order = compareBy<WebsiteCalendarEntry, Long?>(nullsLast()) { airsAtMillis(it) }
        .thenBy { it.seriesName.lowercase() }
        .thenBy { it.season ?: 0 }
        .thenBy { it.episode ?: 0 }
    val days = dated.groupBy { calendarDay(it, zone)!! }
        .toList()
        .sortedBy { it.first }
        .map { (date, dayEntries) ->
            CalendarDaySummary(date.toString(), dayKind(date, today), dayEntries.sortedWith(order).map { it.toSummary() })
        }
    val (past, ahead) = days.partition { it.kind == CalendarDayKinds.PAST }
    val unknown = if (undated.isEmpty()) emptyList() else listOf(CalendarDaySummary(null, CalendarDayKinds.LATER, undated.map { it.toSummary() }))
    return ahead + unknown + past.reversed()
}
