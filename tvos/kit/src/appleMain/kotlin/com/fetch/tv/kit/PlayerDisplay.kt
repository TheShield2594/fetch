package com.fetch.tv.kit

import com.fetch.tv.core.player.PlayerDisplaySettings
import com.fetch.tv.core.player.SilenceSkipper
import com.fetch.tv.core.player.SkipSilence
import com.fetch.tv.core.player.SyncedSubtitleStyle
import com.fetch.tv.data.parental.ParentalWarning

/**
 * What the profile's synced player settings say the player shows, and how (the Android TV's
 * `player_settings`, read by [com.fetch.tv.core.player.SyncedPlayerDisplay]); the Android TV's
 * defaults while unpaired, with this Apple TV's own subtitle style.
 */
class PlayerDisplaySummary internal constructor(
    /** A frame of the video over the scrub point. */
    val seekThumbnails: Boolean,
    /** The time of day and when the video ends, while the controls show. */
    val clock: Boolean,
    /** The scrubber's end shows the time left ("-12:34"), not the video's length. */
    val showTimeRemaining: Boolean,
    /** The title and its details over the video, [pauseOverlayDelaySeconds] after you pause. */
    val pauseOverlay: Boolean,
    val pauseOverlayDelaySeconds: Int,
    /** The content advisory as a video starts ([FetchKit.parentalGuide]). */
    val parentalGuide: Boolean,
    /** The title's backdrop and logo until the first frame. */
    val loadingOverlay: Boolean,
    /** What the player is doing, on that screen. */
    val loadingStatus: Boolean,
    /** Quiet stretches go by faster ([SilenceSkipperSession]). */
    val skipSilence: Boolean,
    /** The highest resolution an adaptive (HLS) stream picks, in lines; 0 for no limit. */
    val maxVideoHeight: Int,
    val subtitles: SubtitleStyleSummary,
) {
    internal companion object {
        fun of(settings: PlayerDisplaySettings, subtitles: SyncedSubtitleStyle = settings.subtitles) = PlayerDisplaySummary(
            seekThumbnails = settings.seekThumbnails,
            clock = settings.clock,
            showTimeRemaining = settings.showTimeRemaining,
            pauseOverlay = settings.pauseOverlay,
            pauseOverlayDelaySeconds = settings.pauseOverlayDelaySeconds,
            parentalGuide = settings.parentalGuide,
            loadingOverlay = settings.loadingOverlay,
            loadingStatus = settings.loadingStatus,
            skipSilence = settings.skipSilence,
            maxVideoHeight = settings.maxVideoHeight,
            subtitles = SubtitleStyleSummary(subtitles),
        )
    }
}

/** One mpv property and its value. */
class MpvProperty(val name: String, val value: String)

/**
 * The profile's subtitle style (the Android TV's, synced), with the steps the player's Subtitle
 * style panel offers. Each `next…` gives the style with that one part moved on; save it with
 * [FetchKit.saveSubtitleStyle].
 */
class SubtitleStyleSummary internal constructor(internal val style: SyncedSubtitleStyle) {
    /** 50 to 200 percent. */
    val size: Int get() = style.size
    val bold: Boolean get() = style.bold
    val outline: Boolean get() = style.outline
    /** -20 (lowest) to 50 (highest). */
    val verticalOffset: Int get() = style.verticalOffset
    val stripSdh: Boolean get() = style.stripSdh
    /** The text colour, ARGB (Apple's player draws its own subtitles with it). */
    val textColour: Int get() = style.textColor
    /** The background colour, ARGB; transparent for none. */
    val backgroundColour: Int get() = style.backgroundColor

    /** "White", "Yellow", or "Custom" for a colour set elsewhere (the Android TV's palette). */
    val colourName: String get() = COLOURS.firstOrNull { it.second == style.textColor }?.first ?: "Custom"
    /** "None", "Dark box", or "Custom". */
    val backgroundName: String get() = BACKGROUNDS.firstOrNull { it.second == style.backgroundColor }?.first ?: "Custom"

    fun nextSize() = SubtitleStyleSummary(style.copy(size = SIZES.firstOrNull { it > style.size } ?: SIZES.first()))
    fun nextPosition() = SubtitleStyleSummary(style.copy(verticalOffset = OFFSETS.firstOrNull { it > style.verticalOffset } ?: OFFSETS.first()))
    fun nextColour() = SubtitleStyleSummary(style.copy(textColor = next(COLOURS, style.textColor)))
    fun nextBackground() = SubtitleStyleSummary(style.copy(backgroundColor = next(BACKGROUNDS, style.backgroundColor)))
    fun toggledBold() = SubtitleStyleSummary(style.copy(bold = !style.bold))
    fun toggledOutline() = SubtitleStyleSummary(style.copy(outline = !style.outline))

    /** mpv's properties for this style on this video: [isHdr] applies the profile's HDR style; [assSelected] an ASS track's outline. */
    fun mpvProperties(isHdr: Boolean, assSelected: Boolean): List<MpvProperty> =
        style.forVideo(isHdr).mpvProperties(assSelected).map { MpvProperty(it.first, it.second) }

    /** The text form this Apple TV keeps its style in while it isn't signed in to a website. */
    fun encoded(): String = listOf(
        style.size, if (style.bold) 1 else 0, if (style.outline) 1 else 0, style.verticalOffset,
        if (style.stripSdh) 1 else 0, style.textColor, style.backgroundColor,
    ).joinToString(",")

    override fun equals(other: Any?): Boolean = other is SubtitleStyleSummary && other.style == style
    override fun hashCode(): Int = style.hashCode()

    companion object {
        /** The panel's steps, from the Android TV's ranges. */
        private val SIZES = listOf(70, 85, 100, 120, 150, 200)
        private val OFFSETS = listOf(0, 5, 15, 30)
        private val COLOURS = listOf("White" to SyncedSubtitleStyle.WHITE, "Yellow" to 0xFFFFE14D.toInt())
        private val BACKGROUNDS = listOf("None" to SyncedSubtitleStyle.TRANSPARENT, "Dark box" to 0xB3000000.toInt())

        private fun next(choices: List<Pair<String, Int>>, current: Int): Int {
            val index = choices.indexOfFirst { it.second == current }
            return choices[(index + 1) % choices.size].second
        }

        /**
         * The style this Apple TV kept as [encoded] text; null when there's none. [legacy] reads
         * the four choices it kept before the style followed the profile ("medium,white,outline,bottom").
         */
        fun decode(text: String?): SubtitleStyleSummary? {
            val parts = text?.split(",") ?: return null
            if (parts.size == 4) return legacy(parts)
            if (parts.size != 7) return null
            val numbers = parts.map { it.trim().toIntOrNull() ?: return null }
            val defaults = SyncedSubtitleStyle()
            return SubtitleStyleSummary(
                defaults.copy(
                    size = numbers[0].coerceIn(SyncedSubtitleStyle.MIN_SIZE, SyncedSubtitleStyle.MAX_SIZE),
                    bold = numbers[1] == 1,
                    outline = numbers[2] == 1,
                    verticalOffset = numbers[3].coerceIn(SyncedSubtitleStyle.MIN_VERTICAL_OFFSET, SyncedSubtitleStyle.MAX_VERTICAL_OFFSET),
                    stripSdh = numbers[4] == 1,
                    textColor = numbers[5],
                    backgroundColor = numbers[6],
                )
            )
        }

        private fun legacy(parts: List<String>): SubtitleStyleSummary {
            val defaults = SyncedSubtitleStyle()
            return SubtitleStyleSummary(
                defaults.copy(
                    size = when (parts[0]) { "small" -> 85; "large" -> 120; "extraLarge" -> 150; else -> 100 },
                    textColor = if (parts[1] == "yellow") COLOURS[1].second else SyncedSubtitleStyle.WHITE,
                    backgroundColor = if (parts[2] == "box") BACKGROUNDS[1].second else SyncedSubtitleStyle.TRANSPARENT,
                    outline = parts[2] != "box",
                    verticalOffset = if (parts[3] == "raised") 15 else defaults.verticalOffset,
                )
            )
        }
    }
}

/** One line of the content advisory: a category and how much of it ("Violence", "Moderate"), in English. */
class ParentalLineSummary internal constructor(val label: String, val severity: String) {
    internal constructor(warning: ParentalWarning) : this(warning.label, warning.severity)
}

/**
 * Skip silence for one playback: the level meter to add to mpv ([filter]), where to read its
 * level ([metadataProperty]), and, for each reading, the speed factor to switch to.
 */
class SilenceSkipperSession {
    private val skipper = SilenceSkipper()

    val filter: String get() = SkipSilence.FILTER
    val filterLabel: String get() = SkipSilence.FILTER_LABEL
    val metadataProperty: String get() = "af-metadata/" + SkipSilence.FILTER_LABEL
    val pollMs: Long get() = SkipSilence.POLL_MS

    /** The factor to multiply the chosen speed by now (1 to go back), or null to stay. */
    fun sample(metadata: String?, nowSec: Double): Double? = skipper.sample(SkipSilence.rmsLevel(metadata), nowSec)

    /** After a seek or a pause: the factor to go back to (1), or null when not hurrying. */
    fun reset(): Double? = skipper.reset()
}
