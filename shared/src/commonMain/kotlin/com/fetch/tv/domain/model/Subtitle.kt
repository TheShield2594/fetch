package com.fetch.tv.domain.model

import androidx.compose.runtime.Immutable
import com.fetch.tv.ui.util.languageCodeToName

@Immutable
data class Subtitle(
    val id: String,
    val url: String,
    val lang: String,
    val addonName: String,
    val addonLogo: String?,
    val isStreamProvided: Boolean = false,
    val headers: Map<String, String>? = null,
    /** The release the addon says the file was timed for, when it says (#774). */
    val releaseName: String? = null,
    /** Subtitles for the deaf and hard of hearing, as the addon flagged them or named them (#774). */
    val hearingImpaired: Boolean = false
) {
    fun getDisplayLanguage(): String = languageCodeToName(lang)

    companion object {
        fun languageCodeToName(code: String): String = com.fetch.tv.ui.util.languageCodeToName(code)

        private val SDH_NAME = Regex("""(?i)(?<![a-z])(sdh|cc)(?![a-z])|hearing[ _-]?impaired""")

        /**
         * A release name from an addon's subtitle fields, kept only when it says more than the
         * language does. [candidates] are the fields in order of preference.
         */
        fun releaseNameFrom(lang: String?, vararg candidates: String?): String? {
            val languageName = lang?.takeIf { it.isNotBlank() }?.let(::languageCodeToName)
            return candidates.asSequence()
                .mapNotNull { it?.trim()?.takeIf { text -> text.isNotEmpty() } }
                .firstOrNull { text ->
                    !text.equals(lang, ignoreCase = true) && !text.equals(languageName, ignoreCase = true)
                }
        }

        /** Whether an addon flagged a subtitle hearing-impaired, or any of its name fields says SDH. */
        fun isHearingImpaired(flag: Boolean?, vararg names: String?): Boolean =
            flag == true || names.any { it != null && SDH_NAME.containsMatchIn(it) }
    }
}
