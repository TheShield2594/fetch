package com.fetch.tv.ui.screens.player.autosync

import com.fetch.tv.ui.screens.player.PlayerSubtitleUtils

internal object SubtitleLanguageMatching {
    internal val BRAZILIAN_TAGS = listOf(
        "pt-br", "pt_br", "pob", "brazilian", "brazil", "brasil", "brasileiro", " br", "(br)",
    )
    internal val EUROPEAN_PT_TAGS = listOf(
        "pt-pt", "pt_pt", "iberian", "european", "portugal", "europeu", " eu", "(eu)",
    )
    internal val LATINO_TAGS = listOf(
        "es-419", "es_419", "es-la", "es-lat", "latino", "latinoamerica",
        "latinoamericano", "latam", "lat am", "latin america",
    )
    internal val CASTILIAN_TAGS = listOf(
        "es-es", "es_es", "castilian", "castellano", "spain", "españa", "espana", "iberian",
    )
    internal val INDONESIAN_TAGS = listOf(
        "indonesia", "indonesian", "bahasa indonesia",
    )

    private val LANGUAGE_NAMES = mapOf(
        "af" to "afrikaans",
        "sq" to "albanian",
        "am" to "amharic",
        "ar" to "arabic",
        "hy" to "armenian",
        "az" to "azerbaijani",
        "eu" to "basque",
        "be" to "belarusian",
        "bn" to "bengali",
        "bs" to "bosnian",
        "bg" to "bulgarian",
        "my" to "burmese",
        "ca" to "catalan",
        "zh" to "chinese",
        "zh-cn" to "chinese",
        "zh-tw" to "chinese",
        "hr" to "croatian",
        "cs" to "czech",
        "da" to "danish",
        "nl" to "dutch",
        "en" to "english",
        "et" to "estonian",
        "tl" to "filipino",
        "fi" to "finnish",
        "fr" to "french",
        "gl" to "galician",
        "ka" to "georgian",
        "de" to "german",
        "el" to "greek",
        "gu" to "gujarati",
        "he" to "hebrew",
        "hi" to "hindi",
        "hu" to "hungarian",
        "is" to "icelandic",
        "id" to "indonesian",
        "ga" to "irish",
        "it" to "italian",
        "ja" to "japanese",
        "kn" to "kannada",
        "kk" to "kazakh",
        "km" to "khmer",
        "ko" to "korean",
        "lo" to "lao",
        "lv" to "latvian",
        "lt" to "lithuanian",
        "mk" to "macedonian",
        "ms" to "malay",
        "ml" to "malayalam",
        "mt" to "maltese",
        "mr" to "marathi",
        "mn" to "mongolian",
        "ne" to "nepali",
        "no" to "norwegian",
        "pa" to "punjabi",
        "fa" to "persian",
        "pl" to "polish",
        "pt" to "portuguese",
        "pt-br" to "portuguese",
        "ro" to "romanian",
        "ru" to "russian",
        "sr" to "serbian",
        "si" to "sinhala",
        "sk" to "slovak",
        "sl" to "slovenian",
        "es" to "spanish",
        "es-419" to "spanish",
        "sw" to "swahili",
        "sv" to "swedish",
        "ta" to "tamil",
        "te" to "telugu",
        "th" to "thai",
        "tr" to "turkish",
        "uk" to "ukrainian",
        "ur" to "urdu",
        "uz" to "uzbek",
        "vi" to "vietnamese",
        "cy" to "welsh",
        "zu" to "zulu",
    )

    // One normalizer for the player and auto-sync: a forked copy here missed the
    // whole-word "la" fix (#721) and read "Castellano" tracks as es-419.
    fun normalizeLanguageCode(lang: String): String = PlayerSubtitleUtils.normalizeLanguageCode(lang)

    fun matchesLanguageCode(language: String?, target: String): Boolean {
        if (language.isNullOrBlank()) return false
        val normalizedLanguage = normalizeLanguageCode(language)
        val normalizedTarget = normalizeLanguageCode(target)
        if (matchesNormalizedLanguage(normalizedLanguage, normalizedTarget)) {
            return true
        }

        val subtags = language.trim().lowercase()
            .replace('_', '-')
            .split('-', '.', '/', ' ')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (subtags.size <= 1) return false
        for (subtag in subtags.drop(1)) {
            if (subtag.length != 3) continue
            val normalizedSubtag = normalizeLanguageCode(subtag)
            if (matchesNormalizedLanguage(normalizedSubtag, normalizedTarget)) {
                return true
            }
        }
        return false
    }

    private fun matchesNormalizedLanguage(
        normalizedLanguage: String,
        normalizedTarget: String,
    ): Boolean {
        if (normalizedTarget == "pt") return normalizedLanguage == "pt"
        if (normalizedTarget == "es") return normalizedLanguage == "es"
        return normalizedLanguage == normalizedTarget ||
            normalizedLanguage.startsWith("$normalizedTarget-") ||
            normalizedLanguage.startsWith("${normalizedTarget}_")
    }

    fun detectTrackLanguageVariant(language: String?, name: String?, trackId: String?): String {
        val baseLang = normalizeLanguageCode(language ?: "")
        val haystack = listOfNotNull(name, language, trackId)
            .joinToString(" ")
            .lowercase()

        if (baseLang == "pt" || baseLang == "por") {
            val hasBrazilian = BRAZILIAN_TAGS.any { haystack.contains(it) }
            val hasEuropean = EUROPEAN_PT_TAGS.any { haystack.contains(it) }
            if (hasBrazilian && !hasEuropean) return "pt-br"
            if (hasEuropean && !hasBrazilian) return "pt"
            return baseLang
        }

        if (baseLang == "es" || baseLang == "spa") {
            val hasLatino = LATINO_TAGS.any { haystack.contains(it) }
            val hasCastilian = CASTILIAN_TAGS.any { haystack.contains(it) }
            if (hasLatino && !hasCastilian) return "es-419"
            if (hasCastilian && !hasLatino) return "es"
            return baseLang
        }

        if (baseLang == "ms" || baseLang == "msa" || baseLang == "may") {
            val hasIndonesian = INDONESIAN_TAGS.any { haystack.contains(it) }
            if (hasIndonesian) return "id"
            return baseLang
        }

        return baseLang
    }

    fun languageCodeToName(code: String): String {
        val normalized = normalizeLanguageCode(code)
        if (normalized == "none") return "none"
        if (normalized == "und" || normalized == "unknown" || normalized == "unk") return "unknown"
        return LANGUAGE_NAMES[normalized] ?: LANGUAGE_NAMES[normalized.substringBefore('-')] ?: normalized
    }

    fun languageCodeAppearsInHaystack(haystack: String, normalizedTarget: String): Boolean {
        if (normalizedTarget.isBlank()) return false
        var searchFrom = 0
        while (searchFrom <= haystack.length - normalizedTarget.length) {
            val matchIndex = haystack.indexOf(normalizedTarget, startIndex = searchFrom)
            if (matchIndex < 0) return false

            val before = matchIndex - 1
            val after = matchIndex + normalizedTarget.length
            val startsAtBoundary = before < 0 || !haystack[before].isLetterOrDigit()
            val endsAtBoundary = after >= haystack.length || !haystack[after].isLetterOrDigit()
            if (startsAtBoundary && endsAtBoundary) return true

            searchFrom = matchIndex + 1
        }
        return false
    }

    fun trackMatchesLanguage(
        name: String?,
        language: String?,
        trackId: String?,
        target: String,
    ): Boolean {
        if (matchesLanguageCode(language, target)) return true
        val normalizedTarget = normalizeLanguageCode(target)
        val targetName = languageCodeToName(target)
        val haystack = listOfNotNull(name, language, trackId)
            .joinToString(" ")
            .lowercase()
        return languageCodeAppearsInHaystack(haystack, normalizedTarget) ||
            (targetName.isNotBlank() && haystack.contains(targetName))
    }

    fun subtitleHasAnyTag(name: String?, language: String?, trackId: String?, tags: List<String>): Boolean {
        val haystack = listOfNotNull(name, language, trackId)
            .joinToString(" ")
            .lowercase()
        return tags.any { tag -> haystack.contains(tag) }
    }
}