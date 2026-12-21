package com.fetch.tv.data.ratings

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Per-episode IMDb ratings for a show's Ratings section, as the Android TV's
 * `ImdbEpisodeRatingsRepository` and the desktop's `EpisodeRatingsClient` read them: the IMDb
 * service by IMDb id first, then SeriesGraph by TMDB id, both answering
 * `api/shows/{id}/season-ratings`. Their addresses come with the build
 * (`IMDB_TAPFRAME_API_BASE_URL`, `IMDB_RATINGS_API_BASE_URL`); without them there are none.
 * Answers are kept [TTL_MS], up to [MAX_SHOWS] shows.
 */
class EpisodeRatingsClient(
    private val http: HttpTransport,
    imdbBaseUrl: String?,
    seriesGraphBaseUrl: String?,
    private val now: () -> Long
) {
    private val imdbBase = imdbBaseUrl?.trim()?.takeIf { it.startsWith("http") }
    private val seriesGraphBase = seriesGraphBaseUrl?.trim()?.takeIf { it.startsWith("http") }

    private class Entry(val ratings: Map<Pair<Int, Int>, Double>, val expiresAt: Long)

    private val cache = LinkedHashMap<String, Entry>()

    val available: Boolean get() = imdbBase != null || seriesGraphBase != null

    /** Ratings by (season, episode); empty when neither service knows the show or can be reached. */
    suspend fun ratings(imdbId: String?, tmdbId: Int?): Map<Pair<Int, Int>, Double> {
        val imdb = imdbId?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }?.substringBefore(':')
        val tmdb = tmdbId?.takeIf { it > 0 }
        if (imdb == null && tmdb == null) return emptyMap()
        val key = if (imdb != null) "imdb:$imdb" else "tmdb:$tmdb"
        cache[key]?.let { if (it.expiresAt > now()) return it.ratings else cache.remove(key) }
        var result = emptyMap<Pair<Int, Int>, Double>()
        if (imdb != null && imdbBase != null) result = fetch(imdbBase, imdb)
        if (result.isEmpty() && tmdb != null && seriesGraphBase != null) result = fetch(seriesGraphBase, tmdb.toString())
        cache[key] = Entry(result, now() + TTL_MS)
        while (cache.size > MAX_SHOWS) cache.remove(cache.keys.first())
        return result
    }

    private suspend fun fetch(base: String, id: String): Map<Pair<Int, Int>, Double> = try {
        val response = http.execute(HttpRequest.get(base.trimEnd('/') + "/api/shows/$id/season-ratings", mapOf("Accept" to "application/json")))
        if (response.isSuccessful) parse(response.body) else emptyMap()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }

    companion object {
        const val TTL_MS = 30L * 60L * 1000L
        const val MAX_SHOWS = 50
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        /** The services' answer: a list of seasons, each with its episodes' `vote_average`. */
        fun parse(body: String): Map<Pair<Int, Int>, Double> =
            runCatching { json.decodeFromString<List<SeasonDto>>(body) }.getOrDefault(emptyList())
                .flatMap { it.episodes.orEmpty() }
                .mapNotNull { e ->
                    val s = e.season ?: return@mapNotNull null
                    val n = e.episode ?: return@mapNotNull null
                    val v = e.voteAverage ?: return@mapNotNull null
                    (s to n) to v
                }.toMap()

        /** A rating chip's colour, as the Android TV grid's `episodeRatingChipColor` (ARGB). */
        fun chipColor(value: Double): Long = when {
            value >= 9.7 -> 0xFF1DA1F3
            value >= 9.0 -> 0xFF186A3B
            value >= 8.0 -> 0xFF28B463
            value >= 7.5 -> 0xFFF4D03F
            value >= 7.0 -> 0xFFF39C12
            value >= 6.0 -> 0xFFE85445
            else -> 0xFF633974
        }

        /** Dark text on the light chips, white on the dark ones, as on the Android TV. */
        fun chipTextColor(value: Double): Long = when {
            value >= 9.7 -> 0xFF1D1D1F
            value >= 9.0 -> 0xFFFFFFFF
            value >= 6.0 -> 0xFF1D1D1F
            else -> 0xFFFFFFFF
        }
    }

    @Serializable
    private data class EpisodeDto(
        @SerialName("season_number") val season: Int? = null,
        @SerialName("episode_number") val episode: Int? = null,
        @SerialName("vote_average") val voteAverage: Double? = null
    )

    @Serializable
    private data class SeasonDto(val episodes: List<EpisodeDto>? = null)
}
