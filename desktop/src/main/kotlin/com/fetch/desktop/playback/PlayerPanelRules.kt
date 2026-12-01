package com.fetch.desktop.playback

import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.core.streams.ranking.StreamDescriptor
import com.fetch.tv.domain.model.Video

/**
 * The built-in player's Episodes and Sources panels, as the TV's (#764): a season picker with
 * each episode's progress, and addon chips with why Best match passed a source over.
 */
object PlayerPanelRules {

    /** The seasons with episodes, in order, specials (season 0) last. */
    fun seasons(episodes: List<Video>): List<Int> =
        episodes.mapNotNull { it.season }.distinct().sortedWith(compareBy({ it == 0 }, { it }))

    /** The season the panel opens on: the playing episode's, else the first. */
    fun startSeason(episodes: List<Video>, playing: Video?): Int? {
        val all = seasons(episodes)
        return playing?.season?.takeIf { it in all } ?: all.firstOrNull()
    }

    /** The episodes of [season], in episode order. */
    fun episodesIn(episodes: List<Video>, season: Int?): List<Video> =
        episodes.filter { it.season != null && it.season == season }.sortedBy { it.episode ?: Int.MAX_VALUE }

    /**
     * How far into an episode its saved position is, 0–1, or null when there is no position worth
     * a bar: none saved, an unknown length, or at the very start.
     */
    fun progressFraction(positionMs: Long, durationMs: Long): Float? {
        if (durationMs <= 0L || positionMs <= 0L) return null
        val fraction = (positionMs.toDouble() / durationMs).toFloat().coerceIn(0f, 1f)
        return fraction.takeIf { it >= MIN_PROGRESS }
    }

    /** "12 min left" for a saved position; at least a minute. */
    fun minutesLeft(positionMs: Long, durationMs: Long): Int =
        (((durationMs - positionMs).coerceAtLeast(0L) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)

    /** The addons with sources, in the order their first source is ranked; chips only with two or more. */
    fun addons(sources: List<RankedStream>): List<String> =
        sources.map { addonName(it) }.distinct().takeIf { it.size > 1 }.orEmpty()

    /** The sources of [addon], or all of them with none picked (or a pick that isn't there any more). */
    fun filter(sources: List<RankedStream>, addon: String?): List<RankedStream> {
        if (addon == null) return sources
        val picked = sources.filter { addonName(it) == addon }
        return picked.ifEmpty { sources }
    }

    private fun addonName(ranked: RankedStream): String = ranked.stream.addonName.ifBlank { "Source" }

    /** Why Best match passed over a source, in the TV's words; null when it didn't. */
    fun exclusionLabel(reason: ExclusionReason?, descriptor: StreamDescriptor): String? = when (reason) {
        null -> null
        ExclusionReason.ABOVE_MAX_RESOLUTION -> "above your maximum resolution"
        ExclusionReason.BELOW_MIN_RESOLUTION -> "below your minimum resolution"
        ExclusionReason.OVER_MAX_SIZE -> "larger than your size limit"
        ExclusionReason.UNDER_MIN_SIZE -> "smaller than your minimum size"
        ExclusionReason.RESOLUTION_EXCLUDED -> "you skip ${descriptor.resolution.label}"
        ExclusionReason.SOURCE_EXCLUDED -> "you skip ${descriptor.source.label} releases"
        ExclusionReason.CODEC_EXCLUDED -> "you skip ${descriptor.videoCodec.label}"
        ExclusionReason.AUDIO_EXCLUDED -> "you skip ${descriptor.audio.joinToString(", ") { it.label }} audio"
        ExclusionReason.LANGUAGE_EXCLUDED -> "you skip ${descriptor.languages.joinToString(", ") { it.label }}"
        ExclusionReason.RELEASE_GROUP_EXCLUDED -> "you skip the ${descriptor.releaseGroup.orEmpty()} group"
        ExclusionReason.OVER_RESULT_LIMIT -> "over your results limit"
        ExclusionReason.DOLBY_VISION_PROFILE_EXCLUDED -> "you turned off this Dolby Vision profile"
        ExclusionReason.DOLBY_VISION_EXCLUDED -> "you turned off Dolby Vision"
        ExclusionReason.HDR_EXCLUDED -> "you turned off HDR"
        ExclusionReason.CAM_OR_TELESYNC -> "cam or telesync copy"
        ExclusionReason.THREE_D -> "3D release"
        ExclusionReason.EXCLUDED_KEYWORD -> "matches an excluded keyword"
        ExclusionReason.UNSUPPORTED_CODEC -> "this computer can't decode ${descriptor.videoCodec.label}"
        ExclusionReason.UNSUPPORTED_DOLBY_VISION -> "DV profile 5 isn't supported here"
        ExclusionReason.UNSUPPORTED_DOLBY_VISION_HDR10_PLUS -> "DV with HDR10+ isn't supported here"
        ExclusionReason.UNSUPPORTED_RESOLUTION -> "higher resolution than this screen shows"
        ExclusionReason.UNSUPPORTED_AUDIO ->
            "${descriptor.audio.minByOrNull { it.ordinal }?.label.orEmpty()} needs passthrough or a decoder this computer doesn't have"
        ExclusionReason.NOT_PLAYABLE -> "this player can't open it"
    }

    /** Below this a saved position isn't drawn: a moment in, not a place to come back to. */
    private const val MIN_PROGRESS = 0.01f
}
