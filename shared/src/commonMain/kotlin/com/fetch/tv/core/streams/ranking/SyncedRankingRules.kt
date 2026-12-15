package com.fetch.tv.core.streams.ranking

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The [StreamRankingRules] in a profile's synced settings document (`{ version, features: {
 * player_settings: { stream_ranking_rules: { type: "string", value: "<json>" } } } }`), as the
 * website's Stream Selection and the Android TV app write them: a JSON string with fields at
 * their default left out. Read the way the Android TV app reads its own copy
 * (`PlayerSettingsDataStore`): unknown fields are ignored, and anything unreadable means the
 * defaults rather than an error.
 */
object SyncedRankingRules {
    const val FEATURE = "player_settings"
    const val KEY = "stream_ranking_rules"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun from(settings: JsonObject): StreamRankingRules {
        val entry = ((settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject)?.get(KEY) as? JsonObject
            ?: return StreamRankingRules()
        val raw = (entry["value"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: return StreamRankingRules()
        return runCatching { json.decodeFromString(StreamRankingRules.serializer(), raw) }.getOrNull()
            ?: StreamRankingRules()
    }
}
