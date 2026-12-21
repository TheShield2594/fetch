package com.fetch.tv.data.calendar

import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tmdb.TmdbCertifications
import com.fetch.tv.data.tmdb.tmdbGet
import com.fetch.tv.data.website.api.WebsiteCalendarEntry
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A TMDB episode, as a show's details name its next and last ones. */
@Serializable
data class TmdbCalendarEpisode(
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int? = null,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
    /** "standard", "mid_season" or "finale". */
    @SerialName("episode_type") val episodeType: String? = null
)

/** What the calendar reads of a TMDB show (`tv/{id}`). */
@Serializable
data class TmdbCalendarShow(
    val id: Int = 0,
    val name: String? = null,
    val status: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("next_episode_to_air") val nextEpisodeToAir: TmdbCalendarEpisode? = null,
    @SerialName("last_episode_to_air") val lastEpisodeToAir: TmdbCalendarEpisode? = null
)

/** A series the profile has started, as the calendar needs it: [id] is `tt…` or `tmdb:…`. */
data class StartedSeries(val id: String, val name: String, val poster: String?, val lastWatchedMs: Long)

/**
 * The calendar of a profile without the Fetch website, worked out on the device as the Android
 * TV's `WatchHistoryCalendarSource` does: the series it watched most recently, from its own
 * history, each one's next episode (and the one aired in the past week) from TMDB, in the
 * website calendar's shape so it groups and shows as the website's does.
 */
object LocalCalendar {
    /** How many series are looked up, most recently watched first: the website's limit. */
    const val SERIES_LIMIT = 30

    /** How many days back the calendar shows what aired. */
    const val PAST_DAYS = 7

    private const val POSTER_BASE = "https://image.tmdb.org/t/p/w342"
    private const val BACKDROP_BASE = "https://image.tmdb.org/t/p/w780"

    private val noFurtherEpisodes = setOf("ended", "canceled", "cancelled")

    fun isFinished(status: String?): Boolean = status?.trim()?.lowercase() in noFurtherEpisodes

    /** `tt123:1:2` and `tt123` are the same series, as are `tmdb:42:1:2` and `tmdb:42`. */
    fun seriesBaseId(id: String): String {
        val parts = id.trim().substringBefore('/').split(':')
        val prefixed = parts.size >= 2 && parts[0].isNotEmpty() && !parts[0].startsWith("tt") && parts[0].none(Char::isDigit)
        return if (prefixed) "${parts[0]}:${parts[1]}" else parts[0]
    }

    private fun isSeries(type: String, season: Int?) = season != null || type.lowercase() in setOf("series", "tv", "show", "anime")

    /**
     * The series in [progress] (in progress, finished or caught up), once each, most recently
     * watched first, with the name and poster of the latest entry that has them. Only those TMDB
     * can be asked about by id (IMDb or TMDB ids).
     */
    fun startedSeries(progress: ProgressFile, limit: Int = SERIES_LIMIT): List<StartedSeries> {
        val all = progress.entries.filter { isSeries(it.contentType, it.season) }
            .map { StartedSeries(seriesBaseId(it.contentId), it.name, it.poster, it.lastWatched) } +
            progress.finished.filter { isSeries(it.contentType, null) }.map { StartedSeries(seriesBaseId(it.contentId), it.name, null, it.at) } +
            progress.caughtUp.map { StartedSeries(seriesBaseId(it.contentId), it.name, it.poster, it.at) }
        return all
            .filter { it.id.startsWith("tt") || it.id.startsWith("tmdb:") }
            .groupBy { it.id }
            .map { (id, entries) ->
                val recent = entries.sortedByDescending { it.lastWatchedMs }
                recent.first().copy(
                    name = recent.firstOrNull { it.name.isNotBlank() }?.name ?: id,
                    poster = recent.firstNotNullOfOrNull { it.poster?.takeIf(String::isNotBlank) }
                )
            }
            .sortedByDescending { it.lastWatchedMs }
            .take(limit)
    }

    /** `series:season:episode` of every episode [progress] has watched, from its `tt…:s:e` video ids. */
    fun watchedEpisodeKeys(progress: ProgressFile): Set<String> = progress.watched.mapNotNullTo(HashSet()) { videoId ->
        val parts = videoId.split(':')
        if (parts.size < 3) return@mapNotNullTo null
        val season = parts[parts.size - 2].toIntOrNull() ?: return@mapNotNullTo null
        val episode = parts[parts.size - 1].toIntOrNull() ?: return@mapNotNullTo null
        "${seriesBaseId(parts.dropLast(2).joinToString(":"))}:$season:$episode"
    }

    /**
     * [series]' entries from its TMDB [show]: the episode aired in the [PAST_DAYS] days up to
     * [today] (marked from [watchedKeys]), and the next one when it airs within [days] days and
     * the show hasn't ended. With [hideStills] (the spoiler setting) an unwatched episode's still
     * is left out, and its row shows the show's backdrop.
     */
    fun entries(
        series: StartedSeries,
        show: TmdbCalendarShow,
        today: LocalDate,
        days: Int,
        watchedKeys: Set<String>,
        hideStills: Boolean
    ): List<WebsiteCalendarEntry> {
        val poster = series.poster ?: show.posterPath?.let { POSTER_BASE + it }
        val backdrop = show.backdropPath?.let { BACKDROP_BASE + it }
        fun entry(episode: TmdbCalendarEpisode, from: LocalDate, to: LocalDate): WebsiteCalendarEntry? {
            val date = episode.airDate?.let(::parseDate) ?: return null
            if (date < from || date > to) return null
            val season = episode.seasonNumber ?: return null
            val number = episode.episodeNumber ?: return null
            val watched = "${series.id}:$season:$number" in watchedKeys
            return WebsiteCalendarEntry(
                seriesImdbId = series.id,
                seriesName = series.name,
                poster = poster,
                season = season,
                episode = number,
                episodeName = episode.name?.takeIf { it.isNotBlank() },
                airDate = date.toString(),
                overview = episode.overview?.takeIf { it.isNotBlank() },
                kind = if (number == 1) "premiere" else "episode",
                still = episode.stillPath?.takeIf { it.isNotBlank() && (!hideStills || watched) }?.let { BACKDROP_BASE + it },
                backdrop = backdrop,
                watched = watched,
                finale = finale(episode.episodeType, show.status)
            )
        }
        val recent = show.lastEpisodeToAir?.let { entry(it, today.minus(PAST_DAYS, DateTimeUnit.DAY), today) }
        val next = show.nextEpisodeToAir?.takeIf { !isFinished(show.status) }?.let { entry(it, today, today.plus(days, DateTimeUnit.DAY)) }
        return listOfNotNull(recent, next).distinctBy { "${it.season}:${it.episode}" }
    }

    /** Which finale an episode is, as the website's calendar says: a finale of an ended show is the series'. */
    fun finale(episodeType: String?, status: String?): String? = when (episodeType?.trim()) {
        "mid_season" -> "mid_season"
        "finale" -> if (isFinished(status)) "series" else "season"
        else -> null
    }

    private fun parseDate(value: String): LocalDate? = try {
        LocalDate.parse(value.trim())
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Reads a show's details for the calendar from TMDB with the key [apiKey] gives. */
class TmdbCalendar(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    /** TMDB's show [tmdbId] in [language]; null when TMDB has no such show. Throws when it can't be asked. */
    suspend fun show(tmdbId: Int, language: String): TmdbCalendarShow? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: error("No TMDB key")
        val body = tmdbGet(http, baseUrl, key, "tv/$tmdbId", "language=${TmdbCertifications.encode(language)}") ?: return null
        return TmdbCertifications.json.decodeFromString(TmdbCalendarShow.serializer(), body)
    }
}
