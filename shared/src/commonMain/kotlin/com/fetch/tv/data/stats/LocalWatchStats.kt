package com.fetch.tv.data.stats

import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedMovieItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedShowItemDto
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.website.api.WebsiteDetailedStats
import com.fetch.tv.data.website.api.WebsiteGenreCount
import com.fetch.tv.data.website.api.WebsiteMonthlyCount
import com.fetch.tv.data.website.api.WebsiteRatedTitle
import com.fetch.tv.data.website.api.WebsiteWatchStats
import com.fetch.tv.data.website.api.WebsiteYearInReview
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

/*
 * Watch statistics worked out on the device for a profile the Fetch website doesn't have (which
 * works its own out): the Android TV's `LocalWatchStats` and `LocalStatsSource` rules, for the
 * Apple TV. They come out in the website's shapes so one screen shows either.
 *
 * The history they're built from has one date per movie and per episode: the last time it was
 * watched. So a title watched twice counts once, on its later date, where the website, which
 * keeps every play, would count both.
 */

enum class WatchKind { MOVIE, EPISODE }

/**
 * A movie, or one episode of a series, and when it was last watched (0 when that isn't known: it
 * counts in the totals, not by day). [titleId] is the movie's or the series' id.
 */
data class LocalWatch(
    val titleId: String,
    val kind: WatchKind,
    val watchedAtMs: Long,
    val plays: Int = 1
)

/** What's known about a watched movie or series. [rating] is the community score out of ten. */
data class LocalTitle(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val genres: List<String> = emptyList(),
    val runtimeMinutes: Int? = null,
    val rating: Double? = null
)

data class LocalWatchHistory(
    val watches: List<LocalWatch>,
    val titles: Map<String, LocalTitle>,
    /** True when titles' genres, runtimes and ratings were only looked up for the most recent of them. */
    val detailsPartial: Boolean = false
) {
    /** True when some of what was watched has no date, so it counts in the totals but not by day. */
    val datesPartial: Boolean get() = watches.any { it.watchedAtMs <= 0L }
}

object LocalWatchStats {
    /** How many titles, most recently watched first, have their genres, runtime and rating looked up. */
    const val MAX_DETAIL_LOOKUPS = 300

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    private fun LocalWatch.localDate(zone: TimeZone): LocalDate =
        Instant.fromEpochMilliseconds(watchedAtMs).toLocalDateTime(zone).date

    private fun List<LocalWatch>.dated(): List<LocalWatch> = filter { it.watchedAtMs > 0 }

    fun totals(history: LocalWatchHistory, nowMs: Long): WebsiteWatchStats {
        val weekAgo = nowMs - 7 * DAY_MS
        return WebsiteWatchStats(
            totalMovies = history.watches.count { it.kind == WatchKind.MOVIE },
            totalEpisodes = history.watches.count { it.kind == WatchKind.EPISODE },
            totalPlays = history.watches.sumOf { it.plays.coerceAtLeast(1) },
            playsThisWeek = history.watches.count { it.watchedAtMs >= weekAgo }
        )
    }

    /** The longest run of consecutive days with something watched, and the run that ends today (or 0). */
    fun streaks(days: Collection<LocalDate>, today: LocalDate): Pair<Int, Int> {
        var longest = 0
        var current = 0
        var run = 0
        var previous: LocalDate? = null
        for (day in days.distinct().sorted()) {
            run = if (previous != null && previous.plus(DatePeriod(days = 1)) == day) run + 1 else 1
            longest = maxOf(longest, run)
            if (day == today) current = run
            previous = day
        }
        return longest to current
    }

    /** Counts per genre, most first, then by name. Each title counts once per genre. */
    private fun genreCounts(titles: Collection<LocalTitle>, limit: Int): List<WebsiteGenreCount> {
        val counts = titles
            .flatMap { title -> title.genres.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() } }
            .groupingBy { it.lowercase() }
            .eachCount()
        // Keep a readable spelling of each genre: the first one seen.
        val spelling = titles.flatMap { it.genres }.groupBy { it.trim().lowercase() }.mapValues { it.value.first() }
        return counts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { WebsiteGenreCount(spelling[it.key]?.trim() ?: it.key, it.value) }
    }

    private fun monthKey(year: Int, month: Int) = "$year-${month.toString().padStart(2, '0')}"

    fun detailed(history: LocalWatchHistory, today: LocalDate, zone: TimeZone): WebsiteDetailedStats {
        val dated = history.watches.dated()
        val (longest, current) = streaks(dated.map { it.localDate(zone) }, today)

        val byMonth = dated.groupBy { val day = it.localDate(zone); monthKey(day.year, day.month.ordinal + 1) }
        val thisMonth = LocalDate(today.year, today.month, 1)
        val monthly = (11 downTo 0).map { back ->
            val month = thisMonth.minus(DatePeriod(months = back))
            val key = monthKey(month.year, month.month.ordinal + 1)
            val watches = byMonth[key].orEmpty()
            WebsiteMonthlyCount(
                month = key,
                movies = watches.count { it.kind == WatchKind.MOVIE },
                episodes = watches.count { it.kind == WatchKind.EPISODE }
            )
        }

        val watchedTitles = history.watches.map { it.titleId }.distinct().mapNotNull { history.titles[it] }
        val topRated = watchedTitles
            .filter { (it.rating ?: 0.0) > 0 }
            .sortedWith(compareByDescending<LocalTitle> { it.rating }.thenBy { it.id })
            .take(10)
            .map { WebsiteRatedTitle(imdbId = it.id, name = it.name, type = it.type, rating = it.rating, poster = it.poster) }

        return WebsiteDetailedStats(
            monthly = monthly,
            genreDistribution = genreCounts(watchedTitles, limit = 15),
            currentStreak = current,
            longestStreak = longest,
            topRated = topRated
        )
    }

    /**
     * One year of the history. The website's year picks are the profile's own ratings, which the
     * device doesn't have, so [WebsiteYearInReview.topRated] stays empty.
     */
    fun yearInReview(history: LocalWatchHistory, year: Int, zone: TimeZone): WebsiteYearInReview {
        val inYear = history.watches.dated().filter { it.localDate(zone).year == year }
        val runtime = inYear.sumOf { watch -> history.titles[watch.titleId]?.runtimeMinutes ?: 0 }
        val genres = inYear.flatMap { watch -> history.titles[watch.titleId]?.genres.orEmpty().map { it.trim() } }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
            .map { WebsiteGenreCount(it.key, it.value) }
        val byMonth = inYear.groupingBy { it.localDate(zone).month.ordinal }.eachCount()
        val busiest = byMonth.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }).firstOrNull()
        return WebsiteYearInReview(
            year = year,
            totalMovies = inYear.count { it.kind == WatchKind.MOVIE },
            totalEpisodes = inYear.count { it.kind == WatchKind.EPISODE },
            totalRuntimeMinutes = runtime,
            topGenres = genres,
            topRated = emptyList(),
            busiestMonth = busiest?.key,
            busiestMonthCount = busiest?.value ?: 0
        )
    }

    /**
     * The titles whose details to look up: those without genres, most recently watched first, at
     * most [MAX_DETAIL_LOOKUPS]. [history]'s [LocalWatchHistory.detailsPartial] says whether that
     * left some out.
     */
    fun titlesToLookUp(history: LocalWatchHistory): List<LocalTitle> {
        val lastWatched = history.watches.groupBy { it.titleId }.mapValues { (_, w) -> w.maxOf { it.watchedAtMs } }
        return history.titles.values
            .filter { it.genres.isEmpty() }
            .sortedByDescending { lastWatched[it.id] ?: 0L }
            .take(MAX_DETAIL_LOOKUPS)
    }

    /** [history] with the details [found] for some of its titles; the history's own name and poster are kept when it has them. */
    fun withDetails(history: LocalWatchHistory, found: List<LocalTitle>): LocalWatchHistory {
        val needed = history.titles.values.count { it.genres.isEmpty() }
        val merged = found.mapNotNull { detail -> history.titles[detail.id]?.mergedWith(detail) }
        return history.copy(
            titles = history.titles + merged.associateBy { it.id },
            detailsPartial = needed > MAX_DETAIL_LOOKUPS
        )
    }

    private fun LocalTitle.mergedWith(found: LocalTitle): LocalTitle = copy(
        name = name.takeIf { it.isNotBlank() && it != id } ?: found.name,
        poster = poster?.takeIf { it.isNotBlank() } ?: found.poster,
        genres = genres.ifEmpty { found.genres },
        runtimeMinutes = runtimeMinutes ?: found.runtimeMinutes,
        rating = rating ?: found.rating
    )
}

/** `tt1:2:3` → `tt1`, `tmdb:42:1:2` → `tmdb:42`. */
fun titleIdOf(id: String): String {
    val parts = id.trim().substringBefore('/').split(':')
    val prefixed = parts.size >= 2 && parts[0].isNotEmpty() && !parts[0].startsWith("tt") && parts[0].none(Char::isDigit)
    return if (prefixed) "${parts[0]}:${parts[1]}" else parts[0]
}

/** Where a watch history comes from. */
object LocalWatchHistories {
    /** A Trakt id as the apps keep content: the IMDb id, else `tmdb:<id>`, else `trakt:<id>`. */
    private fun TraktIdsDto?.contentId(): String? {
        val ids = this ?: return null
        ids.imdb?.trim()?.takeIf { it.startsWith("tt") }?.let { return it }
        ids.tmdb?.let { return "tmdb:$it" }
        ids.trakt?.let { return "trakt:$it" }
        return null
    }

    /**
     * Trakt's watched movies and shows (`sync/watched` with `extended=full,images`): each movie
     * and each episode with the last time it was watched, and each title's genres, runtime,
     * community rating and poster.
     */
    fun fromTrakt(
        movies: List<TraktWatchedMovieItemDto>,
        shows: List<TraktWatchedShowItemDto>,
        poster: (List<String>?) -> String?,
        parseMs: (String?) -> Long?
    ): LocalWatchHistory {
        val titles = mutableMapOf<String, LocalTitle>()
        val watches = mutableListOf<LocalWatch>()
        movies.forEach { item ->
            val movie = item.movie ?: return@forEach
            val id = movie.ids.contentId() ?: return@forEach
            titles[id] = LocalTitle(id, "movie", movie.title ?: id, poster(movie.images?.poster), movie.genres.orEmpty(), movie.runtime, movie.rating)
            watches += LocalWatch(id, WatchKind.MOVIE, parseMs(item.lastWatchedAt) ?: 0L, item.plays ?: 1)
        }
        shows.forEach { item ->
            val show = item.show ?: return@forEach
            val id = show.ids.contentId() ?: return@forEach
            titles[id] = LocalTitle(id, "series", show.title ?: id, poster(show.images?.poster), show.genres.orEmpty(), show.runtime, show.rating)
            item.seasons.orEmpty().forEach { season ->
                season.episodes.orEmpty().forEach { episode ->
                    watches += LocalWatch(id, WatchKind.EPISODE, parseMs(episode.lastWatchedAt) ?: 0L, episode.plays ?: 1)
                }
            }
        }
        return LocalWatchHistory(watches, titles)
    }

    /**
     * A service's watched movies and episodes (Simkl's, MDBList's, or Trakt's without details),
     * dated where it says when. Titles have only the series' names the service gave.
     */
    fun fromRemote(remote: RemoteWatched): LocalWatchHistory {
        val titles = mutableMapOf<String, LocalTitle>()
        val watches = mutableListOf<LocalWatch>()
        remote.movies.forEach { id ->
            titles[id] = LocalTitle(id, "movie", id)
            watches += LocalWatch(id, WatchKind.MOVIE, remote.watchedAt[id] ?: 0L)
        }
        remote.episodes.forEach { (id, episodes) ->
            if (episodes.isEmpty()) return@forEach
            titles[id] = LocalTitle(id, "series", remote.showTitles[id]?.takeIf { it.isNotBlank() } ?: id)
            episodes.forEach { (season, episode) ->
                watches += LocalWatch(id, WatchKind.EPISODE, remote.watchedAt["$id:$season:$episode"] ?: 0L)
            }
        }
        return LocalWatchHistory(watches, titles)
    }

    /**
     * What this device itself keeps ([ProgressFile]): every video watched to the end, dated where
     * the file still says when (a movie's finish; an episode still in Continue Watching or the
     * last of a caught-up show). The file doesn't keep every episode's date, so the rest count in
     * the totals only.
     */
    fun fromProgress(file: ProgressFile): LocalWatchHistory {
        val types = HashMap<String, String>()
        val names = HashMap<String, String>()
        val posters = HashMap<String, String>()
        fun know(contentId: String, type: String, name: String, poster: String?) {
            val id = titleIdOf(contentId)
            types.getOrPut(id) { if (type == "movie") "movie" else "series" }
            if (name.isNotBlank()) names.getOrPut(id) { name }
            poster?.takeIf { it.isNotBlank() }?.let { posters.getOrPut(id) { it } }
        }
        file.entries.forEach { know(it.contentId, it.contentType, it.name, it.poster) }
        file.caughtUp.forEach { know(it.contentId, it.contentType, it.name, it.poster) }
        file.finished.forEach { know(it.contentId, it.contentType, it.name, null) }

        // When each video was last seen finished, where the file still says.
        val dates = HashMap<String, Long>()
        fun date(videoId: String, at: Long) {
            if (at > 0) dates[videoId] = maxOf(at, dates[videoId] ?: 0L)
        }
        file.entries.filter { !it.upNext }.forEach { date(it.videoId, it.lastWatched) }
        file.caughtUp.forEach { date(it.lastVideoId, it.at) }
        // A movie's video is the movie itself.
        file.finished.filter { it.contentType == "movie" }.forEach { date(it.contentId, it.at) }

        val titles = linkedMapOf<String, LocalTitle>()
        val watches = mutableListOf<LocalWatch>()
        file.watched.distinct().forEach { videoId ->
            val id = titleIdOf(videoId).takeIf { it.isNotBlank() } ?: return@forEach
            val episode = videoId.trim() != id
            val type = types[id] ?: if (episode) "series" else "movie"
            // A series' own id marked watched, with no episode in it, has nothing to count.
            if (type != "movie" && !episode) return@forEach
            titles.getOrPut(id) { LocalTitle(id, type, names[id] ?: id, posters[id]) }
            watches += LocalWatch(id, if (type == "movie") WatchKind.MOVIE else WatchKind.EPISODE, dates[videoId] ?: 0L)
        }
        return LocalWatchHistory(watches, titles)
    }
}
