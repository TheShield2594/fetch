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
import com.fetch.tv.core.sync.TvSyncDefaults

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
    /** `preload_next_episode_sources`: the next episode's sources are asked for before its card shows. */
    val preloadNextEpisode: Boolean = TvSyncDefaults.PlayerSettings.PRELOAD_NEXT_EPISODE_SOURCES,
    /** `stream_auto_play_timeout_seconds`: how long auto-play waits for the addons; sets how early a preload starts. */
    val sourceTimeoutSeconds: Int = DEFAULT_SOURCE_TIMEOUT_SECONDS,
    /** `stream_reuse_last_link_enabled`: the link that last played a movie or episode is offered again. */
    val reuseLastLink: Boolean = TvSyncDefaults.PlayerSettings.STREAM_REUSE_LAST_LINK_ENABLED,
    /** `stream_reuse_last_link_cache_hours`: how long that link is trusted, at least an hour. */
    val reuseLastLinkCacheHours: Int = TvSyncDefaults.PlayerSettings.STREAM_REUSE_LAST_LINK_CACHE_HOURS,
    /** `stream_auto_play_prefer_bingegroup_next_episode`: the next episode tries the same source group first. */
    val preferBingeGroup: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_PREFER_BINGEGROUP_NEXT_EPISODE,
    /** `stream_auto_play_next_episode_fallback_enabled`: without the same group, the next episode is picked as usual. */
    val nextEpisodeFallback: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_NEXT_EPISODE_FALLBACK_ENABLED,
    /** `stream_auto_play_reuse_binge_group`: a show's group is remembered for later sessions too. */
    val reuseBingeGroup: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_REUSE_BINGE_GROUP,
    /** `stream_auto_play_start_early`: a good enough best match starts without waiting for every addon. */
    val startEarly: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_START_EARLY,
    /** `stream_auto_play_next_source_on_failure`: a source that won't open gives way to the next one. */
    val nextSourceOnFailure: Boolean = TvSyncDefaults.PlayerSettings.STREAM_AUTO_PLAY_NEXT_SOURCE_ON_FAILURE,
) {
    /**
     * How long before the next episode's card (or the end of the file) its sources are asked for,
     * as the Android TV preloads: the auto-play timeout, at least 10 s and at most 30 s.
     */
    val preloadLeadSec: Double get() = sourceTimeoutSeconds.toLong().coerceIn(10L, 30L).toDouble()

    /**
     * What a Simple profile plays by, as the Android TV's `forSimpleProfile`: the next episode
     * always goes on (from any source when the last one's isn't there), a source that fails gives
     * way to the next, and nothing stops to ask: no "Are you still watching?" and no
     * recommendation at the end. The stored settings are untouched, so turning Simple off brings
     * them back.
     */
    fun forSimpleProfile(): PlayerExtrasSettings = copy(
        autoPlayNextEpisode = true,
        nextSourceOnFailure = true,
        nextEpisodeFallback = true,
        stillWatching = false,
        postPlay = false,
    )

    companion object {
        /** The Android TV's auto-play wait while none is stored ([StreamAutoPlaySettings.timeoutFromStored]). */
        const val DEFAULT_SOURCE_TIMEOUT_SECONDS = StreamAutoPlaySettings.DEFAULT_TIMEOUT_SECONDS
    }
}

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
    const val PRELOAD_NEXT_KEY = "preload_next_episode_sources"
    const val SOURCE_TIMEOUT_KEY = "stream_auto_play_timeout_seconds"
    const val REUSE_LAST_LINK_KEY = "stream_reuse_last_link_enabled"
    const val REUSE_LAST_LINK_HOURS_KEY = "stream_reuse_last_link_cache_hours"
    const val PREFER_BINGE_GROUP_KEY = "stream_auto_play_prefer_bingegroup_next_episode"
    const val NEXT_EPISODE_FALLBACK_KEY = "stream_auto_play_next_episode_fallback_enabled"
    const val REUSE_BINGE_GROUP_KEY = "stream_auto_play_reuse_binge_group"
    const val START_EARLY_KEY = "stream_auto_play_start_early"
    const val NEXT_SOURCE_ON_FAILURE_KEY = "stream_auto_play_next_source_on_failure"

    /** `next_episode_threshold_mode`'s stored names. */
    const val PERCENTAGE_MODE = "PERCENTAGE"
    const val MINUTES_MODE = "MINUTES_BEFORE_END"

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

        val (percent, minutes) = thresholds(settings)
        val threshold = when (primitive(THRESHOLD_MODE_KEY)?.contentOrNull) {
            PERCENTAGE_MODE -> percent
            else -> minutes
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
            preloadNextEpisode = primitive(PRELOAD_NEXT_KEY)?.booleanOrNull ?: defaults.preloadNextEpisode,
            // Read as the Android TV reads it. Its Unlimited is a large number: the lead stops at 30 s all the same.
            sourceTimeoutSeconds = StreamAutoPlaySettings.timeoutFromStored(primitive(SOURCE_TIMEOUT_KEY)?.intOrNull),
            reuseLastLink = primitive(REUSE_LAST_LINK_KEY)?.booleanOrNull ?: defaults.reuseLastLink,
            reuseLastLinkCacheHours = (primitive(REUSE_LAST_LINK_HOURS_KEY)?.intOrNull ?: defaults.reuseLastLinkCacheHours).coerceAtLeast(1),
            preferBingeGroup = primitive(PREFER_BINGE_GROUP_KEY)?.booleanOrNull ?: defaults.preferBingeGroup,
            nextEpisodeFallback = primitive(NEXT_EPISODE_FALLBACK_KEY)?.booleanOrNull ?: defaults.nextEpisodeFallback,
            reuseBingeGroup = primitive(REUSE_BINGE_GROUP_KEY)?.booleanOrNull ?: defaults.reuseBingeGroup,
            startEarly = primitive(START_EARLY_KEY)?.booleanOrNull ?: defaults.startEarly,
            nextSourceOnFailure = primitive(NEXT_SOURCE_ON_FAILURE_KEY)?.booleanOrNull ?: defaults.nextSourceOnFailure,
        )
    }

    /**
     * Both Up Next thresholds as stored, whichever mode is chosen, as the Android TV keeps both:
     * Settings shows the other's value when the mode changes. Within its limits, in half steps.
     */
    fun thresholds(settings: JsonObject): Pair<NextEpisodeCardRules.Threshold.Percent, NextEpisodeCardRules.Threshold.MinutesBeforeEnd> {
        val player = (settings["features"] as? JsonObject)?.get(PLAYER_FEATURE) as? JsonObject
        fun primitive(key: String): JsonPrimitive? = (player?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        val percent = (primitive(THRESHOLD_PERCENT_KEY)?.floatOrNull ?: primitive(THRESHOLD_PERCENT_LEGACY_KEY)?.floatOrNull ?: 99f)
            .halfStep(NextEpisodeCardRules.MIN_PERCENT, NextEpisodeCardRules.MAX_PERCENT)
        val minutes = (primitive(THRESHOLD_MINUTES_KEY)?.floatOrNull ?: primitive(THRESHOLD_MINUTES_LEGACY_KEY)?.floatOrNull ?: 2f)
            .halfStep(0f, NextEpisodeCardRules.MAX_MINUTES_BEFORE_END)
        return NextEpisodeCardRules.Threshold.Percent(percent) to NextEpisodeCardRules.Threshold.MinutesBeforeEnd(minutes)
    }

    /**
     * [settings] with [extras]' switches written as the Android TV stores them (`player_settings`,
     * each value with its type): the Skip button, what skips automatically, autoplay and its
     * countdown, "Are you still watching?", post-play, the Play button's pick and the ready check,
     * the Up Next threshold (its mode and both values, as the Android TV keeps both) and the
     * movie recommendation timing. Anime-Skip and every other key are kept as they are.
     */
    fun with(settings: JsonObject, extras: PlayerExtrasSettings): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val player = features[PLAYER_FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        fun flag(value: Boolean) = buildJsonObject { put("type", "boolean"); put("value", value) }
        fun number(value: Int) = buildJsonObject { put("type", "int"); put("value", value) }
        fun decimal(value: Float) = buildJsonObject { put("type", "float"); put("value", value) }
        fun text(value: String) = buildJsonObject { put("type", "string"); put("value", value) }
        // The value of the mode not chosen is kept as it was, as the Android TV's slider for it is.
        val old = from(settings).threshold
        val percent = (extras.threshold as? NextEpisodeCardRules.Threshold.Percent)?.percent
            ?: (old as? NextEpisodeCardRules.Threshold.Percent)?.percent
        val minutes = (extras.threshold as? NextEpisodeCardRules.Threshold.MinutesBeforeEnd)?.minutes
            ?: (old as? NextEpisodeCardRules.Threshold.MinutesBeforeEnd)?.minutes
        val thresholdEntries = buildMap {
            put(THRESHOLD_MODE_KEY, text(if (extras.threshold is NextEpisodeCardRules.Threshold.Percent) PERCENTAGE_MODE else MINUTES_MODE))
            percent?.let { put(THRESHOLD_PERCENT_KEY, decimal(it.halfStep(NextEpisodeCardRules.MIN_PERCENT, NextEpisodeCardRules.MAX_PERCENT))) }
            minutes?.let { put(THRESHOLD_MINUTES_KEY, decimal(it.halfStep(0f, NextEpisodeCardRules.MAX_MINUTES_BEFORE_END))) }
        }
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
            POST_PLAY_MOVIE_THRESHOLD_KEY to number(
                extras.postPlayMovieThresholdPercent.coerceIn(PostPlayRules.MIN_MOVIE_THRESHOLD_PERCENT, PostPlayRules.MAX_MOVIE_THRESHOLD_PERCENT)
            ),
        ) + thresholdEntries
        return JsonObject(settings + ("features" to JsonObject(features + (PLAYER_FEATURE to JsonObject(edited)))))
    }

    /** As the Android TV stores them: in half steps, within [min] and [max]. */
    private fun Float.halfStep(min: Float, max: Float): Float = kotlin.math.round(coerceIn(min, max) * 2f) / 2f
}
