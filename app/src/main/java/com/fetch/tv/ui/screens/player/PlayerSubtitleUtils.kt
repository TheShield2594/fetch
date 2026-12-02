@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import com.fetch.tv.ui.util.LANGUAGE_OVERRIDES
import com.fetch.tv.ui.util.resolveLanguageNameAlias

internal object PlayerSubtitleUtils {
    fun normalizeLanguageCode(lang: String): String {
        val code = lang.trim().lowercase()
        if (code.isBlank()) return ""

        val normalizedCode = code.replace('_', '-')
        val tokenized = normalizedCode
            .replace('-', ' ')
            .replace('.', ' ')
            .replace('/', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()

        fun containsAny(vararg values: String): Boolean = values.any { value ->
            tokenized.contains(value)
        }

        if (containsAny("portuguese", "portugues")) {
            if (containsAny("brazil", "brasil", "brazilian", "brasileiro", "pt br", "ptbr", "pob", "(br)")) {
                return "pt-br"
            }
            if (containsAny("portugal", "european", "europeu", "iberian", "pt pt", "ptpt")) {
                return "pt"
            }
            return "pt"
        }

        if (containsAny("spanish", "espanol", "español", "castellano")) {
            // "la" only as a whole word: "castellano" contains "la" and is Castilian, not Latin American (#721).
            val hasLaWord = tokenized.split(' ', '(', ')', '[', ']', ',').any { it == "la" }
            if (hasLaWord || containsAny("latin", "latino", "latinoamerica", "latinoamericano", "lat am", "latam", "es 419", "es419", "(419)")) {
                return "es-419"
            }
            return "es"
        }

        if (containsAny("bahasa indonesia", "indonesian", "indonesia")) {
            return "id"
        }
        if (containsAny("bahasa malaysia", "bahasa melayu", "malaysian")) {
            return "ms"
        }

        if (containsAny("hbs")) {
            stripPrefixAndNormalizeLanguageCode(tokenized, "hbs")?.let { return it }
        }

        resolveLanguageNameAlias(tokenized)?.let { return it }

        // LANGUAGE_OVERRIDES uses pt-BR (mixed case) — normalize to lowercase for consistency
        return LANGUAGE_OVERRIDES[code]?.lowercase()
            ?: LANGUAGE_OVERRIDES[normalizedCode]?.lowercase()
            ?: normalizedCode
    }

    private fun stripPrefixAndNormalizeLanguageCode(language: String, prefix: String): String? {
        val stripped = language.replace(prefix,"").trim()
        return LANGUAGE_OVERRIDES[stripped]?.lowercase()
    }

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
        if (subtags.size <= 1) {
            return false
        }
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
        normalizedTarget: String
    ): Boolean {
        // Exact regional targets: "pt" should not match "pt-br", "es" should not match "es-419"
        if (normalizedTarget == "pt") {
            return normalizedLanguage == "pt"
        }
        if (normalizedTarget == "es") {
            return normalizedLanguage == "es"
        }
        return normalizedLanguage == normalizedTarget ||
            normalizedLanguage.startsWith("$normalizedTarget-") ||
            normalizedLanguage.startsWith("${normalizedTarget}_")
    }

    /**
     * Detects the regional variant of an embedded subtitle track by inspecting
     * its name, language, and trackId fields. Returns a normalized language key
     * that preserves the accent (e.g. "pt-br", "es-419") when detectable,
     * or falls back to the base language code.
     */
    fun detectTrackLanguageVariant(language: String?, name: String?, trackId: String?): String {
        val baseLang = normalizeLanguageCode(language ?: "")
        val haystack = listOfNotNull(name, language, trackId)
            .joinToString(" ")
            .lowercase()

        // Portuguese: detect Brazilian vs European from tags
        if (baseLang == "pt" || baseLang == "por") {
            val hasBrazilian = BRAZILIAN_TAGS.any { haystack.contains(it) }
            val hasEuropean = EUROPEAN_PT_TAGS.any { haystack.contains(it) }
            if (hasBrazilian && !hasEuropean) return "pt-br"
            if (hasEuropean && !hasBrazilian) return "pt"
            return baseLang
        }

        // Spanish: detect Latin American from tags
        if (baseLang == "es" || baseLang == "spa") {
            val hasLatino = LATINO_TAGS.any { haystack.contains(it) }
            val hasCastilian = CASTILIAN_TAGS.any { haystack.contains(it) }
            if (hasLatino && !hasCastilian) return "es-419"
            if (hasCastilian && !hasLatino) return "es"
            return baseLang
        }

        // Chinese: detect Simplified vs Traditional from script tags in the title (#721).
        if (baseLang == "zh") {
            // Latin tags must be whole words ("chs" must not hit inside another word); CJK tags are substrings.
            fun hasTag(tag: String) = if (tag.all { it.code < 128 }) containsWholeWord(haystack, tag) else haystack.contains(tag)
            val hasTraditional = TRADITIONAL_CHINESE_TAGS.any(::hasTag)
            val hasSimplified = SIMPLIFIED_CHINESE_TAGS.any(::hasTag)
            if (hasTraditional && !hasSimplified) return "zh-tw"
            if (hasSimplified && !hasTraditional) return "zh-cn"
            return baseLang
        }

        if (baseLang == "ms" || baseLang == "msa" || baseLang == "may") {
            val hasIndonesian = INDONESIAN_TAGS.any { haystack.contains(it) }
            if (hasIndonesian) return "id"
            return baseLang
        }

        return baseLang
    }

    internal val BRAZILIAN_TAGS = listOf(
        "pt-br", "pt_br", "pob", "brazilian", "brazil", "brasil", "brasileiro", " br", "(br)"
    )
    internal val EUROPEAN_PT_TAGS = listOf(
        "pt-pt", "pt_pt", "iberian", "european", "portugal", "europeu", " eu", "(eu)"
    )
    internal val LATINO_TAGS = listOf(
        "es-419", "es_419", "es-la", "es-lat", "latino", "latinoamerica",
        "latinoamericano", "latam", "lat am", "latin america"
    )
    internal val CASTILIAN_TAGS = listOf(
        "es-es", "es_es", "castilian", "castellano", "spain", "españa", "espana", "iberian"
    )
    internal val SIMPLIFIED_CHINESE_TAGS = listOf(
        "hans", "chs", "simplified", "简", "簡體", "簡体", "zh-cn", "zh_cn"
    )
    internal val TRADITIONAL_CHINESE_TAGS = listOf(
        "hant", "cht", "traditional", "繁", "zh-tw", "zh_tw", "zh-hk", "zh_hk", "big5"
    )

    /** A track or addon language tag that says nothing about the language (missing, `und`, ...). */
    fun isUndeterminedLanguageTag(language: String?): Boolean {
        val code = language?.trim()?.lowercase().orEmpty()
        return code.isEmpty() || code in UNDETERMINED_LANGUAGE_TAGS
    }

    private val UNDETERMINED_LANGUAGE_TAGS = setOf("und", "unk", "unknown", "mul", "mis", "zxx", "none")

    /** True when [needle] occurs in [haystack] as a whole word (not inside a longer word or token). */
    fun containsWholeWord(haystack: String, needle: String): Boolean {
        if (needle.isBlank()) return false
        var searchFrom = 0
        while (searchFrom <= haystack.length - needle.length) {
            val matchIndex = haystack.indexOf(needle, startIndex = searchFrom)
            if (matchIndex < 0) return false
            val before = matchIndex - 1
            val after = matchIndex + needle.length
            val startsAtBoundary = before < 0 || !haystack[before].isLetterOrDigit()
            val endsAtBoundary = after >= haystack.length || !haystack[after].isLetterOrDigit()
            if (startsAtBoundary && endsAtBoundary) return true
            searchFrom = matchIndex + 1
        }
        return false
    }

    internal val INDONESIAN_TAGS = listOf(
        "indonesia", "indonesian", "bahasa indonesia"
    )

    /**
     * Whether a track's codec / MIME names ASS or SSA: Media3 `text/x-ssa`, Matroska `S_TEXT/ASS`,
     * mpv `ass`, or the "SSA" label the track list shows. Comma-separated codec lists are split.
     * Matching whole tokens only, so a title or codec like "Classic" or "bass" never counts (#718).
     */
    fun isAssCodec(codec: String?): Boolean {
        if (codec.isNullOrBlank()) return false
        return codec.split(',').any { part ->
            val token = part.trim().lowercase()
            token == "ass" || token == "ssa" ||
                token == MimeTypes.TEXT_SSA ||
                token == "s_text/ass" || token == "s_text/ssa" ||
                token.endsWith("/x-ssa") || token.endsWith("/x-ass")
        }
    }

    /** Whether a subtitle URL's path (not its host or query) ends in `.ass` / `.ssa` (#718). */
    fun isAssSubtitleUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return mimeTypeFromUrl(url) == MimeTypes.TEXT_SSA
    }

    /**
     * Whether an addon subtitle is ASS/SSA: by its URL's extension, or because its body or
     * Content-Type showed it is one ([assUrlsByContent], #951).
     */
    fun isAssAddonSubtitle(url: String?, assUrlsByContent: Set<String>): Boolean =
        !url.isNullOrBlank() && (isAssSubtitleUrl(url) || url in assUrlsByContent)

    /**
     * The one rule for "the selected subtitle is ASS/SSA" (#951), used by the subtitle panel, the
     * ExoPlayer subtitle view and the mpv view, each with the selection it can see: the codecs of
     * the selected embedded tracks, and the selected addon subtitle's URL.
     */
    fun isSelectedSubtitleAss(
        selectedTrackCodecs: List<String?>,
        selectedAddonUrl: String?,
        assUrlsByContent: Set<String>
    ): Boolean = selectedTrackCodecs.any { isAssCodec(it) } || isAssAddonSubtitle(selectedAddonUrl, assUrlsByContent)

    fun mimeTypeFromUrl(url: String): String {
        val normalizedPath = url
            .substringBefore('#')
            .substringBefore('?')
            .trimEnd('/')
            .lowercase()

        return when {
            normalizedPath.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            normalizedPath.endsWith(".vtt") || normalizedPath.endsWith(".webvtt") -> MimeTypes.TEXT_VTT
            normalizedPath.endsWith(".ass") || normalizedPath.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            normalizedPath.endsWith(".ttml") || normalizedPath.endsWith(".dfxp") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    /** Whether a response's `Content-Type` names ASS/SSA (#951). Parameters such as charset are ignored. */
    fun isAssContentType(contentType: String?): Boolean {
        val type = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return type in ASS_CONTENT_TYPES
    }

    private val ASS_CONTENT_TYPES = setOf(
        "text/x-ssa", "text/x-ass", "text/ssa", "text/ass",
        "application/x-ssa", "application/x-ass", "application/ssa", "application/ass"
    )

    /**
     * The type to parse a downloaded subtitle as: what its body shows, else ASS when the server's
     * Content-Type said so (#951), else the URL's extension.
     */
    fun resolveSubtitleMimeType(rawText: String, sourceUrl: String, contentTypeSaysAss: Boolean): String =
        sniffSubtitleMimeTypeFromContent(rawText)
            ?: if (contentTypeSaysAss) MimeTypes.TEXT_SSA else mimeTypeFromUrl(sourceUrl)

    /**
     * Sniffs subtitle format from body content, falling back to [mimeTypeFromUrl] when ambiguous.
     * Addon URLs often omit extensions (`/download/12345`), so URL-only mime is frequently wrong.
     */
    fun sniffSubtitleMimeType(rawText: String, sourceUrl: String = ""): String =
        sniffSubtitleMimeTypeFromContent(rawText) ?: mimeTypeFromUrl(sourceUrl)

    /** The subtitle format the body itself shows; null when it is empty or ambiguous. */
    fun sniffSubtitleMimeTypeFromContent(rawText: String): String? {
        val text = rawText.replace("\uFEFF", "").trimStart()
        if (text.isEmpty()) return null

        if (text.startsWith("WEBVTT", ignoreCase = true)) {
            return MimeTypes.TEXT_VTT
        }

        val head = text.take(4_000)
        if (
            head.startsWith("[Script Info]", ignoreCase = true) ||
            head.contains("[V4+ Styles]", ignoreCase = true) ||
            head.contains("[V4 Styles]", ignoreCase = true) ||
            Regex("""(?im)^\s*Dialogue:""").containsMatchIn(head)
        ) {
            return MimeTypes.TEXT_SSA
        }

        val lowerHead = head.lowercase()
        if (
            (lowerHead.startsWith("<?xml") || lowerHead.contains("<tt ")) &&
            (lowerHead.contains("ttml") || lowerHead.contains(":tt") || lowerHead.contains("<tt "))
        ) {
            return MimeTypes.APPLICATION_TTML
        }

        // SRT: optional index line + HH:MM:SS,mmm --> HH:MM:SS,mmm
        if (
            Regex(
                """(?m)^\d+\s*\r?\n\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}"""
            ).containsMatchIn(text.take(800)) ||
            Regex(
                """(?m)^\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}\s*-->\s*\d{1,2}:\d{2}:\d{2}[,.]\d{1,3}"""
            ).containsMatchIn(text.take(400))
        ) {
            return MimeTypes.APPLICATION_SUBRIP
        }

        return null
    }

    /**
     * Ordered mime candidates for robust sidecar parsing: sniffed content first, then URL hint,
     * then common text formats.
     */
    fun sidecarMimeCandidates(rawText: String, sourceUrl: String): List<String> {
        val sniffed = sniffSubtitleMimeType(rawText, sourceUrl)
        val fromUrl = mimeTypeFromUrl(sourceUrl)
        return linkedSetOf(
            sniffed,
            fromUrl,
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_VTT,
            MimeTypes.TEXT_SSA,
            MimeTypes.APPLICATION_TTML
        ).toList()
    }

    /**
     * Merges simultaneously active unpositioned text cues into a single multi-line cue
     * to prevent Media3 SubtitlePainter from drawing colliding lines on top of each other.
     */
    fun mergeOverlappingCues(cues: List<Cue>): List<Cue> {
        if (cues.size <= 1) return cues
        val unpositioned = cues.filter { it.bitmap == null && it.line == Cue.DIMEN_UNSET }
        if (unpositioned.size <= 1) return cues
        if (unpositioned.size < cues.size) {
            val positioned = cues.filterNot { it.bitmap == null && it.line == Cue.DIMEN_UNSET }
            return positioned + mergeOverlappingCues(unpositioned)
        }
        val validTexts = cues.mapNotNull { it.text }.filter { it.isNotBlank() }
        if (validTexts.isEmpty()) return emptyList()

        val hasSpanned = validTexts.any { it is Spanned }
        val mergedText: CharSequence = if (hasSpanned) {
            val builder = SpannableStringBuilder()
            for (i in validTexts.indices) {
                if (i > 0) builder.append('\n')
                builder.append(validTexts[i])
            }
            builder
        } else {
            validTexts.distinct().joinToString("\n")
        }
        return listOf(cues[0].buildUpon().setText(mergedText).build())
    }

    fun normalizeBottomCuePosition(cue: Cue): Cue {
        if (cue.bitmap != null || cue.verticalType != Cue.TYPE_UNSET || cue.line == Cue.DIMEN_UNSET) {
            return cue
        }
        val placedAwayFromBottom = when (cue.lineType) {
            Cue.LINE_TYPE_FRACTION -> cue.line < BOTTOM_CUE_LINE_FRACTION
            Cue.LINE_TYPE_NUMBER -> cue.line >= 0f
            else -> false
        }
        if (placedAwayFromBottom) return cue
        return cue.buildUpon()
            .setLine(Cue.DIMEN_UNSET, Cue.TYPE_UNSET)
            .setLineAnchor(Cue.TYPE_UNSET)
            .build()
    }

    private const val BOTTOM_CUE_LINE_FRACTION = 0.6f
}

/** When libass or mpv draws the subtitle, its own ASS styling wins and the style controls are locked. */
internal object SubtitleStyleLock {
    /**
     * Locked when the subtitle playing now, or the panel's selected option, is ASS/SSA (#951). The
     * live selection always counts: tracks can change while the panel is open, so an option from
     * the panel's snapshot can share an index with a different track that is playing.
     */
    fun isLockedByAss(
        useLibass: Boolean,
        isUsingMpv: Boolean,
        optionCodec: String?,
        optionAddonUrl: String?,
        liveCodec: String?,
        liveAddonUrl: String?,
        assUrlsByContent: Set<String>
    ): Boolean {
        if (!useLibass && !isUsingMpv) return false
        val optionIsAss = PlayerSubtitleUtils.isSelectedSubtitleAss(listOf(optionCodec), optionAddonUrl, assUrlsByContent)
        val liveIsAss = PlayerSubtitleUtils.isSelectedSubtitleAss(listOf(liveCodec), liveAddonUrl, assUrlsByContent)
        return optionIsAss || liveIsAss
    }
}
