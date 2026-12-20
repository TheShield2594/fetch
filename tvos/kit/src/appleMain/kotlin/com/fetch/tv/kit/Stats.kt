package com.fetch.tv.kit

import com.fetch.tv.data.website.api.StatsBadge
import com.fetch.tv.data.website.api.StatsBadgeKind
import com.fetch.tv.data.website.api.WebsiteDetailedStats
import com.fetch.tv.data.website.api.WebsiteGenreCount
import com.fetch.tv.data.website.api.WebsiteRatedTitle
import com.fetch.tv.data.website.api.WebsiteStatsRules
import com.fetch.tv.data.website.api.WebsiteWatchStats
import com.fetch.tv.data.website.api.WebsiteYearInReview

/** What a badge counts (`StatsBadgeKinds.shared` in Swift). */
object StatsBadgeKinds {
    const val MOVIES = "movies"
    const val EPISODES = "episodes"
    const val STREAK = "streak"
}

/** A badge: [threshold] of [kind] (one of [StatsBadgeKinds]); [value] is how far along the profile is. */
class StatsBadgeSummary(val kind: String, val threshold: Int, val value: Int)

/** One month of the chart: [month] 0-based, of [year]. */
class MonthSummary(val month: Int, val year: Int, val movies: Int, val episodes: Int) {
    val total: Int get() = movies + episodes
}

class GenreSummary(val name: String, val count: Int)

/** A rated title; [rating] as the website prints it (out of ten, or stars out of five in a year in review). */
class RatedTitleSummary(val id: String, val type: String, val name: String, val poster: String?, val rating: String?)

/**
 * The profile's watch statistics, as the Android TV's Stats screen shows them: the Fetch
 * website's ([fromWebsite]), or worked out on this Apple TV from the profile's watch history.
 * [monthChange] and [monthChangePercent] compare this month with the last: [hasMonthChange]
 * false when there aren't two months, [monthChangePercent] -1 when last month had none.
 */
class StatsSummary(
    val movies: Int,
    val episodes: Int,
    val plays: Int,
    val playsThisWeek: Int,
    val currentStreak: Int,
    val longestStreak: Int,
    val earned: List<StatsBadgeSummary>,
    val upcoming: List<StatsBadgeSummary>,
    val monthly: List<MonthSummary>,
    val hasMonthChange: Boolean,
    val monthChange: Int,
    val monthChangePercent: Int,
    val genres: List<GenreSummary>,
    val topRated: List<RatedTitleSummary>,
    /** The years the year in review offers, this one first. */
    val years: List<Int>,
    /** False when worked out on this Apple TV from the watch history, for a profile the website doesn't have. */
    val fromWebsite: Boolean,
    /** Worked out here: genres and ratings cover only the most recently watched titles. */
    val detailsPartial: Boolean,
    /** Worked out here: some of what was watched has no date, so it counts in the totals but not by day. */
    val datesPartial: Boolean
) {
    val isEmpty: Boolean get() = movies == 0 && episodes == 0
}

/** A year in review; [busiestMonth] 0-based, -1 when none. */
class YearReviewSummary(
    val year: Int,
    val movies: Int,
    val episodes: Int,
    val hours: Int,
    val genres: List<GenreSummary>,
    val topRated: List<RatedTitleSummary>,
    val busiestMonth: Int,
    val busiestMonthCount: Int
)

private fun StatsBadge.toSummary() = StatsBadgeSummary(
    when (kind) {
        StatsBadgeKind.MOVIES -> StatsBadgeKinds.MOVIES
        StatsBadgeKind.EPISODES -> StatsBadgeKinds.EPISODES
        StatsBadgeKind.STREAK -> StatsBadgeKinds.STREAK
    },
    threshold,
    value
)

private fun WebsiteGenreCount.toSummary() = GenreSummary(genre, count)

private fun WebsiteRatedTitle.toSummary(stars: Boolean) = RatedTitleSummary(
    id = imdbId,
    type = if (type == "series" || type == "show" || type == "tv") "series" else "movie",
    name = name?.takeIf { it.isNotBlank() } ?: imdbId,
    poster = poster,
    rating = rating?.let { if (stars) WebsiteStatsRules.formatStars(it) else WebsiteStatsRules.formatTenPointRating(it) }
)

internal fun statsSummary(
    totals: WebsiteWatchStats,
    detailed: WebsiteDetailedStats,
    currentYear: Int,
    allowed: (WebsiteRatedTitle) -> Boolean,
    fromWebsite: Boolean = true,
    detailsPartial: Boolean = false,
    datesPartial: Boolean = false
): StatsSummary {
    val badges = WebsiteStatsRules.badges(totals.totalMovies, totals.totalEpisodes, detailed.longestStreak)
    val change = WebsiteStatsRules.monthOverMonth(detailed.monthly)
    return StatsSummary(
        movies = totals.totalMovies,
        episodes = totals.totalEpisodes,
        plays = totals.totalPlays,
        playsThisWeek = totals.playsThisWeek,
        currentStreak = detailed.currentStreak,
        longestStreak = detailed.longestStreak,
        earned = badges.earned.map { it.toSummary() },
        upcoming = badges.upcoming.map { it.toSummary() },
        monthly = detailed.monthly.mapNotNull { month ->
            val index = WebsiteStatsRules.monthIndexOf(month.month) ?: return@mapNotNull null
            val year = WebsiteStatsRules.yearOf(month.month) ?: return@mapNotNull null
            MonthSummary(index, year, month.movies, month.episodes)
        },
        hasMonthChange = change != null,
        monthChange = change?.diff ?: 0,
        monthChangePercent = change?.percent ?: -1,
        genres = detailed.genreDistribution.filter { it.genre.isNotBlank() && it.count > 0 }.map { it.toSummary() },
        topRated = detailed.topRated.filter(allowed).map { it.toSummary(stars = false) },
        years = WebsiteStatsRules.yearOptions(currentYear),
        fromWebsite = fromWebsite,
        detailsPartial = detailsPartial,
        datesPartial = datesPartial
    )
}

internal fun yearReviewSummary(review: WebsiteYearInReview, allowed: (WebsiteRatedTitle) -> Boolean) = YearReviewSummary(
    year = review.year,
    movies = review.totalMovies,
    episodes = review.totalEpisodes,
    hours = review.totalRuntimeMinutes / 60,
    genres = review.topGenres.filter { it.genre.isNotBlank() }.map { it.toSummary() },
    topRated = review.topRated.filter(allowed).map { it.toSummary(stars = true) },
    busiestMonth = review.busiestMonth?.takeIf { it in 0..11 && review.busiestMonthCount > 0 } ?: -1,
    busiestMonthCount = review.busiestMonthCount
)
