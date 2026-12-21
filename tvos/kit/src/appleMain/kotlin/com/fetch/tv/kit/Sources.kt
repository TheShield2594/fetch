package com.fetch.tv.kit

import com.fetch.tv.core.streams.ranking.AudioFormat
import com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities
import com.fetch.tv.core.streams.ranking.ExclusionReason
import com.fetch.tv.core.streams.ranking.HdrFormat
import com.fetch.tv.core.streams.ranking.PreferenceSuggestion
import com.fetch.tv.core.streams.ranking.StreamDescriptor
import com.fetch.tv.core.streams.ranking.StreamRanker
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.core.streams.ranking.VideoCodec

/**
 * What an Apple TV 4K plays through Fetch's player (mpv, FFmpeg underneath): every codec FFmpeg
 * decodes, in 4K, with HDR10, HDR10+, HLG and Dolby Vision profiles 5 and 8, which the
 * hardware shows natively. tvOS sends audio to a receiver as decoded multichannel PCM, never
 * bitstreamed, so nothing counts as passthrough; FFmpeg decodes TrueHD and DTS-HD itself.
 *
 * Unchecked on a device (#1543): AV1 4K is decoded in software on every Apple TV 4K so far and
 * may not keep up; if it doesn't, it leaves [decodableCodecs] here. Dolby Vision profile 5 has
 * no fallback layer: AVPlayer (MP4, HLS) shows it natively, and mpv (MKV) maps its colours with
 * libplacebo's Dolby Vision reshaping, which `vo=gpu-next` uses from FFmpeg's frame metadata.
 * If a real TV shows a profile 5 MKV green and purple in mpv, 5 leaves [dolbyVisionProfiles]
 * here, so the ranking rules those releases out as it does on devices without a DV decoder.
 */
internal val AppleTv4K = DeviceDecodeCapabilities(
    maxResolution = StreamResolution.UHD_2160,
    decodableCodecs = VideoCodec.entries.toSet(),
    hdrFormats = setOf(HdrFormat.HDR10, HdrFormat.HDR10_PLUS, HdrFormat.HLG),
    dolbyVisionProfiles = setOf(5, 8),
    passthroughAudio = emptySet(),
    softwareAudio = AudioFormat.entries.toSet()
)

/** The chips for [stream]'s row: what its release name says, then "Cached" for a debrid copy ready to play. */
internal fun chipsFor(descriptor: StreamDescriptor): List<String> =
    descriptor.summaryLabels() + listOfNotNull("Cached".takeIf { descriptor.isDebridCached })

/**
 * What a one-line spec names for [descriptor] ("4K · DV · HDR10 · TrueHD Atmos"), as the Android
 * TV's `specLineLabels`: its labels without the codec, the source and the size, so the sound is
 * never cut off by them.
 */
internal fun specLabelsFor(descriptor: StreamDescriptor): List<String> {
    val left = setOfNotNull(
        descriptor.videoCodec.label.takeIf { it.isNotEmpty() },
        descriptor.source.label.takeIf { it.isNotEmpty() },
        descriptor.sizeBytes?.let(StreamDescriptor::formatSize)
    )
    return descriptor.summaryLabels().filterNot { it in left }
}

/**
 * [answers] in one list, best first by [rules] on [device]: what auto-play would pick at the
 * top, sources the rules rule out after it, and links Fetch can't open last.
 */
internal fun rankSources(
    answers: List<AddonStreams>,
    rules: StreamRankingRules,
    device: DeviceDecodeCapabilities = AppleTv4K
): RankedSources {
    val summaries = answers.flatMap { it.streams }.filter { it.stream != null }
    // By position, not by stream: two addons can send the same stream. A link Fetch can't open
    // is ruled out as NOT_PLAYABLE, so it never takes a place the results limits keep for one it can.
    val ranked = StreamRanker.rank(summaries.map { it.stream!! }, rules, device, isPlayable = { it.playableUrl() != null })
        .let { all -> all.map { it to summaries[it.originalIndex] } }
    val (playable, unplayable) = ranked.partition { (_, summary) -> summary.url != null }
    val sources = (playable + unplayable).map { (item, summary) ->
        RankedSource(summary, if (summary.url == null) null else exclusionLabel(item.exclusion, item.descriptor))
    }
    val best = playable.firstOrNull { (item, _) -> item.isEligible }?.second
    return RankedSources(best, sources)
}

/** Why Best match passes over a source, worded as on the desktop app; null when it doesn't. */
internal fun exclusionLabel(reason: ExclusionReason?, descriptor: StreamDescriptor): String? = when (reason) {
    null -> null
    ExclusionReason.ABOVE_MAX_RESOLUTION -> "Above your maximum resolution"
    ExclusionReason.BELOW_MIN_RESOLUTION -> "Below your minimum resolution"
    ExclusionReason.OVER_MAX_SIZE -> "Larger than your size limit"
    ExclusionReason.UNDER_MIN_SIZE -> "Smaller than your minimum size"
    ExclusionReason.RESOLUTION_EXCLUDED -> "You skip ${descriptor.resolution.label}"
    ExclusionReason.SOURCE_EXCLUDED -> "You skip ${descriptor.source.label} releases"
    ExclusionReason.CODEC_EXCLUDED -> "You skip ${descriptor.videoCodec.label}"
    ExclusionReason.AUDIO_EXCLUDED -> "You skip ${descriptor.audio.joinToString(", ") { it.label }} audio"
    ExclusionReason.LANGUAGE_EXCLUDED -> "You skip ${descriptor.languages.joinToString(", ") { it.label }}"
    ExclusionReason.RELEASE_GROUP_EXCLUDED -> "You skip the ${descriptor.releaseGroup.orEmpty()} group"
    ExclusionReason.OVER_RESULT_LIMIT -> "Over your results limit"
    ExclusionReason.DOLBY_VISION_PROFILE_EXCLUDED -> "You turned off this Dolby Vision profile"
    ExclusionReason.DOLBY_VISION_EXCLUDED -> "You turned off Dolby Vision"
    ExclusionReason.HDR_EXCLUDED -> "You turned off HDR"
    ExclusionReason.CAM_OR_TELESYNC -> "Cam or telesync copy"
    ExclusionReason.THREE_D -> "3D release"
    ExclusionReason.EXCLUDED_KEYWORD -> "Matches an excluded keyword"
    ExclusionReason.UNSUPPORTED_CODEC -> "This Apple TV can't decode ${descriptor.videoCodec.label}"
    ExclusionReason.UNSUPPORTED_DOLBY_VISION -> "Dolby Vision profile 5 isn't supported here"
    ExclusionReason.UNSUPPORTED_DOLBY_VISION_HDR10_PLUS -> "Dolby Vision with HDR10+ isn't supported here"
    ExclusionReason.UNSUPPORTED_RESOLUTION -> "Higher resolution than this Apple TV shows"
    ExclusionReason.UNSUPPORTED_AUDIO -> "This Apple TV can't play ${descriptor.audio.minByOrNull { it.ordinal }?.label.orEmpty()}"
    ExclusionReason.NOT_PLAYABLE -> "Fetch's player can't open it"
}

/** [suggestion] as "Prefer this next time?" shows it. */
internal fun preferenceSummary(suggestion: PreferenceSuggestion): PreferenceSuggestionSummary = when (suggestion) {
    is PreferenceSuggestion.ReleaseGroup -> PreferenceSuggestionSummary("group", suggestion.group)
    is PreferenceSuggestion.Language -> PreferenceSuggestionSummary("language", suggestion.language.label)
    is PreferenceSuggestion.Resolution -> PreferenceSuggestionSummary("resolution", suggestion.resolution.label)
    is PreferenceSuggestion.SizeUpTo -> PreferenceSuggestionSummary("size", suggestion.gb.toInt().toString())
}
