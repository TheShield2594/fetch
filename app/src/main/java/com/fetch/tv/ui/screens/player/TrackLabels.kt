package com.fetch.tv.ui.screens.player

import androidx.media3.common.C

/**
 * One way to name audio and subtitle tracks, for ExoPlayer and mpv alike (#774): the card title
 * is the track's own label or its language's name, and the details (codec, channel layout,
 * SDH, commentary…) go in the line under it, so the card never says the same thing twice.
 */
internal object TrackLabels {

    private val SDH_PATTERN = Regex("""(?i)(?<![a-z])(sdh|cc)(?![a-z])|hearing[ _-]?impaired|closed[ _-]?captions?""")
    private val COMMENTARY_PATTERN = Regex("""(?i)commentar(y|ies)|kommentar|commentaire""")

    /** "5.1" rather than "6 ch": the layout people know, the same on both engines. */
    fun channelLayout(channelCount: Int?): String? = when (channelCount) {
        null -> null
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        7 -> "6.1"
        8 -> "7.1"
        else -> if (channelCount > 0) "$channelCount ch" else null
    }

    /** A language code's name ("en" → "English"); null for none or "und". */
    fun languageName(code: String?): String? =
        code?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
            ?.let { com.fetch.tv.ui.util.languageCodeToName(it) }

    /** The card title: the track's own label, else its language's name, else [fallback]. */
    fun trackTitle(label: String?, language: String?, fallback: String): String =
        label?.trim()?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
            ?: languageName(language)
            ?: fallback

    /** Subtitles for the deaf and hard of hearing: flagged by the stream, or said in the track's name. */
    fun isSdh(texts: List<String?>, roleFlags: Int = 0): Boolean =
        (roleFlags and (C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND or C.ROLE_FLAG_TRANSCRIBES_DIALOG)) != 0 ||
            texts.any { !it.isNullOrBlank() && SDH_PATTERN.containsMatchIn(it) }

    fun isCommentary(texts: List<String?>, roleFlags: Int = 0): Boolean =
        (roleFlags and C.ROLE_FLAG_COMMENTARY) != 0 ||
            texts.any { !it.isNullOrBlank() && COMMENTARY_PATTERN.containsMatchIn(it) }

    /**
     * The order to offer subtitle candidates for automatic selection: plain tracks first, then
     * SDH, commentary last (#774). Stable within each group.
     */
    fun <T> preferPlainSubtitles(candidates: List<T>, track: (T) -> TrackInfo): List<T> =
        candidates.sortedBy { candidate ->
            val info = track(candidate)
            when {
                info.isCommentary -> 2
                info.isSdh -> 1
                else -> 0
            }
        }

    // The codec suffix, and the " · Audio description" tail (in any language) that came after it.
    private val LEGACY_SUFFIX = Regex("""\s*\([^()]*\)\s*(·.*)?$""")

    /**
     * Whether a track name saved before #774, when names carried the codec and layout
     * ("English (AAC 5.1)", "und (AAC 5.1)" for a track mpv had no language for, or
     * "English (AAC 5.1) · Audio description"), still names
     * [currentName]: its base is the current name, "und", or the track's language code or name.
     * Inputs are lowercase, as the track matcher normalises them.
     */
    fun legacySavedNameMatches(savedName: String, currentName: String, language: String?): Boolean {
        if (!LEGACY_SUFFIX.containsMatchIn(savedName)) return false
        val base = savedName.replace(LEGACY_SUFFIX, "").trim()
        if (base.isEmpty()) return false
        return base == currentName ||
            base == "und" ||
            (!language.isNullOrBlank() && (base == language.lowercase() || base == languageName(language)?.lowercase()))
    }
}
