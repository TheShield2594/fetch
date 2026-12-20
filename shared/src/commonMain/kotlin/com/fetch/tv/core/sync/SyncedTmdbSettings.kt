package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.TmdbSettings
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The profile's TMDB settings as its synced settings carry them (`tmdb_settings`), read as the
 * Android TV's `TmdbSettingsDataStore` reads them: each key's [TvSyncDefaults] value while
 * nothing is stored. For the clients that follow the Android TV's settings (the Apple TV).
 */
object SyncedTmdbSettings {
    const val FEATURE = "tmdb_settings"

    /** From a profile's synced settings (`{"features":{...}}`). */
    fun of(settings: JsonObject): TmdbSettings {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        fun raw(key: String) = (feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        fun flag(key: String, default: Boolean) = raw(key)?.booleanOrNull ?: default
        val d = TvSyncDefaults.TmdbSettings
        return TmdbSettings(
            enabled = flag("tmdb_enabled", d.TMDB_ENABLED),
            modernHomeEnabled = flag("tmdb_modern_home_enabled", d.TMDB_MODERN_HOME_ENABLED),
            enrichContinueWatching = flag("tmdb_enrich_continue_watching", d.TMDB_ENRICH_CONTINUE_WATCHING),
            language = raw("tmdb_language")?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: d.TMDB_LANGUAGE,
            useArtwork = flag("tmdb_use_artwork", d.TMDB_USE_ARTWORK),
            useBasicInfo = flag("tmdb_use_basic_info", d.TMDB_USE_BASIC_INFO),
            useDetails = flag("tmdb_use_details", d.TMDB_USE_DETAILS),
            useCredits = flag("tmdb_use_credits", d.TMDB_USE_CREDITS),
            useProductions = flag("tmdb_use_productions", d.TMDB_USE_PRODUCTIONS),
            useNetworks = flag("tmdb_use_networks", d.TMDB_USE_NETWORKS),
            useEpisodes = flag("tmdb_use_episodes", d.TMDB_USE_EPISODES),
            useTrailers = flag("tmdb_use_trailers", d.TMDB_USE_TRAILERS),
            useMoreLikeThis = flag("tmdb_use_more_like_this", d.TMDB_USE_MORE_LIKE_THIS),
            useCollections = flag("tmdb_use_collections", d.TMDB_USE_COLLECTIONS)
        )
    }
}
