package com.fetch.tv.core.player

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The audio and subtitle tracks you chose for a title, kept on the device for its next episode
 * or next time, as the Android TV's `TrackPreferenceDataStore` keeps them by content id (a show's
 * episodes share one). Only what can be found again in another release is kept: a track's
 * language and name, a subtitle's forced flag, an addon subtitle's link.
 */
@Serializable
data class RememberedTracks(
    val audioLanguage: String? = null,
    val audioName: String? = null,
    /** [SUBTITLE_OFF], [SUBTITLE_FILE], [SUBTITLE_ADDON], or null when none was chosen. */
    val subtitle: String? = null,
    val subtitleLanguage: String? = null,
    val subtitleName: String? = null,
    val subtitleForced: Boolean = false,
    val subtitleUrl: String? = null,
) {
    val hasAudio: Boolean get() = audioLanguage != null || audioName != null

    companion object {
        const val SUBTITLE_OFF = "off"
        const val SUBTITLE_FILE = "file"
        const val SUBTITLE_ADDON = "addon"
    }
}

/** One track in the playing file, as the player lists it, for [RememberedTrackPick]. */
data class TrackCandidate(
    val language: String?,
    val name: String?,
    val codec: String? = null,
    val channels: Int? = null,
    val forced: Boolean = false,
)

/** Every title's [RememberedTracks] on this device, newest last, at most [LIMIT]. */
@Serializable
data class RememberedTrackStore(val titles: Map<String, RememberedTracks> = emptyMap()) {
    operator fun get(contentId: String): RememberedTracks? = titles[contentId]

    /** With [contentId]'s choice changed by [change], moved to the end, the oldest dropped past [LIMIT]. */
    fun with(contentId: String, change: (RememberedTracks) -> RememberedTracks): RememberedTrackStore {
        val updated = change(titles[contentId] ?: RememberedTracks())
        val rest = titles.filterKeys { it != contentId }.entries.toList().takeLast(LIMIT - 1)
        return RememberedTrackStore(rest.associate { it.key to it.value } + (contentId to updated))
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val LIMIT = 500
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(text: String?): RememberedTrackStore =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: RememberedTrackStore()
    }
}

/**
 * Finds a remembered track again in another file, as the Android TV does: a track of the same
 * language whose name holds the remembered one, else the best of that language by
 * [RememberedTrackFallback] (commentary and audio description lose unless the remembered track
 * was one, then channels and codec decide). Null when no track has the language.
 */
object RememberedTrackPick {
    fun audio(remembered: RememberedTracks?, tracks: List<TrackCandidate>): Int? {
        if (remembered == null || !remembered.hasAudio) return null
        return pick(remembered.audioLanguage, remembered.audioName, tracks.withIndex().toList())
    }

    /** A file subtitle chosen before: its index in [tracks]; forced and full ones aren't mixed up. */
    fun subtitle(remembered: RememberedTracks?, tracks: List<TrackCandidate>): Int? {
        if (remembered?.subtitle != RememberedTracks.SUBTITLE_FILE) return null
        val sameKind = tracks.withIndex().filter { it.value.forced == remembered.subtitleForced }
        return pick(remembered.subtitleLanguage, remembered.subtitleName, sameKind)
    }

    private fun pick(language: String?, name: String?, tracks: List<IndexedValue<TrackCandidate>>): Int? {
        val sameLanguage = if (language.isNullOrBlank()) tracks
        else tracks.filter { SubtitleLanguages.matches(it.value.language, language) }
        if (sameLanguage.isEmpty()) return null
        val wanted = name?.trim()?.takeIf { it.isNotEmpty() }
        if (wanted != null) {
            sameLanguage.firstOrNull { it.value.name?.trim().equals(wanted, ignoreCase = true) }?.let { return it.index }
            val named = sameLanguage.filter { it.value.name?.contains(wanted, ignoreCase = true) == true }
            RememberedTrackFallback.pickNameMatch(named, wanted)?.let { return it.index }
        }
        return sameLanguage.maxByOrNull { RememberedTrackFallback.score(it.value, wanted, sameVariant = false) }?.index
    }
}

/**
 * Ranks same-language tracks when a remembered one has no exact match in a new release, the
 * Android TV's `RememberedTrackFallback` (#722): the stored name ("English (AC-3 5.1)") is read
 * back for its channel layout, codec and commentary or audio description wording.
 */
object RememberedTrackFallback {
    private val CHANNEL_LAYOUT = Regex("""(?<![\d.])([1-9])\.([0-2])(?![\d.])""")
    private val COMMENTARY = Regex("""\bcommentar(y|ies)\b""", RegexOption.IGNORE_CASE)
    private val DESCRIPTION = Regex(
        """\b(audio[ -]?description|described video|descriptive( audio| video)?|visually impaired)\b""",
        RegexOption.IGNORE_CASE
    )

    // Longer tokens first, so "e-ac-3" is not read as "ac-3".
    private val CODEC_TOKENS = listOf(
        "e-ac-3" to "eac3", "eac3" to "eac3", "ddp" to "eac3", "dd+" to "eac3",
        "truehd" to "truehd",
        "dts-hd" to "dts", "dts" to "dts",
        "ac-3" to "ac3", "ac3" to "ac3", "dolby digital" to "ac3",
        "aac" to "aac", "opus" to "opus", "flac" to "flac", "mp3" to "mp3", "pcm" to "pcm", "vorbis" to "vorbis"
    )

    fun score(candidate: TrackCandidate, rememberedName: String?, sameVariant: Boolean): Int {
        var score = 0
        if (isCommentary(candidate.name) != isCommentary(rememberedName)) score -= 100
        if (isDescription(candidate.name) != isDescription(rememberedName)) score -= 100
        if (sameVariant) score += 8
        val wantChannels = channelCount(rememberedName)
        val channels = candidate.channels?.takeIf { it > 0 } ?: channelCount(candidate.name)
        if (wantChannels != null && channels == wantChannels) score += 4
        val wantCodec = codecFamily(rememberedName)
        val codec = codecFamily(candidate.codec) ?: codecFamily(candidate.name)
        if (wantCodec != null && codec == wantCodec) score += 2
        return score
    }

    /** The best of [candidates], or null when that one is commentary or description the remembered one wasn't. */
    fun pickNameMatch(candidates: List<IndexedValue<TrackCandidate>>, rememberedName: String?): IndexedValue<TrackCandidate>? =
        candidates.maxByOrNull { score(it.value, rememberedName, sameVariant = false) }
            ?.takeUnless { isUnwantedKind(it.value, rememberedName) }

    fun isUnwantedKind(candidate: TrackCandidate, rememberedName: String?): Boolean =
        isCommentary(candidate.name) != isCommentary(rememberedName) ||
            isDescription(candidate.name) != isDescription(rememberedName)

    fun isCommentary(name: String?): Boolean = name != null && COMMENTARY.containsMatchIn(name)

    fun isDescription(name: String?): Boolean = name != null && DESCRIPTION.containsMatchIn(name)

    /** "5.1" is 6 channels, "stereo" 2, "mono" 1; null when the name says nothing. */
    fun channelCount(name: String?): Int? {
        if (name.isNullOrBlank()) return null
        CHANNEL_LAYOUT.find(name)?.let { match -> return match.groupValues[1].toInt() + match.groupValues[2].toInt() }
        val lower = name.lowercase()
        return when {
            "stereo" in lower -> 2
            "mono" in lower -> 1
            else -> null
        }
    }

    fun codecFamily(text: String?): String? {
        if (text.isNullOrBlank()) return null
        val lower = text.lowercase()
        return CODEC_TOKENS.firstOrNull { (token, _) -> token in lower }?.second
    }
}
