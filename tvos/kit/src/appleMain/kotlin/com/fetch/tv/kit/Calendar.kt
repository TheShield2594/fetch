package com.fetch.tv.kit

import com.fetch.tv.data.calendar.CalendarBadge
import com.fetch.tv.data.calendar.CalendarDayKind
import com.fetch.tv.data.calendar.CalendarDays
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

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

private fun dayKind(kind: CalendarDayKind): String = when (kind) {
    CalendarDayKind.PAST -> CalendarDayKinds.PAST
    CalendarDayKind.TODAY -> CalendarDayKinds.TODAY
    CalendarDayKind.TOMORROW -> CalendarDayKinds.TOMORROW
    CalendarDayKind.LATER -> CalendarDayKinds.LATER
}

private fun badgeOf(entry: WebsiteCalendarEntry): String? = when (CalendarDays.badge(entry)) {
    CalendarBadge.PREMIERE -> CalendarBadges.PREMIERE
    CalendarBadge.SEASON_FINALE -> CalendarBadges.SEASON_FINALE
    CalendarBadge.SERIES_FINALE -> CalendarBadges.SERIES_FINALE
    CalendarBadge.MID_SEASON_FINALE -> CalendarBadges.MID_SEASON_FINALE
    null -> null
}

private fun WebsiteCalendarEntry.toSummary(): CalendarEntrySummary {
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
        airsAt = CalendarDays.airsAtMillis(this) ?: 0,
        watched = watched,
        badge = badgeOf(this),
        key = CalendarDays.key(this)
    )
}

/** The entries grouped by local air day, as the Android TV groups them ([CalendarDays.group]). */
internal fun groupCalendar(
    entries: List<WebsiteCalendarEntry>,
    today: LocalDate,
    zone: TimeZone
): List<CalendarDaySummary> = CalendarDays.group(entries, today, zone).map { day ->
    CalendarDaySummary(day.date?.toString(), dayKind(day.kind), day.entries.map { it.toSummary() })
}
