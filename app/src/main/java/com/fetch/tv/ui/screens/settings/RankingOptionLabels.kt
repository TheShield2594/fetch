package com.fetch.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.core.streams.ranking.AudioFormat
import com.fetch.tv.core.streams.ranking.ReleaseSource
import com.fetch.tv.core.streams.ranking.StreamLanguage
import java.util.Locale

/*
 * The ranking options' names as the TV shows them (#888). The shared enums' `label` is English
 * and is also what addon text is matched against, so the TV maps each value to its own name here
 * instead of showing `label`.
 */

/** The language's name in the app's language, from the platform's locale data. */
@Composable
internal fun StreamLanguage.localizedLabel(): String {
    val appLocale = LocalConfiguration.current.locales[0]
    val name = when (this) {
        StreamLanguage.MULTI -> return stringResource(R.string.ranking_language_multi)
        // "Latino" in release names is Latin American Spanish dubbing.
        StreamLanguage.LATINO -> Locale.forLanguageTag("es-419").getDisplayName(appLocale)
        else -> Locale.forLanguageTag(code).getDisplayLanguage(appLocale)
    }
    // A code the platform has no name for comes back unchanged: fall back to the English name.
    if (name.isBlank() || name.equals(code, ignoreCase = true)) return label
    return name.replaceFirstChar { it.titlecase(appLocale) }
}

/** Release types are scene tags, written the same in every language. */
@Composable
internal fun ReleaseSource.localizedLabel(): String = stringResource(
    when (this) {
        ReleaseSource.REMUX -> R.string.ranking_source_remux
        ReleaseSource.BLURAY -> R.string.ranking_source_bluray
        ReleaseSource.WEB_DL -> R.string.ranking_source_web_dl
        ReleaseSource.WEBRIP -> R.string.ranking_source_webrip
        ReleaseSource.HDTV -> R.string.ranking_source_hdtv
        ReleaseSource.DVD -> R.string.ranking_source_dvd
        ReleaseSource.TELESYNC -> R.string.ranking_source_telesync
        ReleaseSource.CAM -> R.string.ranking_source_cam
        ReleaseSource.UNKNOWN -> R.string.type_unknown
    }
)

/** Audio formats are trade names, written the same in every language. */
@Composable
internal fun AudioFormat.localizedLabel(): String = stringResource(
    when (this) {
        AudioFormat.TRUEHD -> R.string.ranking_audio_truehd
        AudioFormat.DTS_HD_MA -> R.string.ranking_audio_dts_hd_ma
        AudioFormat.DTS_X -> R.string.ranking_audio_dts_x
        AudioFormat.DTS -> R.string.ranking_audio_dts
        AudioFormat.EAC3 -> R.string.ranking_audio_eac3
        AudioFormat.AC3 -> R.string.ranking_audio_ac3
        AudioFormat.FLAC -> R.string.ranking_audio_flac
        AudioFormat.OPUS -> R.string.ranking_audio_opus
        AudioFormat.AAC -> R.string.ranking_audio_aac
        AudioFormat.MP3 -> R.string.ranking_audio_mp3
    }
)
