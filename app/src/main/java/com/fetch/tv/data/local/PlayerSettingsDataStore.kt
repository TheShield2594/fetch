@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.data.local

import com.fetch.tv.core.player.DisplayCapabilities
import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.player.LastPlaybackDiagnostics
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import javax.inject.Inject
import javax.inject.Singleton
import com.fetch.tv.ui.util.languageCodeToName
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import com.fetch.tv.ui.screens.player.FetchExoPlayerPerformanceHelper
import com.fetch.tv.ui.screens.settings.MemoryBudget
import com.fetch.tv.core.util.runSuspendCatching

/**
 * Available subtitle languages
 */
data class SubtitleLanguage(
    val code: String,
    val name: String
)

val SubtitleLanguage.displayName: String
    get() = languageCodeToName(code)

const val SUBTITLE_LANGUAGE_FORCED = "forced"

object SubtitleLanguageOption {
    const val DEVICE = "device"
}

val AVAILABLE_SUBTITLE_LANGUAGES = listOf(
    SubtitleLanguage("af", "Afrikaans"),
    SubtitleLanguage("sq", "Albanian"),
    SubtitleLanguage("am", "Amharic"),
    SubtitleLanguage("ar", "Arabic"),
    SubtitleLanguage("hy", "Armenian"),
    SubtitleLanguage("az", "Azerbaijani"),
    SubtitleLanguage("eu", "Basque"),
    SubtitleLanguage("be", "Belarusian"),
    SubtitleLanguage("bn", "Bengali"),
    SubtitleLanguage("bs", "Bosnian"),
    SubtitleLanguage("bg", "Bulgarian"),
    SubtitleLanguage("my", "Burmese"),
    SubtitleLanguage("ca", "Catalan"),
    SubtitleLanguage("zh", "Chinese"),
    SubtitleLanguage("zh-CN", "Chinese (Simplified)"),
    SubtitleLanguage("zh-TW", "Chinese (Traditional)"),
    SubtitleLanguage("hr", "Croatian"),
    SubtitleLanguage("cs", "Czech"),
    SubtitleLanguage("da", "Danish"),
    SubtitleLanguage("nl", "Dutch"),
    SubtitleLanguage("en", "English"),
    SubtitleLanguage("et", "Estonian"),
    SubtitleLanguage("tl", "Filipino"),
    SubtitleLanguage("fi", "Finnish"),
    SubtitleLanguage("fr", "French"),
    SubtitleLanguage("gl", "Galician"),
    SubtitleLanguage("ka", "Georgian"),
    SubtitleLanguage("de", "German"),
    SubtitleLanguage("el", "Greek"),
    SubtitleLanguage("gu", "Gujarati"),
    SubtitleLanguage("he", "Hebrew"),
    SubtitleLanguage("hi", "Hindi"),
    SubtitleLanguage("hu", "Hungarian"),
    SubtitleLanguage("is", "Icelandic"),
    SubtitleLanguage("id", "Indonesian"),
    SubtitleLanguage("ga", "Irish"),
    SubtitleLanguage("it", "Italian"),
    SubtitleLanguage("ja", "Japanese"),
    SubtitleLanguage("kn", "Kannada"),
    SubtitleLanguage("kk", "Kazakh"),
    SubtitleLanguage("km", "Khmer"),
    SubtitleLanguage("ko", "Korean"),
    SubtitleLanguage("lo", "Lao"),
    SubtitleLanguage("lv", "Latvian"),
    SubtitleLanguage("lt", "Lithuanian"),
    SubtitleLanguage("mk", "Macedonian"),
    SubtitleLanguage("ms", "Malay"),
    SubtitleLanguage("ml", "Malayalam"),
    SubtitleLanguage("mt", "Maltese"),
    SubtitleLanguage("mr", "Marathi"),
    SubtitleLanguage("mn", "Mongolian"),
    SubtitleLanguage("ne", "Nepali"),
    SubtitleLanguage("no", "Norwegian"),
    SubtitleLanguage("pa", "Punjabi"),
    SubtitleLanguage("fa", "Persian"),
    SubtitleLanguage("pl", "Polish"),
    SubtitleLanguage("pt", "Portuguese (Portugal)"),
    SubtitleLanguage("pt-br", "Portuguese (Brazil)"),
    SubtitleLanguage("ro", "Romanian"),
    SubtitleLanguage("ru", "Russian"),
    SubtitleLanguage("sr", "Serbian"),
    SubtitleLanguage("si", "Sinhala"),
    SubtitleLanguage("sk", "Slovak"),
    SubtitleLanguage("sl", "Slovenian"),
    SubtitleLanguage("es", "Spanish"),
    SubtitleLanguage("es-419", "Spanish (Latin America)"),
    SubtitleLanguage("sw", "Swahili"),
    SubtitleLanguage("sv", "Swedish"),
    SubtitleLanguage("ta", "Tamil"),
    SubtitleLanguage("te", "Telugu"),
    SubtitleLanguage("th", "Thai"),
    SubtitleLanguage("tr", "Turkish"),
    SubtitleLanguage("uk", "Ukrainian"),
    SubtitleLanguage("ur", "Urdu"),
    SubtitleLanguage("uz", "Uzbek"),
    SubtitleLanguage("vi", "Vietnamese"),
    SubtitleLanguage("cy", "Welsh"),
    SubtitleLanguage("zu", "Zulu")
)

val AVAILABLE_TMDB_LANGUAGES = AVAILABLE_SUBTITLE_LANGUAGES + listOf(
    SubtitleLanguage("en-AU", "English (Australia)"),
    SubtitleLanguage("en-CA", "English (Canada)"),
    SubtitleLanguage("en-GB", "English (United Kingdom)"),
)

/**
 * When subtitles turn on by themselves (#771).
 * - [AUTO]: forced-only when the audio is in the preferred subtitle language, full subtitles otherwise.
 * - [OFF]: nothing but forced narrative subtitles (signs, lines in another language).
 * - [ON]: always full subtitles in the preferred language.
 */
enum class SubtitleMode { AUTO, OFF, ON }

/**
 * The rows of one playback settings page, for its "Reset to default" (#900): each puts back exactly
 * the values its page shows. Buffer and network have their own resets, which keep the disk cache.
 */
enum class PlayerSettingsGroup { PLAYER_INTERFACE, SKIP_SEGMENTS, AUDIO, SUBTITLES, VIDEO, UP_NEXT, STREAM_SELECTION }

/**
 * Whether auto-selection should show only forced subtitles when the audio is in a language the
 * viewer reads. Auto and Off both follow the "Use forced subtitles" setting (Off then goes no
 * further, so with that setting off it shows nothing); On never does.
 */
/**
 * Whether ExoPlayer must not pick a subtitle by itself, leaving the choice to the player's own
 * auto-selection: when forced-only applies, and always in Off, which never wants a full track
 * whatever the "Use forced subtitles" setting says.
 */
val SubtitleStyleSettings.suppressPlayerTextAutoSelect: Boolean
    get() = forcedOnlyForMatchingAudio || mode == SubtitleMode.OFF

val SubtitleStyleSettings.forcedOnlyForMatchingAudio: Boolean
    get() = when (mode) {
        SubtitleMode.AUTO -> useForcedSubtitles
        SubtitleMode.OFF -> useForcedSubtitles
        SubtitleMode.ON -> false
    }

/**
 * Data class representing subtitle style settings
 */
data class SubtitleStyleSettings(
    val preferredLanguage: String = "en",
    val isPreferredLanguageSystemDefault: Boolean = true,
    val secondaryPreferredLanguage: String? = null,
    val useForcedSubtitles: Boolean = true,
    val mode: SubtitleMode = SubtitleMode.AUTO,
    val showOnlyPreferredLanguages: Boolean = false,
    // Matches what the store reads for an unset key, so the default is the same before and after load.
    val stripSdh: Boolean = false,
    val size: Int = 120, // Percentage (50-200)
    val verticalOffset: Int = 5, // Percentage from bottom (-20 to 50)
    val bold: Boolean = false,
    /**
     * Take size, colours, edges and font from the system caption settings (Accessibility ›
     * Captions) when they are on, instead of the style below (#453). Position stays the app's.
     * On until the user sets it or changes the app's own style (#936): it has no effect while
     * captions are off in the system, so someone who set captions up there gets them by default.
     */
    val useSystemCaptionStyle: Boolean = true,
    val textColor: Int = Color.White.toArgb(),
    val backgroundColor: Int = Color.Transparent.toArgb(),
    val outlineEnabled: Boolean = true,
    val outlineColor: Int = Color.Black.toArgb(),
    val hdrStyleEnabled: Boolean = false,
    val hdrTextColor: Int = Color.White.toArgb(),
    val hdrBrightness: Int = HDR_BRIGHTNESS_DEFAULT, // 0-100, see hdrBrightnessFactor
    /**
     * Not a setting: true on the style [forVideo] returns with the HDR override applied. That
     * override wins over the system caption style, which knows nothing of HDR brightness.
     */
    val hdrOverrideApplied: Boolean = false
) {
    /**
     * The style to render with: on HDR/Dolby Vision video with the override enabled, the HDR text
     * color replaces the text color and every subtitle color is dimmed by the HDR brightness.
     */
    fun forVideo(isHdrVideo: Boolean): SubtitleStyleSettings {
        if (!isHdrVideo || !hdrStyleEnabled) return this
        val factor = hdrBrightnessFactor(hdrBrightness)
        return copy(
            textColor = scaleColorBrightness(hdrTextColor, factor),
            backgroundColor = scaleColorBrightness(backgroundColor, factor),
            outlineColor = scaleColorBrightness(outlineColor, factor),
            hdrOverrideApplied = true
        )
    }

    /** The style the in-player editors show: on HDR video with the override enabled, its text color is the HDR one. */
    fun editableForVideo(isHdrVideo: Boolean): SubtitleStyleSettings {
        if (!isHdrVideo || !hdrStyleEnabled) return this
        return copy(textColor = hdrTextColor)
    }

    companion object {
        /** The outline's width where a renderer takes one (mpv on ASS, YouTube captions); not a setting (#780). */
        const val OUTLINE_WIDTH = 2

        const val HDR_BRIGHTNESS_MIN = 0
        const val HDR_BRIGHTNESS_MAX = 100
        const val HDR_BRIGHTNESS_DEFAULT = 40

        /** Maps the 0-100 setting onto 30%-100% of full brightness, so 0 still leaves readable text. */
        private fun hdrBrightnessFactor(brightness: Int): Float =
            (0.7f * brightness.coerceIn(HDR_BRIGHTNESS_MIN, HDR_BRIGHTNESS_MAX) + 30f) / 100f

        private fun scaleColorBrightness(color: Int, factor: Float): Int {
            val alpha = (color ushr 24) and 0xFF
            val red = (((color shr 16) and 0xFF) * factor).toInt()
            val green = (((color shr 8) and 0xFF) * factor).toInt()
            val blue = ((color and 0xFF) * factor).toInt()
            return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }
}

/**
 * Data class representing buffer settings
 */
data class BufferSettings(
    val minBufferMs: Int = DEFAULT_MIN_BUFFER_MS,
    val maxBufferMs: Int = DEFAULT_MAX_BUFFER_MS,
    val bufferForPlaybackMs: Int = DEFAULT_BUFFER_FOR_PLAYBACK_MS,
    val bufferForPlaybackAfterRebufferMs: Int = DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    val targetBufferSizeMb: Int = DEFAULT_TARGET_BUFFER_SIZE_MB,
    val backBufferDurationMs: Int = DEFAULT_BACK_BUFFER_DURATION_MS
) {
    companion object {
        const val DEFAULT_MIN_BUFFER_MS = 15_000
        const val DEFAULT_MAX_BUFFER_MS = 45_000
        const val DEFAULT_BUFFER_FOR_PLAYBACK_MS = 3_000
        const val DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_000
        const val DEFAULT_TARGET_BUFFER_SIZE_MB: Int = 50
        const val DEFAULT_BACK_BUFFER_DURATION_MS = 0
        /** Store clamps, which the settings sliders take their ranges from. */
        const val MAX_BUFFER_FOR_PLAYBACK_MS = 30_000
        const val MAX_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 60_000
    }
}

/**
 * Available audio language options
 */
object AudioLanguageOption {
    const val DEFAULT = "default"  // Use media file default
    const val DEVICE = "device"    // Use device locale
    const val ORIGINAL = "original"  // Use content's original language (from TMDB)
}

enum class AudioOutputChannels(
    val settingValue: String,
    val displayLabel: String,
    val channelCount: Int,
    val ffmpegLayoutName: String
) {
    CHANNELS_2_0("2.0", "2.0", 2, "stereo"),
    CHANNELS_2_1("2.1", "2.1", 3, "2.1"),
    CHANNELS_3_0("3.0", "3.0", 3, "3.0"),
    CHANNELS_3_1("3.1", "3.1", 4, "3.1"),
    CHANNELS_4_0("4.0", "4.0", 4, "4.0"),
    CHANNELS_4_1("4.1", "4.1", 5, "4.1"),
    CHANNELS_5_0("5.0", "5.0", 5, "5.0"),
    CHANNELS_5_1("5.1", "5.1", 6, "5.1"),
    CHANNELS_7_0("7.0", "7.0", 7, "7.0"),
    CHANNELS_7_1("7.1", "7.1", 8, "7.1");

    companion object {
        val default = CHANNELS_7_1

        fun fromSettingValue(value: String?): AudioOutputChannels {
            return entries.firstOrNull { it.settingValue == value } ?: default
        }
    }
}

/**
 * Data class representing player settings
 */
/**
 * What a Simple profile plays with, whatever is stored: Best match picks the file so no list of
 * sources is ever shown, the next episode always starts, and nobody is asked whether they're
 * still watching. The stored settings are untouched, so turning Simple off brings them back.
 */
fun PlayerSettings.forSimpleProfile(): PlayerSettings = copy(
    streamAutoPlayMode = StreamAutoPlayMode.BEST_MATCH,
    streamAutoPlayNextSourceOnFailure = true,
    streamAutoPlayNextEpisodeEnabled = true,
    streamAutoPlayNextEpisodeFallbackEnabled = true,
    stillWatchingEnabled = false,
    postPlayRecommendationsEnabled = false
)

data class PlayerSettings(
    val playerPreference: PlayerPreference = PlayerPreference.INTERNAL,
    val internalPlayerEngine: InternalPlayerEngine = InternalPlayerEngine.EXOPLAYER,
    val autoSwitchInternalPlayerOnError: Boolean = false,
    val useLibass: Boolean = true,
    val libassRenderType: LibassRenderType = LibassRenderType.OVERLAY_OPEN_GL,
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val bufferSettings: BufferSettings = BufferSettings(),
    // Audio settings
    val decoderPriority: Int = 1, // EXTENSION_RENDERER_MODE_ON (0=off, 1=on, 2=prefer)
    val downmixEnabled: Boolean = false,
    val audioOutputChannels: AudioOutputChannels = AudioOutputChannels.default,
    val maintainOriginalAudioOnDownmix: Boolean = true,
    val tunnelingEnabled: Boolean = false,
    val forceOpticalPassthrough: Boolean = false,
    val skipSilence: Boolean = false,
    val audioAmplificationDb: Int = 0,
    val centerMixLevelDb: Int = 0,
    val persistAudioAmplification: Boolean = false,
    val rememberAudioDelayPerDevice: Boolean = true,
    /** Night mode (#633): an RMS compressor and a limiter on the player's PCM output. */
    val nightModeEnabled: Boolean = false,
    val preferredAudioLanguage: String = AudioLanguageOption.DEVICE,
    val secondaryPreferredAudioLanguage: String? = null,
    val loadingOverlayEnabled: Boolean = true,
    val showPlayerLoadingStatus: Boolean = true,
    val pauseOverlayEnabled: Boolean = true,
    val osdClockEnabled: Boolean = true,
    /** Frames of the stream above the seek bubble, where the device and stream allow (#769). */
    val seekThumbnailsEnabled: Boolean = true,
    /** How far one press of Back / rewind goes, in seconds; keys and buttons share it (#407). */
    val seekBackSeconds: Int = DEFAULT_SEEK_BACK_SECONDS,
    /** How far one press of Forward / fast-forward goes, in seconds. */
    val seekForwardSeconds: Int = DEFAULT_SEEK_FORWARD_SECONDS,
    /** Seconds the player's controls stay up with no input while playing. */
    val controlsAutoHideSeconds: Int = DEFAULT_CONTROLS_AUTO_HIDE_SECONDS,
    /** How long the seek bubble stays up after a seek lands, in ms (#776). */
    val seekFeedbackLingerMs: Int = DEFAULT_SEEK_FEEDBACK_LINGER_MS,
    /** Seconds paused before the pause screen comes up (#776). */
    val pauseOverlayDelaySeconds: Int = DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS,
    /** The scrubber's right-hand label counts down the time left instead of the length (#776). */
    val showTimeRemaining: Boolean = false,
    val skipIntroEnabled: Boolean = true,
    // Off until asked for: the lookup sends each title's IMDb id to a third party (api.tiffara.com).
    val parentalGuideEnabled: Boolean = false,
    val autoSkipSegmentTypes: Set<AutoSkipSegmentType> = emptySet(),
    // Dolby Vision settings (libdovi conversion). dv7HandlingMode == HDR10_BASE_LAYER
    // replaces the legacy mapDV7ToHevc boolean (strip DV7, play HEVC base layer).
    val dv5ToDv81Enabled: Boolean = false,
    val dv7ToDv81PreserveMappingEnabled: Boolean = false,
    val dv7HandlingMode: Dv7HandlingMode = Dv7HandlingMode.AUTO,
    // Experimental libdovi conversion-mode override. -1 = auto (use the
    // profile-driven auto-pick); 0..4 = force that exact libdovi mode
    // (0 copy, 1 MEL, 2 8.1 no-op, 3 8.4 static, 4 8.1 preserve-mapping).
    // Only honored when dv7HandlingMode is OFF or DV81_LIBDOVI.
    val dv7LibdoviModeOverride: Int = -1,
    val stripHdr10PlusSei: Boolean = false,
    val mpvHi10pGnextSoftwareFallbackEnabled: Boolean = false,
    val mpvHardwareDecodeMode: MpvHardwareDecodeMode = MpvHardwareDecodeMode.AUTO_SAFE,
    // Display settings
    val frameRateMatchingMode: FrameRateMatchingMode = FrameRateMatchingMode.OFF,
    val resolutionMatchingEnabled: Boolean = false,
    /** Highest picture height adaptive (HLS/DASH) streams may step up to; 0 is no limit (#775). */
    val adaptiveVideoMaxHeight: Int = 0,
    // Stream selection settings
    val streamAutoPlayMode: StreamAutoPlayMode = StreamAutoPlayMode.BEST_MATCH,
    val streamRankingRules: StreamRankingRules = StreamRankingRules(),
    val streamAutoPlaySelectedAddons: Set<String> = emptySet(),
    val streamAutoPlayRegex: String = "",
    val postPlayRecommendationsEnabled: Boolean = true,
    val postPlayMovieThresholdPercent: Int = DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
    val streamAutoPlayNextEpisodeEnabled: Boolean = DEFAULT_AUTO_PLAY_NEXT_EPISODE_ENABLED,
    val streamAutoPlayNextEpisodeFallbackEnabled: Boolean = true,
    val streamAutoPlayPreferBingeGroupForNextEpisode: Boolean = true,
    val streamAutoPlayReuseBingeGroup: Boolean = false,
    val streamAutoPlayTimeoutSeconds: Int = 10,
    val preloadNextEpisodeSources: Boolean = false,
    val stillWatchingEnabled: Boolean = DEFAULT_STILL_WATCHING_ENABLED,
    val stillWatchingEpisodeThreshold: Int = DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD,
    /** Seconds the up-next card counts down before the next episode starts on its own. */
    val autoPlayCountdownSeconds: Int = DEFAULT_AUTO_PLAY_COUNTDOWN_SECONDS,
    val nextEpisodeThresholdMode: NextEpisodeThresholdMode = DEFAULT_NEXT_EPISODE_THRESHOLD_MODE,
    val nextEpisodeThresholdPercent: Float = 99f,
    val nextEpisodeThresholdMinutesBeforeEnd: Float = 2f,
    val streamReuseLastLinkEnabled: Boolean = true,
    /** Look up the Best match pick on detail pages so the Play button can name it. */
    val bestMatchPreviewEnabled: Boolean = true,
    /**
     * Best match: play the best stream found so far as soon as it reaches the preferred quality
     * (and is cached, when cached is preferred) instead of waiting for every addon.
     */
    val streamAutoPlayStartEarly: Boolean = true,
    /**
     * When a source won't open in the built-in player (after the other player has been tried),
     * play the next one in the ranking instead of stopping on the error.
     */
    val streamAutoPlayNextSourceOnFailure: Boolean = true,
    /**
     * Ask addons in the background about a few Continue Watching titles, on unmetered networks,
     * so Home can mark the ones that will start instantly.
     */
    val readyCheckEnabled: Boolean = true,
    val streamReuseLastLinkCacheHours: Int = 1,
    val externalPlayerForwardSubtitles: Boolean = false,
    val externalPlayerSendSkipSegments: Boolean = false,

    // Networking
    val bufferEngineEnabled: Boolean = false,
    val parallelNetworkEnabled: Boolean = false,
    /** When true the device memory budget caps the buffer; when false Target Buffer Size drives it. */
    val bufferBudgetManaged: Boolean = DEFAULT_BUFFER_BUDGET_MANAGED,
    /** When true, target buffer slider max is raised to 2GB regardless of device memory. */
    val allowLargeTargetBuffer: Boolean = DEFAULT_ALLOW_LARGE_TARGET_BUFFER,
    val vodCacheEnabled: Boolean = DEFAULT_VOD_CACHE_ENABLED,
    val vodCacheSizeMode: VodCacheSizeMode = DEFAULT_VOD_CACHE_SIZE_MODE,
    val vodCacheSizeMb: Int = DEFAULT_VOD_CACHE_SIZE_MB,
    val useParallelConnections: Boolean = DEFAULT_USE_PARALLEL_CONNECTIONS,
    val parallelConnectionCount: Int = DEFAULT_PARALLEL_CONNECTION_COUNT,
    val parallelChunkSizeKb: Int = DEFAULT_PARALLEL_CHUNK_SIZE_KB,
    // Fetch ExoPlayer Performance Mode
    val fetchPerformanceModeEnabled: Boolean = DEFAULT_FETCH_PERFORMANCE_MODE_ENABLED
) {
    /** Prefer FFmpeg/extension audio decoder (EXTENSION_RENDERER_MODE_PREFER). */
    val isPreferAppDecoder: Boolean
        get() = decoderPriority == 2

    /** FFmpeg downmix only runs when the app decoder is preferred. */
    val effectiveDownmixEnabled: Boolean
        get() = downmixEnabled && isPreferAppDecoder

    /**
     * Tunneled playback cannot share the FFmpeg audio path. Prefer-app decoder
     * (required for downmix) plus tunneling races at startup and playback never begins.
     */
    val isTunnelingCompatible: Boolean
        get() = !isPreferAppDecoder

    val effectiveTunnelingEnabled: Boolean
        get() = tunnelingEnabled && isTunnelingCompatible

    companion object {
        /*
         * Binge defaults (#408): a fresh profile chains episodes, with the "Still watching?"
         * prompt keeping that safe, and without outro markers the up-next card shows a fixed
         * time before the end rather than at 99%. Profiles that existed before keep the
         * LEGACY_* values unless they chose otherwise (see the binge-defaults migration).
         */
        const val DEFAULT_AUTO_PLAY_NEXT_EPISODE_ENABLED = true
        const val DEFAULT_STILL_WATCHING_ENABLED = true
        val DEFAULT_NEXT_EPISODE_THRESHOLD_MODE = NextEpisodeThresholdMode.MINUTES_BEFORE_END
        const val LEGACY_AUTO_PLAY_NEXT_EPISODE_ENABLED = false
        const val LEGACY_STILL_WATCHING_ENABLED = false
        val LEGACY_NEXT_EPISODE_THRESHOLD_MODE = NextEpisodeThresholdMode.PERCENTAGE

        const val DEFAULT_AUTO_PLAY_COUNTDOWN_SECONDS = 8

        const val DEFAULT_SEEK_BACK_SECONDS = 10
        const val DEFAULT_SEEK_FORWARD_SECONDS = 30
        val SEEK_BACK_SECONDS_VALUES: List<Int> = listOf(5, 10, 15, 20, 30, 45, 60)
        val SEEK_FORWARD_SECONDS_VALUES: List<Int> = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)

        const val DEFAULT_CONTROLS_AUTO_HIDE_SECONDS = 4
        val CONTROLS_AUTO_HIDE_SECONDS_VALUES: List<Int> = listOf(2, 3, 4, 5, 6, 8, 10, 15, 20, 30)
        const val DEFAULT_SEEK_FEEDBACK_LINGER_MS = 1_500
        val SEEK_FEEDBACK_LINGER_MS_VALUES: List<Int> = listOf(500, 1_000, 1_500, 2_000, 3_000, 5_000)
        const val DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS = 5
        val PAUSE_OVERLAY_DELAY_SECONDS_VALUES: List<Int> = listOf(2, 3, 5, 8, 10, 15, 30, 60)

        /** The stored value if it is one of [values], else the nearest one. */
        fun normalizeSeekSeconds(stored: Int?, values: List<Int>, default: Int): Int {
            val value = stored ?: return default
            return values.minByOrNull { kotlin.math.abs(it - value) } ?: default
        }
        const val MIN_AUTO_PLAY_COUNTDOWN_SECONDS = 3
        const val MAX_AUTO_PLAY_COUNTDOWN_SECONDS = 15

        const val DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD = 3
        const val MIN_STILL_WATCHING_EPISODE_THRESHOLD = 2
        const val MAX_STILL_WATCHING_EPISODE_THRESHOLD = 6
        const val DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 96
        const val MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 80
        const val MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 100

        const val STREAM_AUTOPLAY_TIMEOUT_UNLIMITED = Int.MAX_VALUE

        val STREAM_AUTOPLAY_TIMEOUT_VALUES: List<Int> =
            listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 25, 30, STREAM_AUTOPLAY_TIMEOUT_UNLIMITED)

        fun applyLegacyTimeoutSentinelMigration(stored: Int?): Int {
            val raw = stored ?: 3
            if (raw == 11) return STREAM_AUTOPLAY_TIMEOUT_UNLIMITED
            if (raw in STREAM_AUTOPLAY_TIMEOUT_VALUES) return raw
            return STREAM_AUTOPLAY_TIMEOUT_VALUES
                .filter { it != STREAM_AUTOPLAY_TIMEOUT_UNLIMITED }
                .minBy { kotlin.math.abs(it.toLong() - raw.toLong()) }
        }

        fun isBoundedTimeout(timeoutSeconds: Int): Boolean =
            timeoutSeconds > 0 && timeoutSeconds != STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

        const val DEFAULT_BUFFER_BUDGET_MANAGED = false
        const val DEFAULT_ALLOW_LARGE_TARGET_BUFFER = false
        const val LARGE_TARGET_BUFFER_MAX_MB = 2048
        const val DEFAULT_VOD_CACHE_ENABLED = false
        const val DEFAULT_VOD_CACHE_SIZE_MB = 500
        const val MIN_VOD_CACHE_SIZE_MB = 100
        const val MAX_VOD_CACHE_SIZE_MB = 65_536
        val DEFAULT_VOD_CACHE_SIZE_MODE: VodCacheSizeMode = VodCacheSizeMode.AUTO
        const val DEFAULT_USE_PARALLEL_CONNECTIONS = false
        const val DEFAULT_PARALLEL_CONNECTION_COUNT = 2
        const val DEFAULT_PARALLEL_CHUNK_SIZE_KB = 16 * 1024
        const val MIN_PARALLEL_CONNECTION_COUNT = 2
        const val MAX_PARALLEL_CONNECTION_COUNT = 4
        const val MIN_PARALLEL_CHUNK_SIZE_KB = 256
        const val MAX_PARALLEL_CHUNK_SIZE_KB = 128 * 1024
        const val DEFAULT_FETCH_PERFORMANCE_MODE_ENABLED = false
    }
}

enum class VodCacheSizeMode {
    AUTO, MANUAL
}

enum class FrameRateMatchingMode {
    OFF, START, START_STOP
}

/**
 * A profile's refresh-rate matching mode. A stored mode (or the older on/off flag, which meant
 * start/stop) is a choice someone made and is kept. With neither, the profile never touched the
 * setting and gets [deviceDefault].
 */
internal fun resolveFrameRateMatchingMode(
    storedMode: String?,
    legacyEnabled: Boolean?,
    deviceDefault: () -> FrameRateMatchingMode,
): FrameRateMatchingMode {
    storedMode?.let { raw ->
        FrameRateMatchingMode.entries.firstOrNull { it.name == raw }?.let { return it }
    }
    return when (legacyEnabled) {
        true -> FrameRateMatchingMode.START_STOP
        false -> FrameRateMatchingMode.OFF
        null -> deviceDefault()
    }
}

enum class NextEpisodeThresholdMode {
    PERCENTAGE, MINUTES_BEFORE_END
}


enum class MpvHardwareDecodeMode {
    LEGACY_DIRECT_COPY, AUTO_SAFE, HARDWARE_COPY, HARDWARE_DIRECT, DISABLED
}

enum class AutoSkipSegmentType(val storedValue: String) {
    INTRO("intro"),
    RECAP("recap"),
    OUTRO("outro"),
    MOVIE_CREDITS("movie-credits");

    companion object {
        fun fromStoredValue(value: String): AutoSkipSegmentType? =
            values().firstOrNull { it.storedValue == value }

        fun fromSkipIntervalType(type: String): AutoSkipSegmentType? = when (type.trim().lowercase()) {
            "op", "opening", "mixed-op", "intro" -> INTRO
            "recap" -> RECAP
            "ed", "ending", "mixed-ed", "outro", "credits" -> OUTRO
            "movie-credits" -> MOVIE_CREDITS
            else -> null
        }
    }
}

enum class PlayerPreference {
    INTERNAL, EXTERNAL, ASK_EVERY_TIME
}

enum class InternalPlayerEngine {
    EXOPLAYER,
    MPV_PLAYER,
    AUTO;

    companion object {
        /**
         * The engine a stored name stands for. mpv used to be stored as "MVP_PLAYER", the enum's
         * old misspelt name (#888), so that is still read as [MPV_PLAYER].
         */
        fun fromStoredName(name: String): InternalPlayerEngine? =
            if (name == "MVP_PLAYER") MPV_PLAYER else entries.firstOrNull { it.name == name }
    }
}

enum class LibassRenderType {
    CUES, EFFECTS_CANVAS, EFFECTS_OPEN_GL, OVERLAY_CANVAS, OVERLAY_OPEN_GL
}
/**
 * How DV7 streams should be handled at playback time.
 *
 * AUTO is the recommended default; it queries display capabilities and
 * routes via [com.fetch.tv.core.player.DolbyVisionBaseLayerPolicy].
 *
 * The other three values bypass the policy and apply unconditionally:
 * - HDR10_BASE_LAYER: ignore DV metadata, play HEVC base layer
 * - DV81_LIBDOVI: libdovi DV7 to DV8.1 conversion
 *   STRIP_DV: libdovi DV stripping
 * - OFF: pass DV7 through untouched (may glitch on hardware lacking DV7 support)
 */
enum class Dv7HandlingMode {
    AUTO,
    HDR10_BASE_LAYER,
    DV81_LIBDOVI,
    STRIP_DV,
    OFF;

    companion object {
        /** Tolerant string parser used by the DataStore. */
        fun fromStoredString(value: String?): Dv7HandlingMode = when (value) {
            AUTO.name -> AUTO
            HDR10_BASE_LAYER.name -> HDR10_BASE_LAYER
            DV81_LIBDOVI.name -> DV81_LIBDOVI
            STRIP_DV.name -> STRIP_DV
            OFF.name -> OFF
            else -> AUTO
        }
    }
}
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PlayerSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    @ApplicationContext private val context: Context
) {
    companion object {
        const val FEATURE = "player_settings"
        private const val AUDIO_AMPLIFICATION_DB_MIN = 0
        private const val AUDIO_AMPLIFICATION_DB_MAX = 10
        private const val CENTER_MIX_LEVEL_DB_MIN = -10
        private const val CENTER_MIX_LEVEL_DB_MAX = 30
    }

    private fun store(profileId: Int) =
        factory.get(profileId, FEATURE)

    /**
     * [profileId]'s store after its migrations. The setters that can write to a profile other
     * than the active one use it, so a new profile's first write can't make the binge-defaults
     * migration take it for an existing profile (#408).
     */
    private suspend fun migratedStore(profileId: Int) = store(profileId).also { migrateProfile(profileId) }

    /**
     * Runs [profileId]'s migrations now. Called when a profile is created, before anything is
     * written or copied into it, so it is recognised as new and gets the current defaults.
     */
    suspend fun prepareNewProfile(profileId: Int) = migrateProfile(profileId)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * What refresh-rate matching is for a profile that never chose (#204): switch when playback
     * starts and restore the original mode on leaving the player, when this TV's display can
     * switch to a film rate; otherwise off. Restoring keeps menus from running at 24 Hz after
     * a film. Worked out once per process.
     */
    private val deviceFrameRateMatchingDefault: FrameRateMatchingMode by lazy {
        if (DisplayCapabilities.defaultsToFrameRateMatching(context)) {
            FrameRateMatchingMode.START_STOP
        } else {
            FrameRateMatchingMode.OFF
        }
    }

    // Keys
    private val playerPreferenceKey = stringPreferencesKey("player_preference")
    private val internalPlayerEngineKey = stringPreferencesKey("internal_player_engine")
    private val autoSwitchInternalPlayerOnErrorKey = booleanPreferencesKey("auto_switch_internal_player_on_error")
    private val useLibassKey = booleanPreferencesKey("use_libass")
    private val libassRenderTypeKey = stringPreferencesKey("libass_render_type")
    private val decoderPriorityKey = intPreferencesKey("decoder_priority")
    private val downmixEnabledKey = booleanPreferencesKey("downmix_enabled")
    private val audioOutputChannelsKey = stringPreferencesKey("audio_output_channels")
    private val maintainOriginalAudioOnDownmixKey =
        booleanPreferencesKey("maintain_original_audio_on_downmix")
    private val downmixNormalizationEnabledLegacyKey =
        booleanPreferencesKey("downmix_normalization_enabled")
    private val tunnelingEnabledKey = booleanPreferencesKey("tunneling_enabled")
    private val forceOpticalPassthroughKey = booleanPreferencesKey("force_optical_passthrough")
    private val skipSilenceKey = booleanPreferencesKey("skip_silence")
    private val audioAmplificationDbKey = intPreferencesKey("audio_amplification_db")
    private val centerMixLevelDbKey = intPreferencesKey("center_mix_level_db")
    private val persistAudioAmplificationKey = booleanPreferencesKey("persist_audio_amplification")
    private val rememberAudioDelayPerDeviceKey = booleanPreferencesKey("remember_audio_delay_per_device")
    private val nightModeEnabledKey = booleanPreferencesKey("night_mode_enabled")
    private val preferredAudioLanguageKey = stringPreferencesKey("preferred_audio_language")
    private val secondaryPreferredAudioLanguageKey = stringPreferencesKey("secondary_preferred_audio_language")
    private val loadingOverlayEnabledKey = booleanPreferencesKey("loading_overlay_enabled")
    private val showPlayerLoadingStatusKey = booleanPreferencesKey("show_player_loading_status")
    private val pauseOverlayEnabledKey = booleanPreferencesKey("pause_overlay_enabled")
    private val osdClockEnabledKey = booleanPreferencesKey("osd_clock_enabled")
    private val seekThumbnailsEnabledKey = booleanPreferencesKey("seek_thumbnails_enabled")
    private val seekBackSecondsKey = intPreferencesKey("seek_back_seconds")
    private val seekForwardSecondsKey = intPreferencesKey("seek_forward_seconds")
    private val controlsAutoHideSecondsKey = intPreferencesKey("controls_auto_hide_seconds")
    private val seekFeedbackLingerMsKey = intPreferencesKey("seek_feedback_linger_ms")
    private val pauseOverlayDelaySecondsKey = intPreferencesKey("pause_overlay_delay_seconds")
    private val showTimeRemainingKey = booleanPreferencesKey("show_time_remaining")
    private val skipIntroEnabledKey = booleanPreferencesKey("skip_intro_enabled")
    private val parentalGuideEnabledKey = booleanPreferencesKey("parental_guide_enabled")
    private val autoSkipSegmentTypesKey = stringSetPreferencesKey("auto_skip_segment_types")

    // DV Keys
    // NOTE: pref-key STRINGS retain the legacy `experimental_*` names so users upgrading
    // from older versions don't lose their saved DV5/preserve-mapping toggle state. Only
    // the Kotlin var names here and the PlayerSettings field names were de-experimentalized.
    private val dv5ToDv81EnabledKey = booleanPreferencesKey("experimental_dv5_to_dv81_enabled")
    private val dv7ToDv81PreserveMappingEnabledKey = booleanPreferencesKey("experimental_dv7_to_dv81_preserve_mapping_enabled")
    private val dv7HandlingModeKey = stringPreferencesKey("dv7_handling_mode")
    // Legacy "DV7 - HEVC" boolean; the #780 migration folds it into dv7_handling_mode and deletes it.
    private val legacyMapDv7ToHevcKey = booleanPreferencesKey("map_dv7_to_hevc")
    private val dv7LibdoviModeOverrideKey = intPreferencesKey("dv7_libdovi_mode_override")
    private val stripHdr10PlusSeiKey = booleanPreferencesKey("strip_hdr10plus_sei")
    private val mpvHi10pGnextSoftwareFallbackEnabledKey =
        booleanPreferencesKey("mpv_hi10p_gnext_software_fallback_enabled")
    private val mpvHardwareDecodeModeKey = stringPreferencesKey("mpv_hardware_decode_mode")
    private val frameRateMatchingKey = booleanPreferencesKey("frame_rate_matching")
    private val frameRateMatchingModeKey = stringPreferencesKey("frame_rate_matching_mode")
    private val resolutionMatchingEnabledKey = booleanPreferencesKey("resolution_matching_enabled")
    private val adaptiveVideoMaxHeightKey = intPreferencesKey("adaptive_video_max_height")
    private val streamAutoPlayModeKey = stringPreferencesKey("stream_auto_play_mode")
    private val streamRankingRulesKey = stringPreferencesKey("stream_ranking_rules")
    private val rankingRulesJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val streamAutoPlaySelectedAddonsKey = stringSetPreferencesKey("stream_auto_play_selected_addons")
    private val streamAutoPlayRegexKey = stringPreferencesKey("stream_auto_play_regex")
    private val postPlayRecommendationsEnabledKey = booleanPreferencesKey("post_play_recommendations_enabled")
    private val postPlayMovieThresholdPercentKey = intPreferencesKey("post_play_movie_threshold_percent")
    private val streamAutoPlayNextEpisodeEnabledKey = booleanPreferencesKey("stream_auto_play_next_episode_enabled")
    private val streamAutoPlayNextEpisodeFallbackEnabledKey = booleanPreferencesKey("stream_auto_play_next_episode_fallback_enabled")
    private val streamAutoPlayPreferBingeGroupForNextEpisodeKey = booleanPreferencesKey("stream_auto_play_prefer_bingegroup_next_episode")
    private val streamAutoPlayReuseBingeGroupKey = booleanPreferencesKey("stream_auto_play_reuse_binge_group")
    private val streamAutoPlayTimeoutSecondsKey = intPreferencesKey("stream_auto_play_timeout_seconds")
    private val preloadNextEpisodeSourcesKey = booleanPreferencesKey("preload_next_episode_sources")
    private val stillWatchingEnabledKey = booleanPreferencesKey("still_watching_enabled")
    private val stillWatchingEpisodeThresholdKey = intPreferencesKey("still_watching_episode_threshold")
    private val autoPlayCountdownSecondsKey = intPreferencesKey("auto_play_countdown_seconds")
    private val nextEpisodeThresholdModeKey = stringPreferencesKey("next_episode_threshold_mode")
    private val nextEpisodeThresholdPercentLegacyKey = intPreferencesKey("next_episode_threshold_percent")
    private val nextEpisodeThresholdMinutesBeforeEndLegacyKey = intPreferencesKey("next_episode_threshold_minutes_before_end")
    private val nextEpisodeThresholdPercentKey = floatPreferencesKey("next_episode_threshold_percent_v2")
    private val nextEpisodeThresholdMinutesBeforeEndKey = floatPreferencesKey("next_episode_threshold_minutes_before_end_v2")
    private val streamReuseLastLinkEnabledKey = booleanPreferencesKey("stream_reuse_last_link_enabled")
    private val bestMatchPreviewEnabledKey = booleanPreferencesKey("best_match_preview_enabled")
    private val readyCheckEnabledKey = booleanPreferencesKey("ready_check_enabled")
    private val streamAutoPlayStartEarlyKey = booleanPreferencesKey("stream_auto_play_start_early")
    private val streamAutoPlayNextSourceOnFailureKey = booleanPreferencesKey("stream_auto_play_next_source_on_failure")
    private val streamReuseLastLinkCacheHoursKey = intPreferencesKey("stream_reuse_last_link_cache_hours")
    private val externalPlayerForwardSubtitlesKey = booleanPreferencesKey("external_player_forward_subtitles")
    private val externalPlayerSendSkipSegmentsKey = booleanPreferencesKey("external_player_send_skip_segments")

    // Network Keys
    private val vodCacheEnabledKey = booleanPreferencesKey("vod_cache_enabled")
    private val vodCacheSizeModeKey = stringPreferencesKey("vod_cache_size_mode")
    private val vodCacheSizeMbKey = intPreferencesKey("vod_cache_size_mb")
    private val useParallelConnectionsKey = booleanPreferencesKey("use_parallel_connections")
    private val bufferEngineEnabledKey = booleanPreferencesKey("buffer_engine_enabled")
    private val parallelNetworkEnabledKey = booleanPreferencesKey("parallel_network_enabled")
    private val allowLargeTargetBufferKey = booleanPreferencesKey("allow_large_target_buffer")
    private val bufferBudgetManagedKey = booleanPreferencesKey("buffer_budget_managed")
    private val parallelConnectionCountKey = intPreferencesKey("parallel_connection_count")
    private val parallelChunkSizeMbKey = intPreferencesKey("parallel_chunk_size_mb")
    private val parallelChunkSizeKbKey = intPreferencesKey("parallel_chunk_size_kb")
    private val lastPlaybackDiagnosticsKey = stringPreferencesKey("last_playback_diagnostics_json")


    // Subtitle style keys
    private val subtitlePreferredLanguageKey = stringPreferencesKey("subtitle_preferred_language")
    private val subtitleSecondaryLanguageKey = stringPreferencesKey("subtitle_secondary_language")
    private val subtitleUseForcedSubtitlesKey = booleanPreferencesKey("subtitle_use_forced_subtitles")
    private val subtitleModeKey = stringPreferencesKey("subtitle_mode")
    private val subtitleShowOnlyPreferredLanguagesKey = booleanPreferencesKey("subtitle_show_only_preferred_languages")
    private val subtitleStripSdhKey = booleanPreferencesKey("subtitle_strip_sdh")
    private val subtitleSizeKey = intPreferencesKey("subtitle_size")
    private val subtitleVerticalOffsetKey = intPreferencesKey("subtitle_vertical_offset")
    private val subtitleBoldKey = booleanPreferencesKey("subtitle_bold")
    private val subtitleTextColorKey = intPreferencesKey("subtitle_text_color")
    private val subtitleBackgroundColorKey = intPreferencesKey("subtitle_background_color")
    private val subtitleOutlineEnabledKey = booleanPreferencesKey("subtitle_outline_enabled")
    private val subtitleUseSystemCaptionStyleKey = booleanPreferencesKey("subtitle_use_system_caption_style")
    private val subtitleOutlineColorKey = intPreferencesKey("subtitle_outline_color")
    /** The app style the system caption style replaces; any of them set means the user styled subtitles. */
    private val subtitleAppStyleKeys: List<Preferences.Key<*>> by lazy {
        listOf(
            subtitleSizeKey,
            subtitleBoldKey,
            subtitleTextColorKey,
            subtitleBackgroundColorKey,
            subtitleOutlineEnabledKey,
            subtitleOutlineColorKey
        )
    }
    private val subtitleHdrStyleEnabledKey = booleanPreferencesKey("subtitle_hdr_style_enabled")
    private val subtitleHdrTextColorKey = intPreferencesKey("subtitle_hdr_text_color")
    private val subtitleHdrBrightnessKey = intPreferencesKey("subtitle_hdr_brightness")

    // Buffer settings keys
    private val minBufferMsKey = intPreferencesKey("min_buffer_ms")
    private val maxBufferMsKey = intPreferencesKey("max_buffer_ms")
    private val bufferForPlaybackMsKey = intPreferencesKey("buffer_for_playback_ms")
    private val bufferForPlaybackAfterRebufferMsKey = intPreferencesKey("buffer_for_playback_after_rebuffer_ms")
    private val targetBufferSizeMbKey = intPreferencesKey("target_buffer_size_mb")
    private val backBufferDurationMsKey = intPreferencesKey("back_buffer_duration_ms")
    private val fetchPerformanceModeEnabledKey = booleanPreferencesKey("fetch_performance_mode_enabled")

    private val migrationLoadControlDefaultsAlignedDoneKey = booleanPreferencesKey("migration_load_control_defaults_aligned_done")
    private val migrationLoadControlDefaultsRetunedDoneKey = booleanPreferencesKey("migration_load_control_defaults_retuned_done")
    private val migrationLoadControlMinBufferRetunedDoneKey = booleanPreferencesKey("migration_load_control_min_buffer_retuned_done")
    private val migrationVodCacheSplitDoneKey = booleanPreferencesKey("migration_vod_cache_split_done")
    private val migrationBackBufferDurationBumpedDoneKey = booleanPreferencesKey("migration_back_buffer_duration_bumped_done")
    private val migrationMaxBufferBumpedDoneKey = booleanPreferencesKey("migration_max_buffer_bumped_done")
    private val migrationTargetBufferSizeBumpedDoneKey = booleanPreferencesKey("migration_target_buffer_size_bumped_done")
    private val migrationAfterRebufferLoweredDoneKey = booleanPreferencesKey("migration_after_rebuffer_lowered_done")
    private val migrationBackBufferDurationReducedDoneKey = booleanPreferencesKey("migration_back_buffer_duration_reduced_done")
    private val migrationTargetBufferSizeReducedDoneKey = booleanPreferencesKey("migration_target_buffer_size_reduced_done")
    private val migrationAllowLargeTargetBufferOffDoneKey = booleanPreferencesKey("migration_allow_large_target_buffer_off_done")
    private val migrationBufferBudgetManagedExoDoneKey = booleanPreferencesKey("migration_buffer_budget_managed_exo_done")
    private val migrationVodCacheBackBufferZeroedDoneKey = booleanPreferencesKey("migration_vod_cache_back_buffer_zeroed_done")
    private val migrationBingeDefaultsDoneKey = booleanPreferencesKey("migration_binge_defaults_done")
    private val migrationLegacyPlayerKeysFoldedDoneKey = booleanPreferencesKey(MIGRATION_LEGACY_PLAYER_KEYS_FOLDED_DONE)
    init {
        ioScope.launch {
            profileManager.activeProfileId.collect { pid ->
                migrateProfile(pid)
            }
        }
    }

    private suspend fun migrateProfile(profileId: Int) {
        factory.get(profileId, FEATURE).edit { prefs ->
                // Binge defaults (#408). A profile with anything stored already existed before
                // the defaults changed (every activation writes this file's migration flags),
                // so it keeps what it played with: the old values are written for the settings
                // it never chose. An empty store is a new profile and gets the new defaults.
                // Runs first, before the migrations below write their flags.
                if (prefs[migrationBingeDefaultsDoneKey] != true) {
                    if (prefs.asMap().isNotEmpty()) {
                        if (prefs[streamAutoPlayNextEpisodeEnabledKey] == null) {
                            prefs[streamAutoPlayNextEpisodeEnabledKey] =
                                PlayerSettings.LEGACY_AUTO_PLAY_NEXT_EPISODE_ENABLED
                        }
                        if (prefs[stillWatchingEnabledKey] == null) {
                            prefs[stillWatchingEnabledKey] = PlayerSettings.LEGACY_STILL_WATCHING_ENABLED
                        }
                        if (prefs[nextEpisodeThresholdModeKey] == null) {
                            prefs[nextEpisodeThresholdModeKey] =
                                PlayerSettings.LEGACY_NEXT_EPISODE_THRESHOLD_MODE.name
                        }
                    }
                    prefs[migrationBingeDefaultsDoneKey] = true
                }

                val loadControlMigrated = prefs[migrationLoadControlDefaultsAlignedDoneKey] ?: false
                if (!loadControlMigrated) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val legacyDefaultsDetected = (currentMin == null && currentMax == null) || (currentMin == 15_000 && currentMax == 25_000)
                    if (legacyDefaultsDetected) {
                        prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                    }
                    prefs[migrationLoadControlDefaultsAlignedDoneKey] = true
                }

                val loadControlRetuned = prefs[migrationLoadControlDefaultsRetunedDoneKey] ?: false
                if (!loadControlRetuned) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val currentPlayback = prefs[bufferForPlaybackMsKey]
                    val currentPlaybackAfterRebuffer = prefs[bufferForPlaybackAfterRebufferMsKey]
                    val currentTargetBuffer = prefs[targetBufferSizeMbKey]

                    val previousDefaultsDetected = currentMin == 50_000 && currentMax == 50_000 && currentPlayback == 2_500 && currentPlaybackAfterRebuffer == 5_000 && currentTargetBuffer == 0
                    val olderDefaultsDetected = currentMin == 15_000 && currentMax == 25_000

                    if (previousDefaultsDetected || olderDefaultsDetected) {
                        prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                        prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                        prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationLoadControlDefaultsRetunedDoneKey] = true
                }

                val minBufferRetuned = prefs[migrationLoadControlMinBufferRetunedDoneKey] ?: false
                if (!minBufferRetuned) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val currentPlayback = prefs[bufferForPlaybackMsKey]
                    val currentPlaybackAfterRebuffer = prefs[bufferForPlaybackAfterRebufferMsKey]
                    val currentTargetBuffer = prefs[targetBufferSizeMbKey]
                    val currentBackBuffer = prefs[backBufferDurationMsKey]
                    val currentRetainBackBuffer = prefs[booleanPreferencesKey(REMOVED_RETAIN_BACK_BUFFER_KEY)]

                    val previousRetunedDefaultsDetected = currentMin == 50_000 && currentMax == 50_000 && currentPlayback == 5_000 && currentPlaybackAfterRebuffer == BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS && currentTargetBuffer == BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB && (currentBackBuffer == null || currentBackBuffer == BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS) && (currentRetainBackBuffer == null || !currentRetainBackBuffer)

                    if (previousRetunedDefaultsDetected) prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                    prefs[migrationLoadControlMinBufferRetunedDoneKey] = true
                }

                // VOD cache split: previously the disk cache was implicitly on with the
                // parallel-network section. Now it has its own toggle, defaulting to on.
                val vodCacheSplitMigrated = prefs[migrationVodCacheSplitDoneKey] ?: false
                if (!vodCacheSplitMigrated) {
                    if (prefs[vodCacheEnabledKey] == null) {
                        prefs[vodCacheEnabledKey] = PlayerSettings.DEFAULT_VOD_CACHE_ENABLED
                    }
                    prefs[migrationVodCacheSplitDoneKey] = true
                }

                // Back buffer bump from prior 10s default.
                val backBufferBumped = prefs[migrationBackBufferDurationBumpedDoneKey] ?: false
                if (!backBufferBumped) {
                    val currentBackBuffer = prefs[backBufferDurationMsKey]
                    if (currentBackBuffer == null || currentBackBuffer == 10_000) {
                        prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                    }
                    prefs[migrationBackBufferDurationBumpedDoneKey] = true
                }

                // Max buffer bump from prior 30s default.
                val maxBufferBumped = prefs[migrationMaxBufferBumpedDoneKey] ?: false
                if (!maxBufferBumped) {
                    val currentMax = prefs[maxBufferMsKey]
                    if (currentMax == null || currentMax == 30_000) {
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                    }
                    prefs[migrationMaxBufferBumpedDoneKey] = true
                }

                // Target buffer bump from prior 100MB default.
                val targetBufferBumped = prefs[migrationTargetBufferSizeBumpedDoneKey] ?: false
                if (!targetBufferBumped) {
                    val currentTarget = prefs[targetBufferSizeMbKey]
                    if (currentTarget == null || currentTarget == 100) {
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationTargetBufferSizeBumpedDoneKey] = true
                }

                // After-rebuffer threshold lowered from prior 5s default for faster resume.
                val afterRebufferLowered = prefs[migrationAfterRebufferLoweredDoneKey] ?: false
                if (!afterRebufferLowered) {
                    val currentAfter = prefs[bufferForPlaybackAfterRebufferMsKey]
                    if (currentAfter == null || currentAfter == 5_000) {
                        prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                    }
                    prefs[migrationAfterRebufferLoweredDoneKey] = true
                }

                // Back buffer reduced from interim 30s due to heap pressure on high-bitrate content.
                val backBufferReduced = prefs[migrationBackBufferDurationReducedDoneKey] ?: false
                if (!backBufferReduced) {
                    val currentBack = prefs[backBufferDurationMsKey]
                    if (currentBack == null || currentBack == 30_000) {
                        prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                    }
                    prefs[migrationBackBufferDurationReducedDoneKey] = true
                }

                // Corrects users from a 125 interim build back to the 150 default.
                val targetBufferCorrected = prefs[migrationTargetBufferSizeReducedDoneKey] ?: false
                if (!targetBufferCorrected) {
                    val currentTarget = prefs[targetBufferSizeMbKey]
                    if (currentTarget == 125) {
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationTargetBufferSizeReducedDoneKey] = true
                }

                val allowLargeOff = prefs[migrationAllowLargeTargetBufferOffDoneKey] ?: false
                if (!allowLargeOff) {
                    if (prefs[allowLargeTargetBufferKey] == true) {
                        val safeLimitMb =
                            FetchExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context)
                        val storedTarget = prefs[targetBufferSizeMbKey]
                        if (storedTarget == null || storedTarget <= safeLimitMb) {
                            prefs[allowLargeTargetBufferKey] = false
                        }
                    }
                    prefs[migrationAllowLargeTargetBufferOffDoneKey] = true
                }

                val budgetManagedExo = prefs[migrationBufferBudgetManagedExoDoneKey] ?: false
                if (!budgetManagedExo) {
                    if (!isNativeMemoryActive(prefs) && prefs[bufferBudgetManagedKey] != true) {
                        prefs[bufferBudgetManagedKey] = true
                    }
                    prefs[migrationBufferBudgetManagedExoDoneKey] = true
                }

                val vodBackBufferZeroed = prefs[migrationVodCacheBackBufferZeroedDoneKey] ?: false
                if (!vodBackBufferZeroed) {
                    if (prefs[vodCacheEnabledKey] == true) prefs[backBufferDurationMsKey] = 0
                    prefs[migrationVodCacheBackBufferZeroedDoneKey] = true
                }

                // Last, after every migration that still reads them (#780): the read-only legacy
                // keys are folded into the keys that replaced them, then they and the settings
                // nothing read are deleted.
                val legacyKeysFolded = prefs[migrationLegacyPlayerKeysFoldedDoneKey] ?: false
                if (!legacyKeysFolded) {
                    if (prefs[dv7HandlingModeKey] == null && prefs[legacyMapDv7ToHevcKey] == true) {
                        prefs[dv7HandlingModeKey] = Dv7HandlingMode.HDR10_BASE_LAYER.name
                    }
                    if (prefs[nextEpisodeThresholdPercentKey] == null) {
                        prefs[nextEpisodeThresholdPercentLegacyKey]?.let { prefs[nextEpisodeThresholdPercentKey] = it.toFloat() }
                    }
                    if (prefs[nextEpisodeThresholdMinutesBeforeEndKey] == null) {
                        prefs[nextEpisodeThresholdMinutesBeforeEndLegacyKey]?.let {
                            prefs[nextEpisodeThresholdMinutesBeforeEndKey] = it.toFloat()
                        }
                    }
                    val legacyNormalization = prefs[downmixNormalizationEnabledLegacyKey]
                    if (prefs[downmixEnabledKey] == null && legacyNormalization != null) prefs[downmixEnabledKey] = true
                    if (prefs[maintainOriginalAudioOnDownmixKey] == null && legacyNormalization != null) {
                        prefs[maintainOriginalAudioOnDownmixKey] = !legacyNormalization
                    }
                    prefs.remove(legacyMapDv7ToHevcKey)
                    prefs.remove(nextEpisodeThresholdPercentLegacyKey)
                    prefs.remove(nextEpisodeThresholdMinutesBeforeEndLegacyKey)
                    prefs.remove(downmixNormalizationEnabledLegacyKey)
                    prefs.remove(stringPreferencesKey("subtitle_organization_mode"))
                    prefs.remove(booleanPreferencesKey("enable_http2"))
                    prefs.remove(booleanPreferencesKey(REMOVED_RETAIN_BACK_BUFFER_KEY))
                    prefs.remove(intPreferencesKey("resize_mode"))
                    prefs.remove(booleanPreferencesKey("enable_buffer_logs"))
                    prefs.remove(intPreferencesKey("subtitle_outline_width"))
                    prefs[migrationLegacyPlayerKeysFoldedDoneKey] = true
                }

                val min = prefs[minBufferMsKey]
                val max = prefs[maxBufferMsKey]
                if (min != null && max != null && max < min) prefs[maxBufferMsKey] = min

                prefs[vodCacheSizeMbKey]?.let { current ->
                    val normalized = current.coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB)
                    if (normalized != current) prefs[vodCacheSizeMbKey] = normalized
                }
                prefs[vodCacheSizeModeKey]?.let { raw ->
                    val normalized = runSuspendCatching { VodCacheSizeMode.valueOf(raw) }.getOrDefault(PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE).name
                    if (normalized != raw) prefs[vodCacheSizeModeKey] = normalized
                }

                val preferredAudioLanguage = prefs[preferredAudioLanguageKey]
                if (preferredAudioLanguage != null) {
                    val normalizedPreferredAudioLanguage = normalizeSelectableLanguageCode(preferredAudioLanguage)
                    if (normalizedPreferredAudioLanguage != preferredAudioLanguage) {
                        prefs[preferredAudioLanguageKey] = normalizedPreferredAudioLanguage
                    }
                }

                val secondaryPreferredAudioLanguage = prefs[secondaryPreferredAudioLanguageKey]
                if (secondaryPreferredAudioLanguage != null) {
                    val normalizedSecondaryPreferredAudioLanguage = normalizeSecondaryAudioLanguageCode(secondaryPreferredAudioLanguage)
                    if (normalizedSecondaryPreferredAudioLanguage != secondaryPreferredAudioLanguage) {
                        if (normalizedSecondaryPreferredAudioLanguage != null) prefs[secondaryPreferredAudioLanguageKey] = normalizedSecondaryPreferredAudioLanguage
                        else prefs.remove(secondaryPreferredAudioLanguageKey)
                    }
                }

            val preferredSubtitleLanguage = prefs[subtitlePreferredLanguageKey]
            if (preferredSubtitleLanguage != null) {
                val normalizedPreferredSubtitleLanguage =
                    normalizeSelectableLanguageCode(preferredSubtitleLanguage)
                if (normalizedPreferredSubtitleLanguage != preferredSubtitleLanguage) {
                    prefs[subtitlePreferredLanguageKey] = normalizedPreferredSubtitleLanguage
                }
            }

            val secondarySubtitleLanguage = prefs[subtitleSecondaryLanguageKey]
            if (secondarySubtitleLanguage != null) {
                val normalizedSecondarySubtitleLanguage =
                    normalizeSelectableLanguageCode(secondarySubtitleLanguage)
                if (normalizedSecondarySubtitleLanguage != secondarySubtitleLanguage) {
                    prefs[subtitleSecondaryLanguageKey] = normalizedSecondarySubtitleLanguage
                }
            }

            val normalizedPreferredSubtitleLanguage =
                preferredSubtitleLanguage?.let(::normalizeSelectableLanguageCode)
            val normalizedSecondarySubtitleLanguage =
                secondarySubtitleLanguage?.let(::normalizeSelectableLanguageCode)
            when {
                normalizedPreferredSubtitleLanguage == SUBTITLE_LANGUAGE_FORCED -> {
                    prefs[subtitleUseForcedSubtitlesKey] = true
                    val migratedPreferred = normalizedSecondarySubtitleLanguage
                        ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED || it == "none" }
                        ?: SubtitleLanguageOption.DEVICE
                    prefs[subtitlePreferredLanguageKey] = migratedPreferred
                    prefs.remove(subtitleSecondaryLanguageKey)
                }
                normalizedSecondarySubtitleLanguage == SUBTITLE_LANGUAGE_FORCED -> {
                    prefs[subtitleUseForcedSubtitlesKey] = true
                    prefs.remove(subtitleSecondaryLanguageKey)
                }
            }
        }
    }

    /**
     * Flow of current player settings
     */
    val playerSettings: Flow<PlayerSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        // Simple read from this profile itself, so the first value after a switch can't carry the
        // last profile's: it waits for the profile list rather than guess.
        combine(playerSettingsFor(pid), profileManager.loadedProfiles.filterNotNull()) { settings, profiles ->
            val simple = profiles.firstOrNull { it.id == pid }?.isSimple == true
            if (simple) settings.forSimpleProfile() else settings
        }
    }

    /** One profile's player settings, whichever profile is active; the profile editor reads these. */
    fun playerSettingsFor(profileId: Int): Flow<PlayerSettings> =
        factory.get(profileId, FEATURE).data.onStart { migrateProfile(profileId) }
            .map { prefs -> readPlayerSettings(prefs) }

    /** What a profile gets before it changes anything: the mapping below read from empty preferences. */
    val defaultPlayerSettings: PlayerSettings by lazy { readPlayerSettings(emptyPreferences()) }

    /**
     * [key]'s value, or null when it is missing or holds another type: a synced setting
     * written as another type by another device or app version falls back to its own
     * default, rather than throwing and taking every other player setting with it.
     */
    private inline fun <reified T : Any> Preferences.readOrNull(key: Preferences.Key<T>): T? = this[key] as? T

    private fun readPlayerSettings(prefs: Preferences): PlayerSettings =
        try {
            PlayerSettings(
                playerPreference = prefs.readOrNull(playerPreferenceKey)?.let {
                    runCatching { PlayerPreference.valueOf(it) }.getOrDefault(PlayerPreference.INTERNAL)
                } ?: PlayerPreference.INTERNAL,
                internalPlayerEngine = prefs.readOrNull(internalPlayerEngineKey)
                    ?.let(InternalPlayerEngine::fromStoredName)
                    ?: InternalPlayerEngine.EXOPLAYER,
                autoSwitchInternalPlayerOnError = prefs.readOrNull(autoSwitchInternalPlayerOnErrorKey) ?: false,
                useLibass = prefs.readOrNull(useLibassKey) ?: true,
                libassRenderType = prefs.readOrNull(libassRenderTypeKey)?.let {
                    try { LibassRenderType.valueOf(it) } catch (e: Exception) { LibassRenderType.OVERLAY_OPEN_GL }
                } ?: LibassRenderType.OVERLAY_OPEN_GL,
                decoderPriority = prefs.readOrNull(decoderPriorityKey) ?: 1,
                downmixEnabled =
                    prefs.readOrNull(downmixEnabledKey)
                        ?: (prefs.readOrNull(audioOutputChannelsKey) != null || prefs.readOrNull(maintainOriginalAudioOnDownmixKey) != null),
                audioOutputChannels = AudioOutputChannels.fromSettingValue(
                    prefs.readOrNull(audioOutputChannelsKey)
                ),
                maintainOriginalAudioOnDownmix =
                    prefs.readOrNull(maintainOriginalAudioOnDownmixKey) ?: true,
                tunnelingEnabled = prefs.readOrNull(tunnelingEnabledKey) ?: false,
                forceOpticalPassthrough = prefs.readOrNull(forceOpticalPassthroughKey) ?: false,
                skipSilence = prefs.readOrNull(skipSilenceKey) ?: false,
                audioAmplificationDb = (prefs.readOrNull(audioAmplificationDbKey) ?: 0).coerceIn(
                    AUDIO_AMPLIFICATION_DB_MIN,
                    AUDIO_AMPLIFICATION_DB_MAX
                ),
                centerMixLevelDb = (prefs.readOrNull(centerMixLevelDbKey) ?: 0).coerceIn(
                    CENTER_MIX_LEVEL_DB_MIN,
                    CENTER_MIX_LEVEL_DB_MAX
                ),
                persistAudioAmplification = prefs.readOrNull(persistAudioAmplificationKey) ?: false,
                rememberAudioDelayPerDevice = prefs.readOrNull(rememberAudioDelayPerDeviceKey) ?: true,
                nightModeEnabled = prefs.readOrNull(nightModeEnabledKey) ?: false,
                preferredAudioLanguage = normalizeSelectableLanguageCode(
                    prefs.readOrNull(preferredAudioLanguageKey) ?: AudioLanguageOption.DEVICE
                ),
                secondaryPreferredAudioLanguage = prefs.readOrNull(secondaryPreferredAudioLanguageKey)
                    ?.let(::normalizeSecondaryAudioLanguageCode),
                loadingOverlayEnabled = prefs.readOrNull(loadingOverlayEnabledKey) ?: true,
                showPlayerLoadingStatus = prefs.readOrNull(showPlayerLoadingStatusKey) ?: true,
                pauseOverlayEnabled = prefs.readOrNull(pauseOverlayEnabledKey) ?: true,
                osdClockEnabled = prefs.readOrNull(osdClockEnabledKey) ?: true,
                seekThumbnailsEnabled = prefs.readOrNull(seekThumbnailsEnabledKey) ?: true,
                seekBackSeconds = PlayerSettings.normalizeSeekSeconds(
                    prefs.readOrNull(seekBackSecondsKey),
                    PlayerSettings.SEEK_BACK_SECONDS_VALUES,
                    PlayerSettings.DEFAULT_SEEK_BACK_SECONDS
                ),
                seekForwardSeconds = PlayerSettings.normalizeSeekSeconds(
                    prefs.readOrNull(seekForwardSecondsKey),
                    PlayerSettings.SEEK_FORWARD_SECONDS_VALUES,
                    PlayerSettings.DEFAULT_SEEK_FORWARD_SECONDS
                ),
                controlsAutoHideSeconds = PlayerSettings.normalizeSeekSeconds(
                    prefs.readOrNull(controlsAutoHideSecondsKey),
                    PlayerSettings.CONTROLS_AUTO_HIDE_SECONDS_VALUES,
                    PlayerSettings.DEFAULT_CONTROLS_AUTO_HIDE_SECONDS
                ),
                seekFeedbackLingerMs = PlayerSettings.normalizeSeekSeconds(
                    prefs.readOrNull(seekFeedbackLingerMsKey),
                    PlayerSettings.SEEK_FEEDBACK_LINGER_MS_VALUES,
                    PlayerSettings.DEFAULT_SEEK_FEEDBACK_LINGER_MS
                ),
                pauseOverlayDelaySeconds = PlayerSettings.normalizeSeekSeconds(
                    prefs.readOrNull(pauseOverlayDelaySecondsKey),
                    PlayerSettings.PAUSE_OVERLAY_DELAY_SECONDS_VALUES,
                    PlayerSettings.DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS
                ),
                showTimeRemaining = prefs.readOrNull(showTimeRemainingKey) ?: false,
                skipIntroEnabled = prefs.readOrNull(skipIntroEnabledKey) ?: true,
                parentalGuideEnabled = prefs.readOrNull(parentalGuideEnabledKey) ?: false,
                autoSkipSegmentTypes = prefs.readOrNull(autoSkipSegmentTypesKey)
                    ?.mapNotNull(AutoSkipSegmentType::fromStoredValue)
                    ?.toSet()
                    ?: emptySet(),
                dv5ToDv81Enabled = prefs.readOrNull(dv5ToDv81EnabledKey) ?: false,
                dv7ToDv81PreserveMappingEnabled = prefs.readOrNull(dv7ToDv81PreserveMappingEnabledKey) ?: false,
                dv7HandlingMode = when {
                    prefs.readOrNull(dv7HandlingModeKey) != null ->
                        Dv7HandlingMode.fromStoredString(prefs.readOrNull(dv7HandlingModeKey))
                    else -> Dv7HandlingMode.AUTO
                },
                dv7LibdoviModeOverride = (prefs.readOrNull(dv7LibdoviModeOverrideKey) ?: -1).coerceIn(-1, 4),
                stripHdr10PlusSei = prefs.readOrNull(stripHdr10PlusSeiKey) ?: false,
                mpvHi10pGnextSoftwareFallbackEnabled =
                    prefs.readOrNull(mpvHi10pGnextSoftwareFallbackEnabledKey) ?: false,
                mpvHardwareDecodeMode = parseMpvHardwareDecodeMode(prefs.readOrNull(mpvHardwareDecodeModeKey)),
                frameRateMatchingMode = resolveFrameRateMatchingMode(
                    storedMode = prefs.readOrNull(frameRateMatchingModeKey),
                    legacyEnabled = prefs.readOrNull(frameRateMatchingKey),
                    deviceDefault = { deviceFrameRateMatchingDefault },
                ),
                resolutionMatchingEnabled = prefs.readOrNull(resolutionMatchingEnabledKey) ?: false,
                adaptiveVideoMaxHeight = (prefs.readOrNull(adaptiveVideoMaxHeightKey) ?: 0).coerceAtLeast(0),
                streamAutoPlayMode = prefs.readOrNull(streamAutoPlayModeKey)?.let {
                    runCatching { StreamAutoPlayMode.valueOf(it) }.getOrDefault(StreamAutoPlayMode.BEST_MATCH)
                } ?: StreamAutoPlayMode.BEST_MATCH,
                streamRankingRules = prefs.readOrNull(streamRankingRulesKey)?.let { raw ->
                    runCatching { rankingRulesJson.decodeFromString<StreamRankingRules>(raw) }.getOrNull()
                } ?: StreamRankingRules(),
                streamAutoPlaySelectedAddons = prefs.readOrNull(streamAutoPlaySelectedAddonsKey) ?: emptySet(),
                streamAutoPlayRegex = prefs.readOrNull(streamAutoPlayRegexKey) ?: "",
                postPlayRecommendationsEnabled = prefs.readOrNull(postPlayRecommendationsEnabledKey) ?: true,
                postPlayMovieThresholdPercent = (prefs.readOrNull(postPlayMovieThresholdPercentKey)
                    ?: PlayerSettings.DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT).coerceIn(
                    PlayerSettings.MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
                    PlayerSettings.MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT
                ),
                streamAutoPlayNextEpisodeEnabled = prefs.readOrNull(streamAutoPlayNextEpisodeEnabledKey)
                    ?: PlayerSettings.DEFAULT_AUTO_PLAY_NEXT_EPISODE_ENABLED,
                streamAutoPlayNextEpisodeFallbackEnabled = prefs.readOrNull(streamAutoPlayNextEpisodeFallbackEnabledKey) ?: true,
                streamAutoPlayPreferBingeGroupForNextEpisode =
                    prefs.readOrNull(streamAutoPlayPreferBingeGroupForNextEpisodeKey) ?: true,
                streamAutoPlayReuseBingeGroup =
                    prefs.readOrNull(streamAutoPlayReuseBingeGroupKey) ?: false,
                streamAutoPlayTimeoutSeconds = PlayerSettings.applyLegacyTimeoutSentinelMigration(
                    prefs.readOrNull(streamAutoPlayTimeoutSecondsKey)
                ),
                preloadNextEpisodeSources = prefs.readOrNull(preloadNextEpisodeSourcesKey) ?: false,
                stillWatchingEnabled = prefs.readOrNull(stillWatchingEnabledKey)
                    ?: PlayerSettings.DEFAULT_STILL_WATCHING_ENABLED,
                stillWatchingEpisodeThreshold = prefs.readOrNull(stillWatchingEpisodeThresholdKey)
                    ?.coerceIn(
                        PlayerSettings.MIN_STILL_WATCHING_EPISODE_THRESHOLD,
                        PlayerSettings.MAX_STILL_WATCHING_EPISODE_THRESHOLD
                    )
                    ?: PlayerSettings.DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD,
                autoPlayCountdownSeconds = (prefs.readOrNull(autoPlayCountdownSecondsKey)
                    ?: PlayerSettings.DEFAULT_AUTO_PLAY_COUNTDOWN_SECONDS).coerceIn(
                    PlayerSettings.MIN_AUTO_PLAY_COUNTDOWN_SECONDS,
                    PlayerSettings.MAX_AUTO_PLAY_COUNTDOWN_SECONDS
                ),
                nextEpisodeThresholdMode = prefs.readOrNull(nextEpisodeThresholdModeKey)?.let {
                    runCatching { NextEpisodeThresholdMode.valueOf(it) }
                        .getOrDefault(PlayerSettings.DEFAULT_NEXT_EPISODE_THRESHOLD_MODE)
                } ?: PlayerSettings.DEFAULT_NEXT_EPISODE_THRESHOLD_MODE,
                nextEpisodeThresholdPercent = normalizeHalfStep(
                    value = prefs.readOrNull(nextEpisodeThresholdPercentKey) ?: 99f,
                    min = 97f,
                    max = 100f
                ),
                nextEpisodeThresholdMinutesBeforeEnd = normalizeHalfStep(
                    value = prefs.readOrNull(nextEpisodeThresholdMinutesBeforeEndKey) ?: 2f,
                    min = 0f,
                    max = 3.5f
                ),
                streamReuseLastLinkEnabled = prefs.readOrNull(streamReuseLastLinkEnabledKey) ?: false,
                bestMatchPreviewEnabled = prefs.readOrNull(bestMatchPreviewEnabledKey) ?: true,
                readyCheckEnabled = prefs.readOrNull(readyCheckEnabledKey) ?: true,
                streamAutoPlayStartEarly = prefs.readOrNull(streamAutoPlayStartEarlyKey) ?: true,
                streamAutoPlayNextSourceOnFailure = prefs.readOrNull(streamAutoPlayNextSourceOnFailureKey) ?: true,
                streamReuseLastLinkCacheHours = (prefs.readOrNull(streamReuseLastLinkCacheHoursKey) ?: 24).coerceIn(1, 168),
                externalPlayerForwardSubtitles = prefs.readOrNull(externalPlayerForwardSubtitlesKey) ?: false,
                externalPlayerSendSkipSegments = prefs.readOrNull(externalPlayerSendSkipSegmentsKey) ?: false,
                vodCacheEnabled = prefs.readOrNull(vodCacheEnabledKey) ?: PlayerSettings.DEFAULT_VOD_CACHE_ENABLED,
                vodCacheSizeMode = prefs.readOrNull(vodCacheSizeModeKey)?.let {
                    runCatching { VodCacheSizeMode.valueOf(it) }.getOrDefault(PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE)
                } ?: PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE,
                vodCacheSizeMb = (prefs.readOrNull(vodCacheSizeMbKey) ?: PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MB).coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB),
                useParallelConnections = prefs.readOrNull(useParallelConnectionsKey) ?: PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS,
                bufferEngineEnabled = prefs.readOrNull(bufferEngineEnabledKey) ?: false,
                parallelNetworkEnabled = prefs.readOrNull(parallelNetworkEnabledKey) ?: false,
                allowLargeTargetBuffer = prefs.readOrNull(allowLargeTargetBufferKey) ?: PlayerSettings.DEFAULT_ALLOW_LARGE_TARGET_BUFFER,
                bufferBudgetManaged = prefs.readOrNull(bufferBudgetManagedKey) ?: PlayerSettings.DEFAULT_BUFFER_BUDGET_MANAGED,
                parallelConnectionCount = run {
                    val isNativeMemory = isNativeMemoryActive(prefs)
                    val defaultConnectionCount = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                    val maxConnectionCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
                    (prefs.readOrNull(parallelConnectionCountKey) ?: defaultConnectionCount).coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxConnectionCount)
                },
                parallelChunkSizeKb = run {
                    val savedKb = prefs.readOrNull(parallelChunkSizeKbKey)
                    if (savedKb != null) {
                        savedKb.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB)
                    } else {
                        val savedMb = (prefs.readOrNull(parallelChunkSizeMbKey) ?: 16).coerceIn(8, 128)
                        savedMb * 1024
                    }
                },
                fetchPerformanceModeEnabled = (prefs.readOrNull(fetchPerformanceModeEnabledKey) ?: PlayerSettings.DEFAULT_FETCH_PERFORMANCE_MODE_ENABLED) &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O,
                subtitleStyle = run {
                    val resolvedPreferredLanguage = resolveSubtitlePreferredLanguage(
                        prefs.readOrNull(subtitlePreferredLanguageKey),
                        prefs.readOrNull(subtitleSecondaryLanguageKey)
                    )
                    SubtitleStyleSettings(
                        preferredLanguage = resolvedPreferredLanguage.languageCode,
                        isPreferredLanguageSystemDefault = resolvedPreferredLanguage.isSystemDefault,
                        secondaryPreferredLanguage = prefs.readOrNull(subtitleSecondaryLanguageKey)
                            ?.let(::normalizeSelectableLanguageCode)
                            ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED },
                        // On by default, as the settings class, desktop and the Auto mode assume (#771).
                        useForcedSubtitles = (prefs.readOrNull(subtitleUseForcedSubtitlesKey) ?: true) ||
                            prefs.readOrNull(subtitlePreferredLanguageKey)?.let(::normalizeSelectableLanguageCode) == SUBTITLE_LANGUAGE_FORCED ||
                            prefs.readOrNull(subtitleSecondaryLanguageKey)?.let(::normalizeSelectableLanguageCode) == SUBTITLE_LANGUAGE_FORCED,
                        mode = prefs.readOrNull(subtitleModeKey)
                            ?.let { runCatching { SubtitleMode.valueOf(it) }.getOrNull() }
                            ?: SubtitleMode.AUTO,
                        showOnlyPreferredLanguages = prefs.readOrNull(subtitleShowOnlyPreferredLanguagesKey) ?: false,
                        stripSdh = prefs.readOrNull(subtitleStripSdhKey) ?: false,
                        size = prefs.readOrNull(subtitleSizeKey) ?: 100,
                        verticalOffset = prefs.readOrNull(subtitleVerticalOffsetKey) ?: 5,
                        bold = prefs.readOrNull(subtitleBoldKey) ?: false,
                        // Unset follows the system until the app's own style was changed (#936).
                        useSystemCaptionStyle = prefs.readOrNull(subtitleUseSystemCaptionStyleKey)
                            ?: subtitleAppStyleKeys.none { it in prefs },
                        textColor = prefs.readOrNull(subtitleTextColorKey) ?: Color.White.toArgb(),
                        backgroundColor = prefs.readOrNull(subtitleBackgroundColorKey) ?: Color.Transparent.toArgb(),
                        outlineEnabled = prefs.readOrNull(subtitleOutlineEnabledKey) ?: true,
                        outlineColor = prefs.readOrNull(subtitleOutlineColorKey) ?: Color.Black.toArgb(),
                        hdrStyleEnabled = prefs.readOrNull(subtitleHdrStyleEnabledKey) ?: false,
                        hdrTextColor = prefs.readOrNull(subtitleHdrTextColorKey) ?: Color.White.toArgb(),
                        hdrBrightness = prefs.readOrNull(subtitleHdrBrightnessKey) ?: SubtitleStyleSettings.HDR_BRIGHTNESS_DEFAULT
                    )
                },
                bufferSettings = BufferSettings(
                    minBufferMs = prefs.readOrNull(minBufferMsKey) ?: BufferSettings.DEFAULT_MIN_BUFFER_MS,
                    maxBufferMs = prefs.readOrNull(maxBufferMsKey) ?: BufferSettings.DEFAULT_MAX_BUFFER_MS,
                    bufferForPlaybackMs = prefs.readOrNull(bufferForPlaybackMsKey) ?: BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                    bufferForPlaybackAfterRebufferMs = prefs.readOrNull(bufferForPlaybackAfterRebufferMsKey) ?: BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                    targetBufferSizeMb = prefs.readOrNull(targetBufferSizeMbKey)?.coerceAtLeast(0) ?: BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB,
                    backBufferDurationMs = prefs.readOrNull(backBufferDurationMsKey) ?: BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                )
            )
        } catch (e: ClassCastException) {
            Log.w("PlayerSettingsDataStore", "Corrupt preference value, using defaults", e)
            defaultPlayerSettings
        }

    val useLibass: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map { prefs ->
        prefs.readOrNull(useLibassKey) ?: true
    }

    val libassRenderType: Flow<LibassRenderType> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map { prefs ->
        prefs.readOrNull(libassRenderTypeKey)?.let {
            try { LibassRenderType.valueOf(it) } catch (e: Exception) { LibassRenderType.OVERLAY_OPEN_GL }
        } ?: LibassRenderType.OVERLAY_OPEN_GL
    }
    val lastPlaybackDiagnostics: Flow<LastPlaybackDiagnostics> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            val json = prefs[lastPlaybackDiagnosticsKey]
            if (json.isNullOrBlank()) LastPlaybackDiagnostics.EMPTY
            else LastPlaybackDiagnostics.fromJson(json)
        }
    }

    // Player preference setter

    suspend fun setPlayerPreference(preference: PlayerPreference) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[playerPreferenceKey] = preference.name
        }
    }

    suspend fun setInternalPlayerEngine(engine: InternalPlayerEngine) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[internalPlayerEngineKey] = engine.name
        }
    }

    suspend fun setAutoSwitchInternalPlayerOnError(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[autoSwitchInternalPlayerOnErrorKey] = enabled
        }
    }

    // Audio settings setters

    suspend fun setDecoderPriority(priority: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[decoderPriorityKey] = priority.coerceIn(0, 2)
        }
    }

    suspend fun setDownmixEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[downmixEnabledKey] = enabled
        }
    }

    suspend fun setAudioOutputChannels(channels: AudioOutputChannels) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[downmixEnabledKey] = true
            prefs[audioOutputChannelsKey] = channels.settingValue
        }
    }

    suspend fun setMaintainOriginalAudioOnDownmix(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[downmixEnabledKey] = true
            prefs[maintainOriginalAudioOnDownmixKey] = enabled
        }
    }

    suspend fun setTunnelingEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[tunnelingEnabledKey] = enabled
        }
    }

    suspend fun setForceOpticalPassthrough(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[forceOpticalPassthroughKey] = enabled
        }
    }

    suspend fun setSkipSilence(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[skipSilenceKey] = enabled
        }
    }

    suspend fun setAudioAmplificationDb(db: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[audioAmplificationDbKey] = db.coerceIn(
                AUDIO_AMPLIFICATION_DB_MIN,
                AUDIO_AMPLIFICATION_DB_MAX
            )
        }
    }

    suspend fun setCenterMixLevelDb(db: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[centerMixLevelDbKey] = db.coerceIn(
                CENTER_MIX_LEVEL_DB_MIN,
                CENTER_MIX_LEVEL_DB_MAX
            )
        }
    }

    suspend fun setPersistAudioAmplification(
        enabled: Boolean,
        dbToPersist: Int? = null,
        centerMixDbToPersist: Int? = null
    ) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[persistAudioAmplificationKey] = enabled
            if (enabled && dbToPersist != null) {
                prefs[audioAmplificationDbKey] = dbToPersist.coerceIn(
                    AUDIO_AMPLIFICATION_DB_MIN,
                    AUDIO_AMPLIFICATION_DB_MAX
                )
            }
            if (enabled && centerMixDbToPersist != null) {
                prefs[centerMixLevelDbKey] = centerMixDbToPersist.coerceIn(
                    CENTER_MIX_LEVEL_DB_MIN,
                    CENTER_MIX_LEVEL_DB_MAX
                )
            }
        }
    }

    suspend fun setRememberAudioDelayPerDevice(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[rememberAudioDelayPerDeviceKey] = enabled
        }
    }

    suspend fun setNightModeEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[nightModeEnabledKey] = enabled
        }
    }

    suspend fun setPreferredAudioLanguage(
        language: String,
        profileId: Int
    ) {
        migratedStore(profileId).edit { it[preferredAudioLanguageKey] = normalizeSelectableLanguageCode(language.ifBlank { AudioLanguageOption.DEVICE }) }
    }

    suspend fun setSecondaryPreferredAudioLanguage(language: String?) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val normalizedLanguage = language?.takeIf { it.isNotBlank() }?.let(::normalizeSecondaryAudioLanguageCode)
            if (normalizedLanguage != null) prefs[secondaryPreferredAudioLanguageKey] = normalizedLanguage
            else prefs.remove(secondaryPreferredAudioLanguageKey)
        }
    }

    suspend fun setPauseOverlayEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[pauseOverlayEnabledKey] = enabled
        }
    }

    suspend fun setOsdClockEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[osdClockEnabledKey] = enabled
        }
    }

    suspend fun setSeekThumbnailsEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[seekThumbnailsEnabledKey] = enabled
        }
    }

    suspend fun setSeekBackSeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[seekBackSecondsKey] = PlayerSettings.normalizeSeekSeconds(
                seconds,
                PlayerSettings.SEEK_BACK_SECONDS_VALUES,
                PlayerSettings.DEFAULT_SEEK_BACK_SECONDS
            )
        }
    }

    suspend fun setSeekForwardSeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[seekForwardSecondsKey] = PlayerSettings.normalizeSeekSeconds(
                seconds,
                PlayerSettings.SEEK_FORWARD_SECONDS_VALUES,
                PlayerSettings.DEFAULT_SEEK_FORWARD_SECONDS
            )
        }
    }

    suspend fun setSeekFeedbackLingerMs(ms: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[seekFeedbackLingerMsKey] = PlayerSettings.normalizeSeekSeconds(
                ms,
                PlayerSettings.SEEK_FEEDBACK_LINGER_MS_VALUES,
                PlayerSettings.DEFAULT_SEEK_FEEDBACK_LINGER_MS
            )
        }
    }

    suspend fun setPauseOverlayDelaySeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[pauseOverlayDelaySecondsKey] = PlayerSettings.normalizeSeekSeconds(
                seconds,
                PlayerSettings.PAUSE_OVERLAY_DELAY_SECONDS_VALUES,
                PlayerSettings.DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS
            )
        }
    }

    suspend fun setShowTimeRemaining(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[showTimeRemainingKey] = enabled
        }
    }

    suspend fun setControlsAutoHideSeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[controlsAutoHideSecondsKey] = PlayerSettings.normalizeSeekSeconds(
                seconds,
                PlayerSettings.CONTROLS_AUTO_HIDE_SECONDS_VALUES,
                PlayerSettings.DEFAULT_CONTROLS_AUTO_HIDE_SECONDS
            )
        }
    }

    suspend fun setSkipIntroEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[skipIntroEnabledKey] = enabled
        }
    }

    suspend fun setParentalGuideEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[parentalGuideEnabledKey] = enabled
        }
    }

    suspend fun setAutoSkipSegmentTypeEnabled(segmentType: AutoSkipSegmentType, enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val current = prefs[autoSkipSegmentTypesKey]
                ?.mapNotNull(AutoSkipSegmentType::fromStoredValue)
                ?.toSet()
                ?: emptySet()
            val updated = if (enabled) current + segmentType else current - segmentType
            prefs[autoSkipSegmentTypesKey] = updated.map { it.storedValue }.toSet()
        }
    }

    suspend fun setLoadingOverlayEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[loadingOverlayEnabledKey] = enabled
        }
    }

    suspend fun setShowPlayerLoadingStatus(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[showPlayerLoadingStatusKey] = enabled
        }
    }

    suspend fun setFrameRateMatchingMode(mode: FrameRateMatchingMode) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[frameRateMatchingModeKey] = mode.name
            prefs[frameRateMatchingKey] = mode != FrameRateMatchingMode.OFF
        }
    }

    suspend fun setResolutionMatchingEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[resolutionMatchingEnabledKey] = enabled
        }
    }

    suspend fun setAdaptiveVideoMaxHeight(height: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[adaptiveVideoMaxHeightKey] = height.coerceAtLeast(0)
        }
    }

    suspend fun setStreamAutoPlayMode(mode: StreamAutoPlayMode) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayModeKey] = mode.name
        }
    }

    suspend fun setStreamRankingRules(rules: StreamRankingRules) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamRankingRulesKey] = rankingRulesJson.encodeToString(StreamRankingRules.serializer(), rules)
        }
    }

    suspend fun setStreamAutoPlaySelectedAddons(addons: Set<String>) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlaySelectedAddonsKey] = addons
        }
    }

    suspend fun setStreamAutoPlayRegex(regex: String) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayRegexKey] = regex.trim()
        }
    }

    suspend fun setPostPlayRecommendationsEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[postPlayRecommendationsEnabledKey] = enabled
        }
    }

    suspend fun setPostPlayMovieThresholdPercent(percent: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[postPlayMovieThresholdPercentKey] = percent.coerceIn(
                PlayerSettings.MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
                PlayerSettings.MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT
            )
        }
    }

    suspend fun setStreamAutoPlayNextEpisodeEnabled(
        enabled: Boolean,
        profileId: Int
    ) {
        migratedStore(profileId).edit { prefs ->
            prefs[streamAutoPlayNextEpisodeEnabledKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayNextEpisodeFallbackEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayNextEpisodeFallbackEnabledKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayPreferBingeGroupForNextEpisode(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayPreferBingeGroupForNextEpisodeKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayReuseBingeGroup(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayReuseBingeGroupKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayTimeoutSeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayTimeoutSecondsKey] = PlayerSettings.applyLegacyTimeoutSentinelMigration(seconds)
        }
    }

    suspend fun setPreloadNextEpisodeSources(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[preloadNextEpisodeSourcesKey] = enabled
        }
    }

    suspend fun setStillWatchingEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[stillWatchingEnabledKey] = enabled
        }
    }

    suspend fun setStillWatchingEpisodeThreshold(threshold: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[stillWatchingEpisodeThresholdKey] = threshold.coerceIn(
                PlayerSettings.MIN_STILL_WATCHING_EPISODE_THRESHOLD,
                PlayerSettings.MAX_STILL_WATCHING_EPISODE_THRESHOLD
            )
        }
    }

    suspend fun setAutoPlayCountdownSeconds(seconds: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[autoPlayCountdownSecondsKey] = seconds.coerceIn(
                PlayerSettings.MIN_AUTO_PLAY_COUNTDOWN_SECONDS,
                PlayerSettings.MAX_AUTO_PLAY_COUNTDOWN_SECONDS
            )
        }
    }

    suspend fun setNextEpisodeThresholdMode(mode: NextEpisodeThresholdMode) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[nextEpisodeThresholdModeKey] = mode.name
        }
    }

    suspend fun setNextEpisodeThresholdPercent(percent: Float) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[nextEpisodeThresholdPercentKey] = normalizeHalfStep(
                value = percent,
                min = 97f,
                max = 100f
            )
        }
    }

    suspend fun setNextEpisodeThresholdMinutesBeforeEnd(minutes: Float) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[nextEpisodeThresholdMinutesBeforeEndKey] = normalizeHalfStep(
                value = minutes,
                min = 0f,
                max = 3.5f
            )
        }
    }

    private fun normalizeHalfStep(value: Float, min: Float, max: Float): Float {
        return (value.coerceIn(min, max) * 2f).roundToInt() / 2f
    }

    suspend fun setStreamReuseLastLinkEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamReuseLastLinkEnabledKey] = enabled
        }
    }

    suspend fun setBestMatchPreviewEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[bestMatchPreviewEnabledKey] = enabled
        }
    }

    suspend fun setReadyCheckEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[readyCheckEnabledKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayStartEarly(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayStartEarlyKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayNextSourceOnFailure(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamAutoPlayNextSourceOnFailureKey] = enabled
        }
    }

    suspend fun setStreamReuseLastLinkCacheHours(hours: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[streamReuseLastLinkCacheHoursKey] = hours.coerceIn(1, 168)
        }
    }

    suspend fun setExternalPlayerForwardSubtitles(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[externalPlayerForwardSubtitlesKey] = enabled
        }
    }

    suspend fun setExternalPlayerSendSkipSegments(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[externalPlayerSendSkipSegmentsKey] = enabled
        }
    }

    private fun parseMpvHardwareDecodeMode(value: String?): MpvHardwareDecodeMode {
        return when (value) { "HARDWARE_COPY" -> MpvHardwareDecodeMode.HARDWARE_COPY; "HARDWARE_DIRECT" -> MpvHardwareDecodeMode.HARDWARE_DIRECT; "DISABLED" -> MpvHardwareDecodeMode.DISABLED; "LEGACY_DIRECT_COPY" -> MpvHardwareDecodeMode.LEGACY_DIRECT_COPY; else -> MpvHardwareDecodeMode.AUTO_SAFE }
    }

    private fun normalizeSelectableLanguageCode(language: String): String {
        val code = language.trim().lowercase()
        return when (code) {
            "pt-br", "pt_br", "br", "pob" -> "pt-br"
            "pt-pt", "pt_pt", "por" -> "pt"
            "forced", "force", "forc" -> SUBTITLE_LANGUAGE_FORCED
            "iw", "heb", "hbo" -> "he"
            "zh-cn", "zh_cn" -> "zh-CN"
            "zh-tw", "zh_tw" -> "zh-TW"
            "en-au", "en_au" -> "en-AU"
            "en-ca", "en_ca" -> "en-CA"
            "en-gb", "en_gb" -> "en-GB"
            else -> code
        }
    }

    private fun normalizeSecondaryAudioLanguageCode(language: String): String? {
        val normalized = normalizeSelectableLanguageCode(language)
        return when (normalized) {
            AudioLanguageOption.DEFAULT,
            AudioLanguageOption.DEVICE,
            SUBTITLE_LANGUAGE_FORCED -> null
            else -> normalized
        }
    }

    private data class ResolvedSubtitlePreferredLanguage(
        val languageCode: String,
        val isSystemDefault: Boolean
    )

    private fun resolveDeviceSubtitleLanguage(): String {
        val locale = android.content.res.Resources.getSystem().configuration.locales[0]

        val rawLanguage = locale?.language.orEmpty()
        val legacyMapped = when (rawLanguage) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> rawLanguage
        }
        val country = locale?.country.orEmpty()

        if (country.isNotBlank()) {
            val regionSpecific = normalizeSelectableLanguageCode("$legacyMapped-$country")
            if (AVAILABLE_SUBTITLE_LANGUAGES.any { it.code == regionSpecific }) {
                return regionSpecific
            }
        }

        val candidate = normalizeSelectableLanguageCode(legacyMapped)
        val isSupported = candidate.isNotBlank() && AVAILABLE_SUBTITLE_LANGUAGES.any { it.code == candidate }
        return if (isSupported) candidate else "en"
    }

    private fun resolveSubtitlePreferredLanguage(
        preferredLanguage: String?,
        secondaryLanguage: String?
    ): ResolvedSubtitlePreferredLanguage {
        val preferred = preferredLanguage?.let(::normalizeSelectableLanguageCode)
        if (preferred == null || preferred == SubtitleLanguageOption.DEVICE) {
            return ResolvedSubtitlePreferredLanguage(resolveDeviceSubtitleLanguage(), isSystemDefault = true)
        }
        if (preferred != SUBTITLE_LANGUAGE_FORCED) {
            return ResolvedSubtitlePreferredLanguage(preferred, isSystemDefault = false)
        }

        val migratedFromForced = secondaryLanguage
            ?.let(::normalizeSelectableLanguageCode)
            ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED || it == "none" }
        return if (migratedFromForced != null) {
            ResolvedSubtitlePreferredLanguage(migratedFromForced, isSystemDefault = false)
        } else {
            ResolvedSubtitlePreferredLanguage(resolveDeviceSubtitleLanguage(), isSystemDefault = true)
        }
    }

    suspend fun setMpvHardwareDecodeMode(mode: MpvHardwareDecodeMode) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[mpvHardwareDecodeModeKey] = mode.name
        }
    }

    suspend fun setMpvHi10pGnextSoftwareFallbackEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[mpvHi10pGnextSoftwareFallbackEnabledKey] = enabled
        }
    }

    /**
     * Set whether to use libass for ASS/SSA subtitle rendering
     */
    suspend fun setUseLibass(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[useLibassKey] = enabled
        }
    }

    /**
     * Set the libass render type
     */
    suspend fun setLibassRenderType(renderType: LibassRenderType) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[libassRenderTypeKey] = renderType.name
        }
    }

    // Dolby Vision setters (libdovi conversion)
    suspend fun setDv5ToDv81Enabled(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[dv5ToDv81EnabledKey] = enabled } }
    suspend fun setDv7ToDv81PreserveMappingEnabled(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[dv7ToDv81PreserveMappingEnabledKey] = enabled } }
    suspend fun setDv7HandlingMode(mode: Dv7HandlingMode) { store(profileManager.currentProfileId()).edit { it[dv7HandlingModeKey] = mode.name } }
    suspend fun setDv7LibdoviModeOverride(mode: Int) { store(profileManager.currentProfileId()).edit { it[dv7LibdoviModeOverrideKey] = mode.coerceIn(-1, 4) } }
    suspend fun setStripHdr10PlusSei(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[stripHdr10PlusSeiKey] = enabled } }

    // Subtitle styles
    suspend fun setSubtitlePreferredLanguage(
        language: String,
        profileId: Int
    ) { migratedStore(profileId).edit { it[subtitlePreferredLanguageKey] = normalizeSelectableLanguageCode(language.ifBlank { SubtitleLanguageOption.DEVICE }) } }
    suspend fun setSubtitleSecondaryLanguage(language: String?) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val normalizedLanguage = language?.takeIf { it.isNotBlank() }?.let(::normalizeSelectableLanguageCode)
            if (normalizedLanguage != null) prefs[subtitleSecondaryLanguageKey] = normalizedLanguage
            else prefs.remove(subtitleSecondaryLanguageKey)
        }
    }
    suspend fun setSubtitleSize(size: Int) { store(profileManager.currentProfileId()).edit { it[subtitleSizeKey] = size.coerceIn(50, 200) } }
    suspend fun setSubtitleVerticalOffset(offset: Int) { store(profileManager.currentProfileId()).edit { it[subtitleVerticalOffsetKey] = offset.coerceIn(-20, 50) } }
    suspend fun setSubtitleBold(bold: Boolean) { store(profileManager.currentProfileId()).edit { it[subtitleBoldKey] = bold } }
    suspend fun setSubtitleTextColor(color: Int) { store(profileManager.currentProfileId()).edit { it[subtitleTextColorKey] = color } }
    suspend fun setSubtitleBackgroundColor(color: Int) { store(profileManager.currentProfileId()).edit { it[subtitleBackgroundColorKey] = color } }
    suspend fun setSubtitleOutlineEnabled(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[subtitleOutlineEnabledKey] = enabled } }
    suspend fun setSubtitleUseSystemCaptionStyle(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[subtitleUseSystemCaptionStyleKey] = enabled }
    }
    suspend fun setSubtitleOutlineColor(color: Int) { store(profileManager.currentProfileId()).edit { it[subtitleOutlineColorKey] = color } }
    suspend fun setSubtitleHdrStyleEnabled(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[subtitleHdrStyleEnabledKey] = enabled } }
    suspend fun setSubtitleHdrTextColor(color: Int) { store(profileManager.currentProfileId()).edit { it[subtitleHdrTextColorKey] = color } }
    suspend fun setSubtitleHdrBrightness(brightness: Int) {
        store(profileManager.currentProfileId()).edit {
            it[subtitleHdrBrightnessKey] = brightness.coerceIn(
                SubtitleStyleSettings.HDR_BRIGHTNESS_MIN,
                SubtitleStyleSettings.HDR_BRIGHTNESS_MAX
            )
        }
    }

    suspend fun setSubtitleMode(mode: SubtitleMode) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[subtitleModeKey] = mode.name
        }
    }

    suspend fun setUseForcedSubtitles(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[subtitleUseForcedSubtitlesKey] = enabled
        }
    }

    suspend fun setSubtitleShowOnlyPreferredLanguages(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[subtitleShowOnlyPreferredLanguagesKey] = enabled
        }
    }

    suspend fun setSubtitleStripSdh(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[subtitleStripSdhKey] = enabled
        }
    }

    // Buffer settings functions

    suspend fun setBufferMinBufferMs(ms: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 1_200_000 else 120_000
            val newMin = ms.coerceIn(5_000, maxLimit)
            prefs[minBufferMsKey] = newMin
            val currentMax = prefs[maxBufferMsKey] ?: BufferSettings.DEFAULT_MAX_BUFFER_MS
            if (currentMax < newMin) prefs[maxBufferMsKey] = newMin
        }
    }
    suspend fun setBufferMaxBufferMs(ms: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 1_200_000 else 120_000
            val currentMin = prefs[minBufferMsKey] ?: BufferSettings.DEFAULT_MIN_BUFFER_MS
            prefs[maxBufferMsKey] = ms.coerceIn(currentMin, maxLimit)
        }
    }
    suspend fun setBufferForPlaybackMs(ms: Int) { store(profileManager.currentProfileId()).edit { it[bufferForPlaybackMsKey] = ms.coerceIn(1_000, BufferSettings.MAX_BUFFER_FOR_PLAYBACK_MS) } }
    suspend fun setBufferForPlaybackAfterRebufferMs(ms: Int) { store(profileManager.currentProfileId()).edit { it[bufferForPlaybackAfterRebufferMsKey] = ms.coerceIn(1_000, BufferSettings.MAX_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS) } }
    suspend fun setBufferTargetSizeMb(mb: Int) { store(profileManager.currentProfileId()).edit { it[targetBufferSizeMbKey] = mb.coerceAtLeast(0) } }
    suspend fun setBufferBackBufferDurationMs(ms: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 240_000 else 120_000
            prefs[backBufferDurationMsKey] = ms.coerceIn(0, maxLimit)
        }
    }

    suspend fun resetBufferSettingsToDefaults() {
        store(profileManager.currentProfileId()).edit { prefs ->
            // Native exo installs its own buffer profile when it is turned on, so resetting to the
            // exo custom values here would leave the mode running on settings it never chose.
            val nativeEnabled = prefs[fetchPerformanceModeEnabledKey] ?: false
            prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
            prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
            prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
            prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            if (nativeEnabled) {
                val safeLimitMb = FetchExoPlayerPerformanceHelper.getSafeBufferLimitMb(context)
                prefs[targetBufferSizeMbKey] =
                    FetchExoPlayerPerformanceHelper.DEFAULT_FETCH_TARGET_BUFFER_MB
                        .coerceAtMost(safeLimitMb)
                prefs[backBufferDurationMsKey] =
                    FetchExoPlayerPerformanceHelper.DEFAULT_FETCH_BACK_BUFFER_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = false
            } else {
                prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = PlayerSettings.DEFAULT_BUFFER_BUDGET_MANAGED
            }
            // Only the rows above the button, as its confirmation says: the Disk Cache rows sit
            // below it and keep their values.
        }
    }

    /**
     * Puts [group]'s rows back to what a new profile gets, by forgetting the stored values: each
     * read falls back to its default, the device-dependent ones (refresh-rate matching) included.
     */
    suspend fun resetToDefaults(group: PlayerSettingsGroup) {
        val keys: List<Preferences.Key<*>> = when (group) {
            PlayerSettingsGroup.PLAYER_INTERFACE -> listOf(
                loadingOverlayEnabledKey, showPlayerLoadingStatusKey, pauseOverlayEnabledKey, osdClockEnabledKey,
                seekThumbnailsEnabledKey, seekBackSecondsKey, seekForwardSecondsKey, seekFeedbackLingerMsKey,
                pauseOverlayDelaySecondsKey, controlsAutoHideSecondsKey
            )
            PlayerSettingsGroup.SKIP_SEGMENTS -> listOf(skipIntroEnabledKey, parentalGuideEnabledKey, autoSkipSegmentTypesKey)
            PlayerSettingsGroup.AUDIO -> listOf(
                preferredAudioLanguageKey, secondaryPreferredAudioLanguageKey, decoderPriorityKey, downmixEnabledKey,
                audioOutputChannelsKey, maintainOriginalAudioOnDownmixKey, downmixNormalizationEnabledLegacyKey,
                tunnelingEnabledKey, forceOpticalPassthroughKey, skipSilenceKey, rememberAudioDelayPerDeviceKey,
                nightModeEnabledKey
            )
            PlayerSettingsGroup.SUBTITLES -> listOf(
                subtitleModeKey, subtitlePreferredLanguageKey, subtitleSecondaryLanguageKey, subtitleUseForcedSubtitlesKey,
                subtitleShowOnlyPreferredLanguagesKey, subtitleStripSdhKey, subtitleSizeKey, subtitleVerticalOffsetKey,
                subtitleBoldKey, subtitleTextColorKey, subtitleBackgroundColorKey, subtitleOutlineEnabledKey,
                subtitleUseSystemCaptionStyleKey, subtitleOutlineColorKey, subtitleHdrStyleEnabledKey,
                subtitleHdrTextColorKey, subtitleHdrBrightnessKey, useLibassKey, libassRenderTypeKey
            )
            PlayerSettingsGroup.VIDEO -> listOf(
                frameRateMatchingKey, frameRateMatchingModeKey, resolutionMatchingEnabledKey, dv5ToDv81EnabledKey,
                dv7ToDv81PreserveMappingEnabledKey, dv7HandlingModeKey, legacyMapDv7ToHevcKey, stripHdr10PlusSeiKey,
                mpvHardwareDecodeModeKey, mpvHi10pGnextSoftwareFallbackEnabledKey
            )
            PlayerSettingsGroup.UP_NEXT -> listOf(
                postPlayRecommendationsEnabledKey, postPlayMovieThresholdPercentKey, streamAutoPlayNextEpisodeEnabledKey,
                streamAutoPlayNextEpisodeFallbackEnabledKey, streamAutoPlayPreferBingeGroupForNextEpisodeKey,
                streamAutoPlayReuseBingeGroupKey, stillWatchingEnabledKey, stillWatchingEpisodeThresholdKey,
                autoPlayCountdownSecondsKey, nextEpisodeThresholdModeKey, nextEpisodeThresholdPercentKey,
                nextEpisodeThresholdMinutesBeforeEndKey, nextEpisodeThresholdPercentLegacyKey,
                nextEpisodeThresholdMinutesBeforeEndLegacyKey
            )
            PlayerSettingsGroup.STREAM_SELECTION -> listOf(
                streamAutoPlayModeKey, streamRankingRulesKey, streamAutoPlaySelectedAddonsKey, streamAutoPlayRegexKey,
                streamAutoPlayTimeoutSecondsKey, preloadNextEpisodeSourcesKey, streamReuseLastLinkEnabledKey,
                streamReuseLastLinkCacheHoursKey, bestMatchPreviewEnabledKey, readyCheckEnabledKey,
                streamAutoPlayStartEarlyKey, streamAutoPlayNextSourceOnFailureKey
            )
        }
        migratedStore(profileManager.currentProfileId()).edit { prefs -> keys.forEach { prefs.remove(it) } }
    }

    suspend fun resetNetworkSettingsToDefaults() {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[useParallelConnectionsKey] = PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS
            prefs.remove(parallelConnectionCountKey)
            prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
            prefs.remove(parallelChunkSizeMbKey)
        }
    }

    suspend fun setVodCacheEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[vodCacheEnabledKey] = enabled
            if (enabled) prefs[backBufferDurationMsKey] = 0
        }
    }
    suspend fun setVodCacheSizeMode(mode: VodCacheSizeMode) { store(profileManager.currentProfileId()).edit { it[vodCacheSizeModeKey] = mode.name } }
    suspend fun setVodCacheSizeMb(mb: Int) { store(profileManager.currentProfileId()).edit { it[vodCacheSizeMbKey] = mb.coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB) } }
    suspend fun setUseParallelConnections(enabled: Boolean) { store(profileManager.currentProfileId()).edit { it[useParallelConnectionsKey] = enabled } }
    suspend fun setBufferEngineEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[bufferEngineEnabledKey] = enabled }
    }

    suspend fun setParallelNetworkEnabled(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[parallelNetworkEnabledKey] = enabled }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun setAllowLargeTargetBuffer(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[allowLargeTargetBufferKey] = enabled
            if (!enabled) {
                val isNativeMemory = isNativeMemoryActive(prefs)
                val safeLimitMb = if (isNativeMemory) {
                    FetchExoPlayerPerformanceHelper.getSafeBufferLimitMb(context)
                } else {
                    val parallelNetworkEnabled = prefs[parallelNetworkEnabledKey] ?: false
                    val useParallelConnections = prefs[useParallelConnectionsKey] ?: false
                    val connectionCount = prefs[parallelConnectionCountKey] ?: 2
                    val chunkSizeKb = prefs[parallelChunkSizeKbKey] ?: ((prefs[parallelChunkSizeMbKey] ?: 16) * 1024)
                    val chunkSizeMb = Math.ceil(chunkSizeKb / 1024.0).toInt()
                    val parallelOverheadMb = if (parallelNetworkEnabled && useParallelConnections) {
                        MemoryBudget.parallelOverheadMb(connectionCount, chunkSizeMb)
                    } else {
                        0
                    }
                    MemoryBudget.maxBufferMb(parallelOverheadMb)
                }
                val currentSize = prefs[targetBufferSizeMbKey] ?: BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                if (currentSize > safeLimitMb) {
                    prefs[targetBufferSizeMbKey] = safeLimitMb
                }
            }
        }
    }
    suspend fun setBufferBudgetManaged(enabled: Boolean) {
        store(profileManager.currentProfileId()).edit { it[bufferBudgetManagedKey] = enabled }
    }
    suspend fun setLastPlaybackDiagnostics(diagnostics: LastPlaybackDiagnostics) {
        store(profileManager.currentProfileId()).edit { it[lastPlaybackDiagnosticsKey] = diagnostics.toJson() }
    }
    suspend fun setParallelConnectionCount(count: Int) {
        store(profileManager.currentProfileId()).edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
            prefs[parallelConnectionCountKey] = count.coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxCount)
        }
    }
    suspend fun setParallelChunkSizeKb(kb: Int) { store(profileManager.currentProfileId()).edit { prefs -> prefs[parallelChunkSizeKbKey] = kb.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB); prefs.remove(parallelChunkSizeMbKey) } }

    suspend fun updateMemorySettings(
        targetBufferSizeMb: Int? = null,
        useParallelConnections: Boolean? = null,
        parallelConnectionCount: Int? = null,
        parallelChunkSizeKb: Int? = null
    ) {
        store(profileManager.currentProfileId()).edit { prefs ->
            targetBufferSizeMb?.let { prefs[targetBufferSizeMbKey] = it.coerceAtLeast(0) }
            useParallelConnections?.let { prefs[useParallelConnectionsKey] = it }
            parallelConnectionCount?.let {
                val isNativeMemory = isNativeMemoryActive(prefs)
                val maxCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
                prefs[parallelConnectionCountKey] = it.coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxCount)
            }
            parallelChunkSizeKb?.let {
                prefs[parallelChunkSizeKbKey] = it.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB)
                prefs.remove(parallelChunkSizeMbKey)
            }
        }
    }

    // Fetch ExoPlayer Performance Mode

    val fetchPerformanceModeEnabled: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            (prefs[fetchPerformanceModeEnabledKey] ?: PlayerSettings.DEFAULT_FETCH_PERFORMANCE_MODE_ENABLED) &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        }
    }

    suspend fun setFetchPerformanceModeEnabled(enabled: Boolean) {
        val actualEnabled = enabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        store(profileManager.currentProfileId()).edit { prefs ->
            prefs[fetchPerformanceModeEnabledKey] = actualEnabled
            if (actualEnabled) {
                val safeLimitMb = FetchExoPlayerPerformanceHelper.getSafeBufferLimitMb(context)
                prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                // The tier limit is the ceiling, not the value to start at, so seed the native
                // default and let it be clamped on devices whose tier sits below it.
                prefs[targetBufferSizeMbKey] =
                    FetchExoPlayerPerformanceHelper.DEFAULT_FETCH_TARGET_BUFFER_MB
                        .coerceAtMost(safeLimitMb)
                prefs[backBufferDurationMsKey] =
                    FetchExoPlayerPerformanceHelper.DEFAULT_FETCH_BACK_BUFFER_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = false
                prefs[useParallelConnectionsKey] = PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS
                prefs[parallelConnectionCountKey] = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
                prefs.remove(parallelChunkSizeMbKey)
            } else {
                prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[useParallelConnectionsKey] = false
                prefs[parallelConnectionCountKey] = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
                prefs.remove(parallelChunkSizeMbKey)
                // The declared default, as Reset does (#952): Target Buffer Size drives the buffer.
                prefs[bufferBudgetManagedKey] = PlayerSettings.DEFAULT_BUFFER_BUDGET_MANAGED
            }
        }
    }

    private fun isNativeMemoryActive(prefs: androidx.datastore.preferences.core.Preferences): Boolean {
        val isEnabled = prefs[fetchPerformanceModeEnabledKey] ?: PlayerSettings.DEFAULT_FETCH_PERFORMANCE_MODE_ENABLED
        return isEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
    }
}

/** Stored once by "Retain back buffer from keyframe", which nothing applied (#780); read by an old migration. */
private const val REMOVED_RETAIN_BACK_BUFFER_KEY = "retain_back_buffer_from_keyframe"

internal const val MIGRATION_LEGACY_PLAYER_KEYS_FOLDED_DONE = "migration_legacy_player_keys_folded_done"
