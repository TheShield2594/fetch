package com.fetch.tv.core.player

import com.fetch.tv.core.sync.TvSyncDefaults

/**
 * The audio languages a player asks for, best first, from a profile's synced "Preferred audio
 * language" and "Secondary audio language" (`preferred_audio_language`,
 * `secondary_preferred_audio_language`), as the Android TV resolves them
 * (`resolvePreferredAudioLanguages`). A player tries each in turn and, when the file has none of
 * them, keeps the file's own default track.
 *
 * - "default": the file's default track, or the secondary language when set.
 * - "device": the device's languages, then the secondary one.
 * - "original": the title's original language (from TMDB), then the secondary one; the device's
 *   languages while the original isn't known.
 * - a language code: it, then the secondary one.
 */
object AudioLanguagePreference {
    const val DEFAULT = "default"
    const val DEVICE = "device"
    const val ORIGINAL = "original"
    /** A subtitle choice that may end up stored here too; it names no audio language. */
    private const val FORCED = "forced"

    /** The Android TV's default for `preferred_audio_language`. */
    const val PREFERRED_DEFAULT = TvSyncDefaults.PlayerSettings.PREFERRED_AUDIO_LANGUAGE

    fun resolve(
        preferred: String,
        secondary: String?,
        deviceLanguages: List<String>,
        originalLanguage: String? = null,
    ): List<String> {
        fun normalize(language: String?): String? {
            val normalized = language?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
            return when (normalized) {
                DEFAULT, DEVICE, FORCED -> null
                ORIGINAL -> originalLanguage?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                else -> normalized
            }
        }
        val second = listOfNotNull(normalize(secondary))
        return when (preferred.trim().lowercase()) {
            DEFAULT -> second.distinct()
            DEVICE -> (deviceLanguages.mapNotNull(::normalize) + second).distinct()
            ORIGINAL -> {
                val original = normalize(originalLanguage)
                if (original != null) (listOf(original) + second).distinct()
                // Unknown original language: the device's, as the Android TV falls back.
                else (deviceLanguages.mapNotNull(::normalize) + second).distinct()
            }
            else -> (listOfNotNull(normalize(preferred)) + second).distinct()
        }
    }

    /**
     * The file's audio track to start on for [languages] ([resolve], best first), out of [tracks]
     * (track id to its language, as the player lists them): the first language a track has, so
     * "eng", "en" and "English" are one; a regional choice ("pt-br") takes the plain language's
     * track ("por") when no track names the region. Null when no track has any of them: the
     * file's default track stays, as on the Android TV.
     */
    fun pickTrack(languages: List<String>, tracks: List<Pair<Int, String?>>): Int? {
        for (language in languages) {
            tracks.firstOrNull { SubtitleLanguages.matches(it.second, language) }?.let { return it.first }
            val base = SubtitleLanguages.key(language)?.substringBefore('-') ?: continue
            tracks.firstOrNull { SubtitleLanguages.key(it.second)?.substringBefore('-') == base }?.let { return it.first }
        }
        return null
    }

    /**
     * A stored language as the Android TV keeps it (`normalizeSelectableLanguageCode`): lower
     * case, with its spellings of Portuguese, Hebrew and the regional Chinese and English folded
     * together.
     */
    fun normalizeStored(language: String): String {
        val code = language.trim().lowercase()
        return when (code) {
            "pt-br", "pt_br", "br", "pob" -> "pt-br"
            "pt-pt", "pt_pt", "por" -> "pt"
            "forced", "force", "forc" -> FORCED
            "iw", "heb", "hbo" -> "he"
            "zh-cn", "zh_cn" -> "zh-CN"
            "zh-tw", "zh_tw" -> "zh-TW"
            "en-au", "en_au" -> "en-AU"
            "en-ca", "en_ca" -> "en-CA"
            "en-gb", "en_gb" -> "en-GB"
            else -> code
        }
    }

    /** The secondary language as stored: none for "default", "device" or "forced", which name no language. */
    fun normalizeSecondary(language: String?): String? {
        val normalized = language?.let(::normalizeStored)?.takeIf { it.isNotBlank() } ?: return null
        return when (normalized) {
            DEFAULT, DEVICE, FORCED -> null
            else -> normalized
        }
    }
}
