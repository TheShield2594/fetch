package com.fetch.tv.data.tmdb

import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * A title's YouTube trailers from TMDB, as the Android TV's `TrailerService` finds them: TMDB's
 * videos in the profile's TMDB language (US English when none is set, and again in US English
 * when that language has none), trailers before teasers, then the language's own, then English,
 * then official ones, the largest and newest first.
 */
class TmdbTrailers(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    /**
     * The YouTube ids of TMDB [tmdbId]'s trailers ([type] `movie` or `series`), best first, at
     * most [MAX_CANDIDATES]: past the best few the rest fail the same way. Empty without a key.
     */
    suspend fun youTubeIds(tmdbId: Int, type: String, language: String?): List<String> {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return emptyList()
        val preferred = normalizeLanguage(language)
        val path = (if (TmdbCertifications.isSeries(type)) "tv" else "movie") + "/$tmdbId/videos"
        suspend fun videos(lang: String): List<TmdbVideo> =
            tmdbGet(http, baseUrl, key, path, "language=${TmdbCertifications.encode(lang)}")
                ?.let { TmdbCertifications.json.decodeFromString(VideosResponse.serializer(), it).results }
                .orEmpty()
        val found = videos(preferred).ifEmpty {
            if (preferred.equals(FALLBACK_LANGUAGE, ignoreCase = true)) emptyList() else videos(FALLBACK_LANGUAGE)
        }
        return rank(found, preferred).mapNotNull { it.key?.trim() }.take(MAX_CANDIDATES)
    }

    companion object {
        const val FALLBACK_LANGUAGE = "en-US"
        const val MAX_CANDIDATES = 3

        /**
         * The language TMDB is asked in: [language] as `xx-YY`, US English for none or plain
         * English, and Mexican Spanish for Latin American (TMDB has no `es-419`).
         */
        fun normalizeLanguage(language: String?): String {
            val normalized = language?.trim()?.replace('_', '-')?.takeIf { it.isNotBlank() } ?: return FALLBACK_LANGUAGE
            val formatted = if ('-' in normalized) {
                val locale = normalized.substringBefore('-').lowercase()
                val region = normalized.substringAfter('-').uppercase().takeIf { it.isNotBlank() }
                if (region != null) "$locale-$region" else locale
            } else {
                normalized.lowercase()
            }
            return when (formatted) {
                "en" -> FALLBACK_LANGUAGE
                "es-419" -> "es-MX"
                else -> formatted
            }
        }

        /** YouTube trailers and teasers, once each, best first for [preferredLanguage]. */
        fun rank(results: List<TmdbVideo>, preferredLanguage: String = FALLBACK_LANGUAGE): List<TmdbVideo> {
            val preferred = preferredLanguage.substringBefore('-').lowercase()
            fun typeRank(type: String?) = when (type?.trim()?.lowercase()) {
                "trailer" -> 0
                "teaser" -> 1
                else -> 2
            }
            fun languageRank(language: String?) = when (language?.trim()?.lowercase()) {
                preferred -> 0
                "en" -> 1
                else -> 2
            }
            return results
                .filter { (it.site ?: "").equals("YouTube", ignoreCase = true) && !it.key.isNullOrBlank() }
                .filter { typeRank(it.type) < 2 }
                .distinctBy { it.key }
                .sortedWith(
                    compareBy<TmdbVideo> { typeRank(it.type) }
                        .thenBy { languageRank(it.language) }
                        .thenBy { if (it.official == true) 0 else 1 }
                        .thenByDescending { it.size ?: 0 }
                        .thenByDescending { it.publishedAt?.let(::parseIsoInstantMillis) ?: Long.MIN_VALUE }
                )
        }
    }
}

/** One of TMDB's videos for a title. */
@Serializable
data class TmdbVideo(
    @SerialName("iso_639_1") val language: String? = null,
    val key: String? = null,
    val site: String? = null,
    val size: Int? = null,
    val type: String? = null,
    val official: Boolean? = null,
    @SerialName("published_at") val publishedAt: String? = null
)

@Serializable
internal data class VideosResponse(val results: List<TmdbVideo> = emptyList())

/**
 * Whether TMDB's trailers are used, and in which language, as the profile's synced
 * `tmdb_settings` have them (the Android TV's `TmdbSettingsDataStore`): on, in English, unless set.
 */
data class SyncedTmdbTrailers(val enabled: Boolean = true, val language: String = "en") {
    companion object {
        const val FEATURE = "tmdb_settings"

        /** From a profile's synced settings (`{"features":{...}}`). */
        fun of(settings: JsonObject): SyncedTmdbTrailers {
            val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
            fun value(key: String) = (feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
            val defaults = SyncedTmdbTrailers()
            return SyncedTmdbTrailers(
                enabled = value("tmdb_use_trailers")?.booleanOrNull ?: defaults.enabled,
                language = value("tmdb_language")?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } ?: defaults.language
            )
        }
    }
}
