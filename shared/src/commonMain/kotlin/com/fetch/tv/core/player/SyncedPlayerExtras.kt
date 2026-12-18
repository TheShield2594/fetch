package com.fetch.tv.core.player

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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
    /** "Are you still watching?" holds the next episode after [stillWatchingAfter] in a row. */
    val stillWatching: Boolean = true,
    /** 2 to 6. */
    val stillWatchingAfter: Int = 3,
    /** A recommendation shows as a movie ends, or a show's last aired episode does. */
    val postPlay: Boolean = true,
    /** How much of a movie plays before it shows without credits known: 80 to 100. */
    val postPlayMovieThresholdPercent: Int = PostPlayRules.DEFAULT_MOVIE_THRESHOLD_PERCENT,
    /** The title page asks the addons, after a stay, which file Play would start, and names it. */
    val bestMatchPreview: Boolean = true,
    /** Home asks the addons in the background whether its titles start at once (needs [bestMatchPreview]). */
    val readyCheck: Boolean = true,
)

/**
 * When autoplay stops to ask "Are you still watching?", as the Android TV decides it
 * (effectiveStillWatching): a kids profile's cap on episodes in a row asks even with the
 * setting off, and asks at whichever of the two comes first.
 */
object StillWatching {
    /** How many episodes in a row play on their own before the next one asks, or null for never. */
    fun askAfter(settings: PlayerExtrasSettings, kidsAutoplayCap: Int?): Int? = when {
        kidsAutoplayCap == null -> settings.stillWatchingAfter.takeIf { settings.stillWatching }
        settings.stillWatching -> minOf(settings.stillWatchingAfter, kidsAutoplayCap)
        else -> kidsAutoplayCap
    }

    /** Whether the next episode may start on its own after [inARow] did. */
    fun mayAutoplay(inARow: Int, settings: PlayerExtrasSettings, kidsAutoplayCap: Int?): Boolean =
        askAfter(settings, kidsAutoplayCap)?.let { inARow < it } ?: true
}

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
    const val STILL_WATCHING_KEY = "still_watching_enabled"
    const val STILL_WATCHING_AFTER_KEY = "still_watching_episode_threshold"
    const val POST_PLAY_KEY = "post_play_recommendations_enabled"
    const val POST_PLAY_MOVIE_THRESHOLD_KEY = "post_play_movie_threshold_percent"
    const val BEST_MATCH_PREVIEW_KEY = "best_match_preview_enabled"
    const val READY_CHECK_KEY = "ready_check_enabled"

    const val MIN_COUNTDOWN_SECONDS = 3
    const val MAX_COUNTDOWN_SECONDS = 15
    const val MIN_STILL_WATCHING_AFTER = 2
    const val MAX_STILL_WATCHING_AFTER = 6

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
            stillWatching = primitive(STILL_WATCHING_KEY)?.booleanOrNull ?: defaults.stillWatching,
            stillWatchingAfter = (primitive(STILL_WATCHING_AFTER_KEY)?.intOrNull ?: defaults.stillWatchingAfter)
                .coerceIn(MIN_STILL_WATCHING_AFTER, MAX_STILL_WATCHING_AFTER),
            postPlay = primitive(POST_PLAY_KEY)?.booleanOrNull ?: defaults.postPlay,
            postPlayMovieThresholdPercent = (primitive(POST_PLAY_MOVIE_THRESHOLD_KEY)?.intOrNull ?: defaults.postPlayMovieThresholdPercent)
                .coerceIn(PostPlayRules.MIN_MOVIE_THRESHOLD_PERCENT, PostPlayRules.MAX_MOVIE_THRESHOLD_PERCENT),
            bestMatchPreview = primitive(BEST_MATCH_PREVIEW_KEY)?.booleanOrNull ?: defaults.bestMatchPreview,
            readyCheck = primitive(READY_CHECK_KEY)?.booleanOrNull ?: defaults.readyCheck,
        )
    }

    /**
     * [settings] with [extras]' switches written as the Android TV stores them (`player_settings`,
     * each value with its type): the Skip button, what skips automatically, autoplay and its
     * countdown, "Are you still watching?", post-play, the Play button's pick and the ready check.
     * The Up Next threshold, the post-play timing, Anime-Skip and every other key are kept as
     * they are.
     */
    fun with(settings: JsonObject, extras: PlayerExtrasSettings): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val player = features[PLAYER_FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        fun flag(value: Boolean) = buildJsonObject { put("type", "boolean"); put("value", value) }
        fun number(value: Int) = buildJsonObject { put("type", "int"); put("value", value) }
        val skipNames = autoSkipNames.filterValues { it in extras.autoSkip }.keys.sorted()
        val edited = player + mapOf(
            SKIP_BUTTON_KEY to flag(extras.skipButton),
            AUTO_SKIP_KEY to buildJsonObject {
                put("type", "string_set")
                put("value", JsonArray(skipNames.map(::JsonPrimitive)))
            },
            AUTO_PLAY_NEXT_KEY to flag(extras.autoPlayNextEpisode),
            COUNTDOWN_KEY to number(extras.countdownSeconds.coerceIn(MIN_COUNTDOWN_SECONDS, MAX_COUNTDOWN_SECONDS)),
            STILL_WATCHING_KEY to flag(extras.stillWatching),
            STILL_WATCHING_AFTER_KEY to number(extras.stillWatchingAfter.coerceIn(MIN_STILL_WATCHING_AFTER, MAX_STILL_WATCHING_AFTER)),
            POST_PLAY_KEY to flag(extras.postPlay),
            BEST_MATCH_PREVIEW_KEY to flag(extras.bestMatchPreview),
            READY_CHECK_KEY to flag(extras.readyCheck),
        )
        return JsonObject(settings + ("features" to JsonObject(features + (PLAYER_FEATURE to JsonObject(edited)))))
    }

    /** As the Android TV stores them: in half steps, within [min] and [max]. */
    private fun Float.halfStep(min: Float, max: Float): Float = kotlin.math.round(coerceIn(min, max) * 2f) / 2f
}
