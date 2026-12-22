package com.fetch.tv.core.player

import com.fetch.tv.core.sync.TvSyncDefaults
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * How text subtitles look, as a profile's synced `player_settings` carry the Android TV's
 * subtitle style (its `SubtitleStyleSettings`): size and position in percent, colours as ARGB
 * ints, and the HDR override that dims them on HDR video.
 */
data class SyncedSubtitleStyle(
    /** `subtitle_size`: 50 to 200 percent of the player's own size. */
    val size: Int = TvSyncDefaults.PlayerSettings.SUBTITLE_SIZE,
    /** `subtitle_bold`. */
    val bold: Boolean = TvSyncDefaults.PlayerSettings.SUBTITLE_BOLD,
    /** `subtitle_outline_enabled`: an outline round the letters. */
    val outline: Boolean = TvSyncDefaults.PlayerSettings.SUBTITLE_OUTLINE_ENABLED,
    /** `subtitle_vertical_offset`: -20 (lowest) to 50 (highest). */
    val verticalOffset: Int = TvSyncDefaults.PlayerSettings.SUBTITLE_VERTICAL_OFFSET,
    /** `subtitle_strip_sdh`: hearing-impaired text ([MUSIC], speaker names) is left out. */
    val stripSdh: Boolean = TvSyncDefaults.PlayerSettings.SUBTITLE_STRIP_SDH,
    /** `subtitle_text_color`, ARGB. */
    val textColor: Int = WHITE,
    /** `subtitle_background_color`, ARGB: a box behind the text when not transparent. */
    val backgroundColor: Int = TRANSPARENT,
    /** `subtitle_outline_color`, ARGB. */
    val outlineColor: Int = BLACK,
    /** `subtitle_hdr_style_enabled`: on HDR video, [hdrTextColor] at [hdrBrightness]. */
    val hdrStyle: Boolean = TvSyncDefaults.PlayerSettings.SUBTITLE_HDR_STYLE_ENABLED,
    /** `subtitle_hdr_text_color`, ARGB. */
    val hdrTextColor: Int = WHITE,
    /** `subtitle_hdr_brightness`: 0 to 100, mapped onto 30 % to 100 % of full brightness. */
    val hdrBrightness: Int = TvSyncDefaults.PlayerSettings.SUBTITLE_HDR_BRIGHTNESS,
) {
    /**
     * The style to draw with, as the Android TV's `forVideo`: on HDR video with the HDR style on,
     * the HDR text colour replaces the text colour and every colour is dimmed by the brightness.
     */
    fun forVideo(isHdr: Boolean): SyncedSubtitleStyle {
        if (!isHdr || !hdrStyle) return this
        val factor = (0.7f * hdrBrightness.coerceIn(0, 100) + 30f) / 100f
        return copy(
            textColor = dim(hdrTextColor, factor),
            backgroundColor = dim(backgroundColor, factor),
            outlineColor = dim(outlineColor, factor),
        )
    }

    /**
     * mpv's properties for this style, as the Android TV's mpv sets them (FetchMpvSurfaceView's
     * `applySubtitleStyle`): [assSelected] gives an ASS track the thicker outline it needs.
     */
    fun mpvProperties(assSelected: Boolean = false): List<Pair<String, String>> {
        val offset = verticalOffset.coerceIn(MIN_VERTICAL_OFFSET, MAX_VERTICAL_OFFSET)
        val normalized = (offset - MIN_VERTICAL_OFFSET).toDouble() / (MAX_VERTICAL_OFFSET - MIN_VERTICAL_OFFSET)
        val subPos = MPV_SUB_POS_AT_BOTTOM - normalized * (MPV_SUB_POS_AT_BOTTOM - MPV_SUB_POS_AT_TOP)
        val marginY = (MPV_SUB_MARGIN_Y_MIN + normalized * (MPV_SUB_MARGIN_Y_MAX - MPV_SUB_MARGIN_Y_MIN)).toInt()
        val outlineSize = when {
            !outline -> 0.0
            assSelected -> 2.0
            else -> 1.0
        }
        val boxed = ((backgroundColor ushr 24) and 0xFF) > 0
        return listOf(
            "sub-scale" to decimal((size / 100.0).coerceIn(0.5, 3.0)),
            "sub-bold" to if (bold) "yes" else "no",
            "sub-outline-size" to decimal(outlineSize),
            "sub-pos" to decimal(subPos),
            "sub-margin-y" to marginY.toString(),
            // In background-box mode the shadow offset is the box's padding.
            "sub-shadow-offset" to if (boxed) "5" else "0",
            "sub-border-style" to if (boxed) "background-box" else "outline-and-shadow",
            "sub-color" to mpvColor(textColor),
            "sub-back-color" to mpvColor(backgroundColor),
            "sub-outline-color" to mpvColor(outlineColor),
            "sub-filter-sdh" to if (stripSdh) "yes" else "no",
            "sub-filter-sdh-harder" to if (stripSdh) "yes" else "no",
        )
    }

    companion object {
        const val WHITE: Int = -0x1 // 0xFFFFFFFF
        const val BLACK: Int = -0x1000000 // 0xFF000000
        const val TRANSPARENT: Int = 0
        const val MIN_SIZE = 50
        const val MAX_SIZE = 200
        const val MIN_VERTICAL_OFFSET = -20
        const val MAX_VERTICAL_OFFSET = 50

        private const val MPV_SUB_POS_AT_BOTTOM = 103.4
        private const val MPV_SUB_POS_AT_TOP = 72.4
        private const val MPV_SUB_MARGIN_Y_MIN = 0
        private const val MPV_SUB_MARGIN_Y_MAX = 60

        /** mpv's `#AARRGGBB`. */
        fun mpvColor(argb: Int): String = "#" + (argb.toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')

        private fun dim(color: Int, factor: Float): Int {
            val alpha = (color ushr 24) and 0xFF
            val red = (((color shr 16) and 0xFF) * factor).toInt()
            val green = (((color shr 8) and 0xFF) * factor).toInt()
            val blue = ((color and 0xFF) * factor).toInt()
            return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }

        /** Two decimals at most, with a dot whatever the locale. */
        private fun decimal(value: Double): String {
            val hundredths = (value * 100).roundToLong()
            val whole = abs(hundredths) / 100
            val fraction = (abs(hundredths) % 100).toString().padStart(2, '0').trimEnd('0')
            val sign = if (hundredths < 0) "-" else ""
            return sign + whole + if (fraction.isEmpty()) "" else ".$fraction"
        }
    }
}

/**
 * The player's display settings as a profile's synced `player_settings` carry them, read with the
 * Android TV's defaults and limits (PlayerSettingsDataStore): what the player shows over the video
 * and how, for the clients that follow the Android TV's player (the Apple TV).
 */
data class PlayerDisplaySettings(
    /** `seek_thumbnails_enabled`: a frame of the video over the scrub point. */
    val seekThumbnails: Boolean = TvSyncDefaults.PlayerSettings.SEEK_THUMBNAILS_ENABLED,
    /** `osd_clock_enabled`: the time of day and when the video ends, while the controls show. */
    val clock: Boolean = TvSyncDefaults.PlayerSettings.OSD_CLOCK_ENABLED,
    /** `show_time_remaining`: the scrubber's end shows the time left ("-12:34"), not the length. */
    val showTimeRemaining: Boolean = TvSyncDefaults.PlayerSettings.SHOW_TIME_REMAINING,
    /** `pause_overlay_enabled`: the title and its details over the video, a while after you pause. */
    val pauseOverlay: Boolean = TvSyncDefaults.PlayerSettings.PAUSE_OVERLAY_ENABLED,
    /** `pause_overlay_delay_seconds`: how long after pausing, one of [PAUSE_OVERLAY_DELAYS]. */
    val pauseOverlayDelaySeconds: Int = DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS,
    /** `parental_guide_enabled`: the content advisory as a video starts. */
    val parentalGuide: Boolean = TvSyncDefaults.PlayerSettings.PARENTAL_GUIDE_ENABLED,
    /** `loading_overlay_enabled`: the title's backdrop and logo until the first frame. */
    val loadingOverlay: Boolean = TvSyncDefaults.PlayerSettings.LOADING_OVERLAY_ENABLED,
    /** `show_player_loading_status`: what the player is doing, on that screen. */
    val loadingStatus: Boolean = TvSyncDefaults.PlayerSettings.SHOW_PLAYER_LOADING_STATUS,
    /** `skip_silence`: quiet stretches go by faster. */
    val skipSilence: Boolean = TvSyncDefaults.PlayerSettings.SKIP_SILENCE,
    /** `adaptive_video_max_height`: the highest resolution an adaptive stream picks; 0 for no limit. */
    val maxVideoHeight: Int = TvSyncDefaults.PlayerSettings.ADAPTIVE_VIDEO_MAX_HEIGHT,
    val subtitles: SyncedSubtitleStyle = SyncedSubtitleStyle(),
) {
    companion object {
        const val DEFAULT_PAUSE_OVERLAY_DELAY_SECONDS = 5
        /** The Android TV's choices for the pause overlay's delay; a stored value goes to the nearest. */
        val PAUSE_OVERLAY_DELAYS: List<Int> = listOf(2, 3, 5, 8, 10, 15, 30, 60)
    }
}

object SyncedPlayerDisplay {
    const val PLAYER_FEATURE = SyncedPlayerExtras.PLAYER_FEATURE

    const val SUBTITLE_SIZE_KEY = "subtitle_size"
    const val SUBTITLE_BOLD_KEY = "subtitle_bold"
    const val SUBTITLE_OUTLINE_KEY = "subtitle_outline_enabled"
    const val SUBTITLE_OFFSET_KEY = "subtitle_vertical_offset"
    const val SUBTITLE_STRIP_SDH_KEY = "subtitle_strip_sdh"
    const val SUBTITLE_TEXT_COLOR_KEY = "subtitle_text_color"
    const val SUBTITLE_BACKGROUND_COLOR_KEY = "subtitle_background_color"
    const val SUBTITLE_OUTLINE_COLOR_KEY = "subtitle_outline_color"
    const val SUBTITLE_HDR_STYLE_KEY = "subtitle_hdr_style_enabled"
    const val SUBTITLE_HDR_TEXT_COLOR_KEY = "subtitle_hdr_text_color"
    const val SUBTITLE_HDR_BRIGHTNESS_KEY = "subtitle_hdr_brightness"
    /** On the Android TV, set when its own style is changed (#936); written the same way here. */
    const val SUBTITLE_SYSTEM_STYLE_KEY = "subtitle_use_system_caption_style"

    /** From a profile's synced settings (`{"features":{...}}`); the defaults for what isn't there. */
    fun from(settings: JsonObject): PlayerDisplaySettings {
        val player = (settings["features"] as? JsonObject)?.get(PLAYER_FEATURE) as? JsonObject
        fun primitive(key: String): JsonPrimitive? = (player?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
        fun flag(key: String, default: Boolean) = primitive(key)?.booleanOrNull ?: default
        fun number(key: String): Long? = primitive(key)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
        fun int(key: String, default: Int) = number(key)?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())?.toInt() ?: default
        // An ARGB colour, also when written unsigned (0xFFFFFFFF as 4294967295).
        fun color(key: String, default: Int) = number(key)?.let { (it and 0xFFFFFFFFL).toInt() } ?: default
        val d = PlayerDisplaySettings()
        val s = d.subtitles
        val storedDelay = number("pause_overlay_delay_seconds")
        return PlayerDisplaySettings(
            seekThumbnails = flag("seek_thumbnails_enabled", d.seekThumbnails),
            clock = flag("osd_clock_enabled", d.clock),
            showTimeRemaining = flag("show_time_remaining", d.showTimeRemaining),
            pauseOverlay = flag("pause_overlay_enabled", d.pauseOverlay),
            pauseOverlayDelaySeconds = storedDelay?.let { stored ->
                PlayerDisplaySettings.PAUSE_OVERLAY_DELAYS.minBy { abs(it - stored) }
            } ?: d.pauseOverlayDelaySeconds,
            parentalGuide = flag("parental_guide_enabled", d.parentalGuide),
            loadingOverlay = flag("loading_overlay_enabled", d.loadingOverlay),
            loadingStatus = flag("show_player_loading_status", d.loadingStatus),
            skipSilence = flag("skip_silence", d.skipSilence),
            maxVideoHeight = int("adaptive_video_max_height", d.maxVideoHeight).coerceAtLeast(0),
            subtitles = SyncedSubtitleStyle(
                size = int(SUBTITLE_SIZE_KEY, s.size).coerceIn(SyncedSubtitleStyle.MIN_SIZE, SyncedSubtitleStyle.MAX_SIZE),
                bold = flag(SUBTITLE_BOLD_KEY, s.bold),
                outline = flag(SUBTITLE_OUTLINE_KEY, s.outline),
                verticalOffset = int(SUBTITLE_OFFSET_KEY, s.verticalOffset)
                    .coerceIn(SyncedSubtitleStyle.MIN_VERTICAL_OFFSET, SyncedSubtitleStyle.MAX_VERTICAL_OFFSET),
                stripSdh = flag(SUBTITLE_STRIP_SDH_KEY, s.stripSdh),
                textColor = color(SUBTITLE_TEXT_COLOR_KEY, s.textColor),
                backgroundColor = color(SUBTITLE_BACKGROUND_COLOR_KEY, s.backgroundColor),
                outlineColor = color(SUBTITLE_OUTLINE_COLOR_KEY, s.outlineColor),
                hdrStyle = flag(SUBTITLE_HDR_STYLE_KEY, s.hdrStyle),
                hdrTextColor = color(SUBTITLE_HDR_TEXT_COLOR_KEY, s.hdrTextColor),
                hdrBrightness = int(SUBTITLE_HDR_BRIGHTNESS_KEY, s.hdrBrightness).coerceIn(0, 100),
            ),
        )
    }

    /** Whether [settings] say anything of how subtitles look. */
    fun hasSubtitleStyle(settings: JsonObject): Boolean {
        val player = (settings["features"] as? JsonObject)?.get(PLAYER_FEATURE) as? JsonObject ?: return false
        return listOf(
            SUBTITLE_SIZE_KEY, SUBTITLE_BOLD_KEY, SUBTITLE_OUTLINE_KEY, SUBTITLE_OFFSET_KEY, SUBTITLE_TEXT_COLOR_KEY,
            SUBTITLE_BACKGROUND_COLOR_KEY, SUBTITLE_OUTLINE_COLOR_KEY
        ).any { it in player }
    }

    /**
     * [settings] with the parts of [style] the Apple TV's player edits written as the Android TV
     * stores them (each value with its type): size, bold, outline, position and the text and
     * background colours. As on the Android TV, changing the app's own style stops it following
     * the system caption style. Every other key is kept.
     */
    fun withSubtitleStyle(settings: JsonObject, style: SyncedSubtitleStyle): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val player = features[PLAYER_FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        fun flag(value: Boolean) = buildJsonObject { put("type", "boolean"); put("value", value) }
        fun number(value: Int) = buildJsonObject { put("type", "int"); put("value", value) }
        val edited = player + mapOf(
            SUBTITLE_SIZE_KEY to number(style.size.coerceIn(SyncedSubtitleStyle.MIN_SIZE, SyncedSubtitleStyle.MAX_SIZE)),
            SUBTITLE_BOLD_KEY to flag(style.bold),
            SUBTITLE_OUTLINE_KEY to flag(style.outline),
            SUBTITLE_OFFSET_KEY to number(
                style.verticalOffset.coerceIn(SyncedSubtitleStyle.MIN_VERTICAL_OFFSET, SyncedSubtitleStyle.MAX_VERTICAL_OFFSET)
            ),
            SUBTITLE_TEXT_COLOR_KEY to number(style.textColor),
            SUBTITLE_BACKGROUND_COLOR_KEY to number(style.backgroundColor),
            SUBTITLE_SYSTEM_STYLE_KEY to flag(false),
        )
        return JsonObject(settings + ("features" to JsonObject(features + (PLAYER_FEATURE to JsonObject(edited)))))
    }
}
