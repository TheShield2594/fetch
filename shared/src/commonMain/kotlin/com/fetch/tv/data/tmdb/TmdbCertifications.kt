package com.fetch.tv.data.tmdb

import com.fetch.tv.core.parental.ContentCertifications
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A title's age rating as TMDB lists it, e.g. `PG-13` in `US`. */
@Serializable
data class Certification(val rating: String, val country: String)

/** TMDB says no about a request (not a 404): a failure to retry later, not "unrated". */
class TmdbException(message: String) : Exception(message)

/**
 * Looks up a title's certification on TMDB by IMDb id, as the desktop's `TmdbCertificationClient`
 * and the TV's `TmdbCertificationSource` do: `find/{imdb}` → the first movie or show → its
 * `release_dates` or `content_ratings` → the first country (preferred ones first) with a rating
 * that maps to a level; within it, the strictest. On [HttpTransport], for the Apple TV.
 */
class TmdbCertifications(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    /**
     * The certification for [imdbId] (`tt…`; an episode's `tt…:1:2` uses its show); [type] is
     * `movie` or `series`. Null without a key, for an id that isn't IMDb's, a title TMDB doesn't
     * know, or one it has no usable rating for. Throws [TmdbException] or a connection error on a
     * failure, so callers can tell it from a known-unrated title.
     */
    suspend fun certification(imdbId: String, type: String): Certification? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val imdb = imdbId.trim().substringBefore(':').takeIf { it.startsWith("tt") && it.all(Char::isLetterOrDigit) }
            ?: return null
        val tv = isSeries(type)
        val find = get(key, "find/$imdb", "external_source=imdb_id")
            ?.let { json.decodeFromString(FindResponse.serializer(), it) } ?: return null
        val tmdbId = (if (tv) find.tvResults else find.movieResults).firstOrNull()?.id ?: return null
        return ratingOf(key, tmdbId, tv)
    }

    /** The certification of TMDB's own [tmdbId] ([type] `movie` or `series`), as [certification] picks it. */
    suspend fun certificationByTmdb(tmdbId: Int, type: String): Certification? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return ratingOf(key, tmdbId, isSeries(type))
    }

    private suspend fun ratingOf(key: String, tmdbId: Int, tv: Boolean): Certification? {
        val byCountry: Map<String, List<String>> = if (tv) {
            val body = get(key, "tv/$tmdbId/content_ratings") ?: return null
            json.decodeFromString(ContentRatingsResponse.serializer(), body).results
                .mapNotNull { item -> item.country?.let { it to listOfNotNull(item.rating) } }.toMap()
        } else {
            val body = get(key, "movie/$tmdbId/release_dates") ?: return null
            json.decodeFromString(ReleaseDatesResponse.serializer(), body).results
                .mapNotNull { country -> country.country?.let { it to country.releaseDates.mapNotNull { d -> d.certification } } }
                .toMap()
        }
        return pick(byCountry)
    }

    private suspend fun get(key: String, path: String, query: String? = null): String? = tmdbGet(http, baseUrl, key, path, query)

    companion object {
        const val DEFAULT_BASE_URL = "https://api.themoviedb.org/3"

        internal val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        fun isSeries(type: String): Boolean = when (type.trim().lowercase()) {
            "series", "tv", "show", "tvshow" -> true
            else -> false
        }

        /** v4 read access tokens are JWTs: three base64url segments, the header starting `eyJ`. */
        fun isBearerToken(credential: String): Boolean = credential.startsWith("eyJ") && credential.count { it == '.' } == 2

        internal fun encode(text: String): String = buildString {
            for (byte in text.encodeToByteArray()) {
                val c = byte.toInt().toChar()
                if (c.isLetterOrDigit() && c.code < 128 || c in "-._~") append(c)
                else append('%').append(((byte.toInt() and 0xFF) + 0x100).toString(16).substring(1).uppercase())
            }
        }

        /**
         * Preferred countries first, then the rest in TMDB's order; the first country with a value
         * that maps to a level wins, and within it the strictest value.
         */
        fun pick(byCountry: Map<String, List<String>>): Certification? {
            val normalized = LinkedHashMap<String, List<String>>()
            byCountry.forEach { (country, values) -> normalized[country.uppercase()] = values }
            val preferred = ContentCertifications.PREFERRED_COUNTRIES
            val ordered = preferred.mapNotNull { country -> normalized[country]?.let { country to it } } +
                normalized.filterKeys { it !in preferred }.toList()
            for ((country, values) in ordered) {
                val best = values
                    .mapNotNull { value -> ContentCertifications.levelOf(value, country)?.let { value.trim() to it } }
                    .maxByOrNull { it.second.rank }
                if (best != null) return Certification(best.first, country)
            }
            return null
        }
    }
}

@Serializable
internal data class FindResponse(
    @SerialName("movie_results") val movieResults: List<FindResult> = emptyList(),
    @SerialName("tv_results") val tvResults: List<FindResult> = emptyList()
)

@Serializable
internal data class FindResult(val id: Int)

@Serializable
private data class ReleaseDatesResponse(val results: List<ReleaseDatesCountry> = emptyList())

@Serializable
private data class ReleaseDatesCountry(
    @SerialName("iso_3166_1") val country: String? = null,
    @SerialName("release_dates") val releaseDates: List<ReleaseDate> = emptyList()
)

@Serializable
private data class ReleaseDate(val certification: String? = null)

@Serializable
private data class ContentRatingsResponse(val results: List<ContentRating> = emptyList())

@Serializable
private data class ContentRating(
    @SerialName("iso_3166_1") val country: String? = null,
    val rating: String? = null
)

/** GETs a TMDB [path] with [key] (a v4 token as a Bearer header, else a v3 `api_key`); null on 404, throws on other failures. */
internal suspend fun tmdbGet(http: HttpTransport, baseUrl: String, key: String, path: String, query: String? = null): String? {
    val bearer = TmdbCertifications.isBearerToken(key)
    val params = listOfNotNull(query, if (bearer) null else "api_key=${TmdbCertifications.encode(key)}").joinToString("&")
    val url = baseUrl.trimEnd('/') + "/" + path + if (params.isEmpty()) "" else "?$params"
    val headers = buildMap {
        put("Accept", "application/json")
        if (bearer) put("Authorization", "Bearer $key")
    }
    val response = http.execute(HttpRequest.get(url, headers))
    if (response.code == 404) return null
    if (!response.isSuccessful) throw TmdbException("TMDB ${path.substringBefore('/')} returned HTTP ${response.code}")
    return response.body
}
