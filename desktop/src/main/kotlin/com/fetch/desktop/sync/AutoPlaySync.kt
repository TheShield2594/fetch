package com.fetch.desktop.sync

import com.fetch.desktop.data.AutoPlayMode
import com.fetch.desktop.data.AutoPlaySettings
import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.playback.PlaybackQueue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The TV's Playback › Auto-play settings in its `player_settings` feature, and the playback queue
 * (`episode_queue.items`), synced with their TV keys and types. Values are kept as the blob's
 * JSON primitives, by key, so the shared settings can carry, compare and write them generically.
 */
object AutoPlaySync {
    const val QUEUE_FEATURE = "episode_queue"
    const val QUEUE_KEY = "items"

    /** A `string_set` of addon names, so it travels beside [KEYS] rather than among them. */
    const val ALLOWED_ADDONS_KEY = "stream_auto_play_selected_addons"

    /**
     * One synced `player_settings` key: the type the TV stores it as, how it reads out of
     * [DesktopSettings], and how a value from the blob goes back in (null when it can't be read,
     * which leaves the setting as it is). The defaults these start from are the TV's
     * ([com.fetch.tv.core.sync.TvSyncDefaults]).
     */
    private class Field(
        val key: String,
        val type: String,
        val get: (DesktopSettings) -> JsonPrimitive,
        val set: DesktopSettings.(JsonPrimitive) -> DesktopSettings?
    )

    private fun JsonPrimitive.string(): String? = takeIf { it.isString }?.contentOrNull

    private fun bool(key: String, get: (DesktopSettings) -> Boolean, set: DesktopSettings.(Boolean) -> DesktopSettings) =
        Field(key, "boolean", { JsonPrimitive(get(it)) }) { v -> v.booleanOrNull?.let { set(it) } }

    private fun int(key: String, get: (DesktopSettings) -> Int, set: DesktopSettings.(Int) -> DesktopSettings) =
        Field(key, "int", { JsonPrimitive(get(it)) }) { v -> v.intOrNull?.let { set(it) } }

    private fun float(key: String, get: (DesktopSettings) -> Float, set: DesktopSettings.(Float) -> DesktopSettings) =
        Field(key, "float", { JsonPrimitive(get(it)) }) { v -> v.floatOrNull?.let { set(it) } }

    private inline fun <reified E : Enum<E>> enum(key: String, noinline get: (DesktopSettings) -> E, noinline set: DesktopSettings.(E) -> DesktopSettings) =
        Field(key, "string", { JsonPrimitive(get(it).name) }) { v ->
            v.string()?.let { name -> enumValues<E>().firstOrNull { it.name == name } }?.let { set(it) }
        }

    private fun DesktopSettings.autoPlay(change: AutoPlaySettings.() -> AutoPlaySettings) = copy(autoPlay = autoPlay.change())

    private val FIELDS: List<Field> = listOf(
        enum("stream_auto_play_mode", { it.autoPlayMode }) { copy(autoPlayMode = it) },
        Field("stream_auto_play_regex", "string", { JsonPrimitive(it.autoPlayRegex) }) { v -> v.string()?.let { copy(autoPlayRegex = it) } },
        int("stream_auto_play_timeout_seconds", { AutoPlaySettings.normalizeTimeout(it.addonTimeoutSeconds) }) { copy(addonTimeoutSeconds = legacyTimeout(it)) },
        bool("still_watching_enabled", { it.player.stillWatching }) { copy(player = player.copy(stillWatching = it)) },
        int("still_watching_episode_threshold", { it.player.stillWatchingEpisodes }) { copy(player = player.copy(stillWatchingEpisodes = it.coerceIn(2, 6))) },
        enum("next_episode_threshold_mode", { it.autoPlay.nextEpisodeThresholdMode }) { v -> autoPlay { copy(nextEpisodeThresholdMode = v) } },
        float("next_episode_threshold_percent_v2", { it.autoPlay.nextEpisodeThresholdPercent }) { v ->
            autoPlay { copy(nextEpisodeThresholdPercent = AutoPlaySettings.halfStep(v, 97f, 100f)) }
        },
        float("next_episode_threshold_minutes_before_end_v2", { it.autoPlay.nextEpisodeThresholdMinutesBeforeEnd }) { v ->
            autoPlay { copy(nextEpisodeThresholdMinutesBeforeEnd = AutoPlaySettings.halfStep(v, 0f, 3.5f)) }
        },
        bool("stream_reuse_last_link_enabled", { it.autoPlay.reuseLastLink }) { v -> autoPlay { copy(reuseLastLink = v) } },
        int("stream_reuse_last_link_cache_hours", { it.autoPlay.reuseLastLinkCacheHours }) { v -> autoPlay { copy(reuseLastLinkCacheHours = v.coerceAtLeast(1)) } },
        bool("preload_next_episode_sources", { it.autoPlay.preloadNextEpisode }) { v -> autoPlay { copy(preloadNextEpisode = v) } },
        bool("stream_auto_play_next_episode_fallback_enabled", { it.autoPlay.nextEpisodeFallback }) { v -> autoPlay { copy(nextEpisodeFallback = v) } },
        bool("stream_auto_play_prefer_bingegroup_next_episode", { it.autoPlay.preferBingeGroup }) { v -> autoPlay { copy(preferBingeGroup = v) } },
        bool("stream_auto_play_reuse_binge_group", { it.autoPlay.reuseBingeGroup }) { v -> autoPlay { copy(reuseBingeGroup = v) } },
        bool("stream_auto_play_start_early", { it.autoPlay.startEarly }) { v -> autoPlay { copy(startEarly = v) } },
        bool("stream_auto_play_next_source_on_failure", { it.autoPlay.nextSourceOnFailure }) { v -> autoPlay { copy(nextSourceOnFailure = v) } },
        bool("best_match_preview_enabled", { it.autoPlay.bestMatchPreview }) { v -> autoPlay { copy(bestMatchPreview = v) } },
        bool("post_play_recommendations_enabled", { it.autoPlay.postPlayRecommendations }) { v -> autoPlay { copy(postPlayRecommendations = v) } },
        int("post_play_movie_threshold_percent", { it.autoPlay.postPlayMovieThresholdPercent }) { v ->
            autoPlay {
                copy(postPlayMovieThresholdPercent = v.coerceIn(AutoPlaySettings.MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT, AutoPlaySettings.MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT))
            }
        },
        bool("parental_guide_enabled", { it.autoPlay.parentalGuide }) { v -> autoPlay { copy(parentalGuide = v) } },
    )

    /** Each synced `player_settings` key and the type the TV stores it as. */
    val KEYS: Map<String, String> = FIELDS.associateTo(linkedMapOf()) { it.key to it.type }

    /** The synced values in a feature's entries, by key; only those with the TV's type. */
    fun read(player: JsonObject?): Map<String, JsonPrimitive>? {
        player ?: return null
        val values = KEYS.mapNotNull { (key, type) ->
            val entry = player[key] as? JsonObject ?: return@mapNotNull null
            if ((entry["type"] as? JsonPrimitive)?.contentOrNull != type) return@mapNotNull null
            val value = entry["value"] as? JsonPrimitive ?: return@mapNotNull null
            if (value is JsonNull) null else key to value
        }.toMap()
        return values.takeIf { it.isNotEmpty() }
    }

    /** One entry as the TV writes it: `{"type":"int","value":3}`. */
    fun encode(key: String, value: JsonPrimitive): JsonObject? {
        val type = KEYS[key] ?: return null
        return buildJsonObject {
            put("type", type)
            put("value", value)
        }
    }

    /** The queue in a blob's `episode_queue` feature: null without the feature, empty when it has no items. */
    fun readQueue(feature: JsonElement?): String? {
        val obj = feature as? JsonObject ?: return null
        val entry = obj[QUEUE_KEY] as? JsonObject ?: return "[]"
        if ((entry["type"] as? JsonPrimitive)?.contentOrNull != "string") return "[]"
        return (entry["value"] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull ?: "[]"
    }

    fun encodeQueue(raw: String): JsonObject = buildJsonObject {
        put("type", "string")
        put("value", raw)
    }

    // --- DesktopSettings <-> values ---

    fun values(settings: DesktopSettings): Map<String, JsonPrimitive> =
        FIELDS.associateTo(linkedMapOf()) { it.key to it.get(settings) }

    /**
     * [settings] with [values] applied, clamped to the TV's ranges. Keys missing or unreadable
     * leave the setting as it is.
     */
    fun apply(values: Map<String, JsonPrimitive>, settings: DesktopSettings): DesktopSettings =
        FIELDS.fold(settings) { s, field -> values[field.key]?.let { field.set(s, it) } ?: s }

    /** As the TV reads a stored timeout: its old 11 meant Unlimited; anything else snaps to a choice. */
    fun legacyTimeout(raw: Int): Int = if (raw == 11) AutoPlaySettings.TIMEOUT_UNLIMITED else AutoPlaySettings.normalizeTimeout(raw)

    fun queueOf(settings: DesktopSettings): String = PlaybackQueue.encode(settings.episodeQueue)

    fun applyQueue(raw: String, settings: DesktopSettings): DesktopSettings = settings.copy(episodeQueue = PlaybackQueue.decode(raw))
}
