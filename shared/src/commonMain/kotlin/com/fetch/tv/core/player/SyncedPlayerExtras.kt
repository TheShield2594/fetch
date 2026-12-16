package com.fetch.tv.core.player

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The player's skip and Up Next settings, as a profile's settings blob on the website carries
 * them: the Android TV app's `player_settings` and `animeskip_settings` stores, read with the
 * Android TV's defaults and limits (PlayerSettingsDataStore).
 */
data class PlayerExtrasSettings(
    /** The Skip button shows over intros, recaps and credits. */
    val skipButton: Boolean = true,
    /** What is skipped without asking. */
    val autoSkip: Set<SkipSegmentKind> = emptySet(),
    /** The next episode starts by itself when the Up Next countdown runs out. */
    val autoPlayNextEpisode: Boolean = true,
    /** 3 to 15. */
    val countdownSeconds: Int = 8,
    val threshold: NextEpisodeCardRules.Threshold = NextEpisodeCardRules.Threshold.MinutesBeforeEnd(2f),
    /** Anime-Skip is on (its client id is synced as a provider key). */
    val animeSkipEnabled: Boolean = false,
)

object SyncedPlayerExtras {
    const val PLAYER_FEATURE = "player_settings"
    const val ANIME_SKIP_FEATURE = "animeskip_settings"

    const val SKIP_BUTTON_KEY = "skip_intro_enabled"
    const val AUTO_SKIP_KEY = "auto_skip_segment_types"
    const val AUTO_PLAY_NEXT_KEY = "stream_auto_play_next_episode_enabled"
    const val COUNTDOWN_KEY = "auto_play_countdown_seconds"
    const val THRESHOLD_MODE_KEY = "next_episode_threshold_mode"
    const val THRESHOLD_PERCENT_KEY = "next_episode_threshold_percent_v2"
    const val THRESHOLD_MINUTES_KEY = "next_episode_threshold_minutes_before_end_v2"
    const val THRESHOLD_PERCENT_LEGACY_KEY = "next_episode_threshold_percent"
    const val THRESHOLD_MINUTES_LEGACY_KEY = "next_episode_threshold_minutes_before_end"
    const val ANIME_SKIP_ENABLED_KEY = "animeskip_enabled"

    const val MIN_COUNTDOWN_SECONDS = 3
    const val MAX_COUNTDOWN_SECONDS = 15

    /** The Android TV's stored names for the auto-skipped kinds (AutoSkipSegmentType). */
    private val autoSkipNames = mapOf(
        "intro" to SkipSegmentKind.INTRO,
        "recap" to SkipSegmentKind.RECAP,
        "outro" to SkipSegmentKind.OUTRO,
        "movie-credits" to SkipSegmentKind.MOVIE_CREDITS,
    )

    fun from(settings: JsonObject): PlayerExtrasSettings {
        val features = settings["features"] as? JsonObject
        val player = features?.get(PLAYER_FEATURE) as? JsonObject
        val animeSkip = features?.get(ANIME_SKIP_FEATURE) as? JsonObject
        fun value(feature: JsonObject?, key: String): JsonElement? = (feature?.get(key) as? JsonObject)?.get("value")
        fun primitive(key: String): JsonPrimitive? = value(player, key) as? JsonPrimitive
        val defaults = PlayerExtrasSettings()

        val percent = (primitive(THRESHOLD_PERCENT_KEY)?.floatOrNull ?: primitive(THRESHOLD_PERCENT_LEGACY_KEY)?.floatOrNull ?: 99f)
            .halfStep(NextEpisodeCardRules.MIN_PERCENT, NextEpisodeCardRules.MAX_PERCENT)
        val minutes = (primitive(THRESHOLD_MINUTES_KEY)?.floatOrNull ?: primitive(THRESHOLD_MINUTES_LEGACY_KEY)?.floatOrNull ?: 2f)
            .halfStep(0f, NextEpisodeCardRules.MAX_MINUTES_BEFORE_END)
        val threshold = when (primitive(THRESHOLD_MODE_KEY)?.contentOrNull) {
            "PERCENTAGE" -> NextEpisodeCardRules.Threshold.Percent(percent)
            else -> NextEpisodeCardRules.Threshold.MinutesBeforeEnd(minutes)
        }
        return PlayerExtrasSettings(
            skipButton = primitive(SKIP_BUTTON_KEY)?.booleanOrNull ?: defaults.skipButton,
            autoSkip = (value(player, AUTO_SKIP_KEY) as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(autoSkipNames::get) }.toSet(),
            autoPlayNextEpisode = primitive(AUTO_PLAY_NEXT_KEY)?.booleanOrNull ?: defaults.autoPlayNextEpisode,
            countdownSeconds = (primitive(COUNTDOWN_KEY)?.intOrNull ?: defaults.countdownSeconds)
                .coerceIn(MIN_COUNTDOWN_SECONDS, MAX_COUNTDOWN_SECONDS),
            threshold = threshold,
            animeSkipEnabled = (value(animeSkip, ANIME_SKIP_ENABLED_KEY) as? JsonPrimitive)?.booleanOrNull ?: false,
        )
    }

    /** As the Android TV stores them: in half steps, within [min] and [max]. */
    private fun Float.halfStep(min: Float, max: Float): Float = kotlin.math.round(coerceIn(min, max) * 2f) / 2f
}
