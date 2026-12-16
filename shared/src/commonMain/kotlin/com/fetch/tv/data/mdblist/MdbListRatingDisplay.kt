package com.fetch.tv.data.mdblist

import com.fetch.tv.core.util.formatFixed
import com.fetch.tv.domain.model.MDBListRatings
import com.fetch.tv.domain.model.MDBListSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/*
 * How the desktop and the Apple TV show MDBList ratings, as the TV does: each provider's name,
 * its value written as the TV writes it, and the profile's website-synced `mdblist_settings`.
 */

/** The name a provider's badge shows. */
fun mdbListProviderLabel(provider: String): String = when (provider) {
    "imdb" -> "IMDb"
    "trakt" -> "Trakt"
    "tmdb" -> "TMDB"
    "tomatoes" -> "Rotten Tomatoes"
    "audience" -> "Audience score"
    "letterboxd" -> "Letterboxd"
    "metacritic" -> "Metacritic"
    "mal" -> "MyAnimeList"
    else -> provider
}

/** [provider]'s value in [this], or null when it has none. */
fun MDBListRatings.valueOf(provider: String): Double? = when (provider) {
    "trakt" -> trakt
    "imdb" -> imdb
    "tmdb" -> tmdb
    "letterboxd" -> letterboxd
    "tomatoes" -> tomatoes
    "audience" -> audience
    "metacritic" -> metacritic
    "mal" -> mal
    else -> null
}

/**
 * The value as the TV writes it: one decimal for IMDb and Letterboxd, whole numbers kept whole.
 * Rotten Tomatoes' scores are percentages, so they get a `%`.
 */
fun formatMdbListRating(provider: String, value: Double): String = when (provider) {
    "imdb", "letterboxd" -> formatFixed(value, 1)
    else -> if (value % 1.0 == 0.0) value.toInt().toString() else formatFixed(value, 1)
} + if (provider == "tomatoes" || provider == "audience") "%" else ""

/**
 * The profile's MDBList settings from its synced settings document (`features.mdblist_settings`,
 * as the TV writes them), all but the API key, which syncs apart as a provider key. A key the
 * document lacks keeps the TV's default. The rating order is the TV's comma-separated list, read
 * as the website reads it: a source this build doesn't know is dropped, a repeat keeps its first
 * place, and a source the list leaves out goes on the end in the default order.
 */
fun mdbListSettingsFromSynced(settings: JsonObject, apiKey: String = ""): MDBListSettings {
    val feature = (settings["features"] as? JsonObject)?.get("mdblist_settings") as? JsonObject
    fun value(key: String) = ((feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive)
    fun flag(key: String, default: Boolean) = value(key)?.booleanOrNull ?: default
    val defaults = MDBListSettings()
    val known = MDBListSettings.DEFAULT_RATING_ORDER
    val listed = value("mdblist_rating_order")?.takeIf { it.isString }?.contentOrNull
        ?.split(",")?.map { it.trim() }?.filter { it in known }.orEmpty().distinct()
    return MDBListSettings(
        enabled = flag("mdblist_enabled", defaults.enabled),
        apiKey = apiKey,
        showTrakt = flag("mdblist_show_trakt", defaults.showTrakt),
        showImdb = flag("mdblist_show_imdb", defaults.showImdb),
        showTmdb = flag("mdblist_show_tmdb", defaults.showTmdb),
        showLetterboxd = flag("mdblist_show_letterboxd", defaults.showLetterboxd),
        showTomatoes = flag("mdblist_show_tomatoes", defaults.showTomatoes),
        showAudience = flag("mdblist_show_audience", defaults.showAudience),
        showMetacritic = flag("mdblist_show_metacritic", defaults.showMetacritic),
        showMal = flag("mdblist_show_mal", defaults.showMal),
        showOnHero = flag("mdblist_show_on_hero", defaults.showOnHero),
        ratingOrder = listed + known.filterNot { it in listed }
    )
}
