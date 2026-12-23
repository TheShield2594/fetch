package com.fetch.tv.core.sync

import kotlinx.serialization.json.JsonObject

/**
 * "Copy settings" between two profiles' synced settings, as the Android TV's
 * `copyProfileSetup` and the desktop's: the target gets the source's settings once. What says
 * something about a profile's own titles stays each profile's: the titles and shows it hid, its
 * episode queue and the rows pinned on its Home. API keys aren't in these settings; they are
 * copied on their own ([missingKeys]).
 */
object SyncedSettingsCopy {
    /** The features copied, by the names the Android TV's stores have (`profileSettingsSyncedFeatures`). */
    val FEATURES: Set<String> = setOf(
        "theme_settings", "layout_settings", SyncedExperience.FEATURE, "player_settings", "stream_badge_settings",
        "trailer_settings", "tmdb_settings", "mdblist_settings", "trakt_settings", "animeskip_settings",
        "track_preference", "live_tv_settings"
    )

    /** Keys of those features that stay the target's. */
    private val KEPT: Map<String, Set<String>> = mapOf(
        "layout_settings" to setOf(SyncedHomeRowPins.KEY, "home_catalog_order_keys", "disabled_home_catalog_keys", "custom_catalog_titles"),
        "trakt_settings" to setOf(SyncedNextUpDismissals.KEY)
    )

    /**
     * [target] with [source]'s settings: a copied feature is replaced whole, so a setting the
     * source never changed goes back to its default, and everything else of [target] is kept.
     */
    fun copied(source: JsonObject, target: JsonObject): JsonObject {
        val from = source["features"] as? JsonObject ?: JsonObject(emptyMap())
        val to = target["features"] as? JsonObject ?: JsonObject(emptyMap())
        val features = LinkedHashMap(to)
        for (name in FEATURES) {
            val kept = KEPT[name].orEmpty()
            val theirs = (from[name] as? JsonObject).orEmpty().filterKeys { it !in kept }
            val own = (to[name] as? JsonObject).orEmpty().filterKeys { it in kept }
            if (theirs.isEmpty() && own.isEmpty()) features.remove(name) else features[name] = JsonObject(theirs + own)
        }
        return JsonObject(target + ("features" to JsonObject(features)))
    }

    /** The keys of [source] that [target] has none for: a key the target has is never replaced. */
    fun missingKeys(source: Map<String, String>, target: Map<String, String>): Map<String, String> =
        source.filter { (name, value) -> value.isNotBlank() && target[name].isNullOrBlank() }
}
