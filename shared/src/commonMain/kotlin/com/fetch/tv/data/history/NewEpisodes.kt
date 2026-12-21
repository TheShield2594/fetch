package com.fetch.tv.data.history

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * Home's New episodes row, as the Android TV's `newEpisodeItems` builds it (#815): the next
 * unwatched episode of each followed show, when it came out in the last [WINDOW_DAYS] days.
 * Continue Watching's Next Up cards are those episodes already, so the row reads them rather than
 * asking the addons again. A shuffled show has no single next episode, and an episode not out yet
 * or without a known air date is left out. Newest first, one card per show.
 *
 * Worked out by day (an air date is a day here, `yyyy-MM-dd`), where the Android TV counts seven
 * times 24 hours from the air time: the same week, without the seventh day's evening.
 */
object NewEpisodes {
    const val WINDOW_DAYS = 6

    /** One Next Up card as the row needs it. */
    data class Candidate<T>(
        val item: T,
        val contentId: String,
        /** `yyyy-MM-dd`, when known. */
        val airDate: String?,
        val upNext: Boolean,
        val shuffles: Boolean,
        val upcoming: Boolean
    )

    fun <T> pick(candidates: List<Candidate<T>>, today: LocalDate): List<T> = candidates.asSequence()
        .filter { it.upNext && !it.shuffles && !it.upcoming }
        .mapNotNull { candidate -> parse(candidate.airDate)?.let { candidate to it } }
        .filter { (_, aired) -> aired.daysUntil(today) in 0..WINDOW_DAYS }
        .sortedByDescending { it.second }
        .distinctBy { it.first.contentId }
        .map { it.first.item }
        .toList()

    /** When an episode came out, as its card says it (the Android TV's `AirDay`). */
    sealed class AirDay {
        data object Today : AirDay()
        data object Yesterday : AirDay()
        data class Weekday(val day: DayOfWeek) : AirDay()
    }

    fun airDay(airDate: String?, today: LocalDate): AirDay? {
        val aired = parse(airDate) ?: return null
        return when (aired.daysUntil(today)) {
            0 -> AirDay.Today
            1 -> AirDay.Yesterday
            else -> AirDay.Weekday(aired.dayOfWeek)
        }
    }

    private fun parse(date: String?): LocalDate? =
        date?.trim()?.take(10)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}
