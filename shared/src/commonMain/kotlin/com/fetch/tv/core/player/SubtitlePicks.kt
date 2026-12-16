package com.fetch.tv.core.player

import com.fetch.tv.data.remote.addon.SourcedSubtitle
import com.fetch.tv.domain.model.normalizeLanguageCode
import com.fetch.tv.ui.util.LANGUAGE_OVERRIDES
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * When subtitles turn on by themselves, as the Android TV's "Subtitles turn on" (#771).
 * - [AUTO]: forced ones only when the audio is in your subtitle language, full ones otherwise.
 * - [OFF]: nothing but forced ones.
 * - [ON]: always full subtitles in your language.
 */
enum class SubtitleAutoMode { AUTO, OFF, ON }

/**
 * A profile's subtitle choices, as its settings blob on the website carries the Android TV's
 * `player_settings`. Languages are as stored ("en", "pt-BR"); `device` is already resolved.
 */
data class SubtitlePreferences(
    /** The language subtitles are wanted in; null for none ("none"). */
    val primary: String?,
    /** A second choice, when the first has none. */
    val secondary: String? = null,
    val mode: SubtitleAutoMode = SubtitleAutoMode.AUTO,
    /** Forced subtitles (signs, lines in another language) when the full ones aren't wanted. */
    val useForced: Boolean = true,
    /** The player's list leaves out other languages. */
    val showOnlyPreferred: Boolean = false,
) {
    val targets: List<String> get() = listOfNotNull(primary, secondary).distinctBy(SubtitleLanguages::key)

    companion object {
        const val PLAYER_FEATURE = "player_settings"
        const val PRIMARY_KEY = "subtitle_preferred_language"
        const val SECONDARY_KEY = "subtitle_secondary_language"
        const val MODE_KEY = "subtitle_mode"
        const val USE_FORCED_KEY = "subtitle_use_forced_subtitles"
        const val SHOW_ONLY_PREFERRED_KEY = "subtitle_show_only_preferred_languages"

        /** The device's own language for "device", as the Android TV reads its settings. */
        fun from(settings: JsonObject, deviceLanguage: String): SubtitlePreferences {
            val player = (settings["features"] as? JsonObject)?.get(PLAYER_FEATURE) as? JsonObject
            fun value(key: String): JsonPrimitive? = (player?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
            fun language(key: String): String? = value(key)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

            var primary = language(PRIMARY_KEY) ?: "device"
            var secondary = language(SECONDARY_KEY)
            var useForced = value(USE_FORCED_KEY)?.booleanOrNull ?: true
            // The Android TV's old "Forced subtitles only" choice: forced ones on, the second choice moves up.
            if (primary.equals("forced", ignoreCase = true)) {
                useForced = true
                primary = secondary?.takeUnless { it.equals("forced", true) || it.equals("none", true) } ?: "device"
                secondary = null
            } else if (secondary.equals("forced", ignoreCase = true)) {
                useForced = true
                secondary = null
            }
            fun resolve(language: String): String? = when {
                language.equals("device", true) -> deviceLanguage
                language.equals("none", true) -> null
                else -> language
            }
            val resolvedPrimary = resolve(primary)
            val mode = when (value(MODE_KEY)?.contentOrNull?.uppercase()) {
                "OFF" -> SubtitleAutoMode.OFF
                "ON" -> SubtitleAutoMode.ON
                else -> SubtitleAutoMode.AUTO
            }
            return SubtitlePreferences(
                primary = resolvedPrimary,
                secondary = if (resolvedPrimary == null) null else secondary?.let(::resolve),
                mode = mode,
                useForced = useForced,
                showOnlyPreferred = value(SHOW_ONLY_PREFERRED_KEY)?.booleanOrNull ?: false,
            )
        }
    }
}

/** Language codes compared the way the player needs: "eng", "en" and "English" are one language; "pt-BR" isn't "pt". */
object SubtitleLanguages {
    fun key(language: String?): String? {
        val raw = language?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = raw.lowercase().replace('_', '-')
        val mapped = LANGUAGE_OVERRIDES[lower] ?: lower
        return normalizeLanguageCode(mapped)?.lowercase()
    }

    fun matches(language: String?, target: String?): Boolean {
        val a = key(language) ?: return false
        return a == key(target)
    }
}

/** One subtitle track in the playing file, as the player lists it. */
data class FileSubtitle(val id: Int, val language: String?, val forced: Boolean)

/** What the player does with subtitles once it knows what it has. */
sealed interface SubtitlePick {
    /** Nothing to decide yet: ask again when the addons have answered. */
    data object Wait : SubtitlePick

    /** No subtitles. */
    data object Off : SubtitlePick

    /** A track in the file. */
    data class File(val id: Int) : SubtitlePick

    /** An addon's subtitle, loaded from its link. */
    data class Addon(val subtitle: SourcedSubtitle) : SubtitlePick
}

/**
 * The Android TV player's automatic subtitle choice (PlayerRuntimeControllerTracks'
 * tryAutoSelectPreferredSubtitleFromAvailableTracks), for a player that holds the file's tracks
 * and the addons' subtitles.
 */
object SubtitlePicks {
    /**
     * The addons' subtitles for the player's list: one per link, your languages first in the
     * order you chose them, then the rest by language code, each language in the addons' order. With
     * "list only these languages" the rest are left out.
     */
    fun order(subtitles: List<SourcedSubtitle>, preferences: SubtitlePreferences): List<SourcedSubtitle> {
        val targets = preferences.targets
        val unique = subtitles.distinctBy { it.url }
        val rank = { s: SourcedSubtitle -> targets.indexOfFirst { SubtitleLanguages.matches(s.language, it) }.let { if (it < 0) targets.size else it } }
        val ranked = unique.withIndex().sortedWith(
            compareBy<IndexedValue<SourcedSubtitle>> { rank(it.value) }
                .thenBy { if (rank(it.value) < targets.size) "" else SubtitleLanguages.key(it.value.language) ?: "~" }
                .thenBy { it.index },
        ).map { it.value }
        return if (preferences.showOnlyPreferred && targets.isNotEmpty()) ranked.filter { rank(it) < targets.size } else ranked
    }

    /**
     * What to show: [fileSubtitles] and [audioLanguage] from the playing file, [addonSubtitles]
     * as answered so far ([addonsLoaded] once every addon has).
     */
    fun pick(
        preferences: SubtitlePreferences,
        fileSubtitles: List<FileSubtitle>,
        audioLanguage: String?,
        addonSubtitles: List<SourcedSubtitle>,
        addonsLoaded: Boolean,
    ): SubtitlePick {
        val targets = preferences.targets
        val primary = targets.firstOrNull()
        // Forced subtitles only: the audio is already in your language, or Off asks for no more.
        // On always wants full ones (Android's forcedOnlyForMatchingAudio).
        val forcedOnly = preferences.useForced && preferences.mode != SubtitleAutoMode.ON && when {
            primary != null && SubtitleLanguages.matches(audioLanguage, primary) -> true
            preferences.mode == SubtitleAutoMode.OFF -> true
            else -> false
        }
        if (forcedOnly) {
            val language = if (primary != null && SubtitleLanguages.matches(audioLanguage, primary)) primary else audioLanguage
            val forced = fileSubtitles.firstOrNull { it.forced && language != null && SubtitleLanguages.matches(it.language, language) }
                ?: fileSubtitles.firstOrNull { it.forced && it.language == null }
            return forced?.let { SubtitlePick.File(it.id) } ?: SubtitlePick.Off
        }
        val wanted = when {
            preferences.mode == SubtitleAutoMode.OFF -> emptyList()
            primary != null -> targets
            // On with no language of yours: subtitles in the audio's language.
            preferences.mode == SubtitleAutoMode.ON && audioLanguage != null -> listOf(audioLanguage)
            else -> emptyList()
        }
        if (wanted.isEmpty()) return SubtitlePick.Off
        for ((position, target) in wanted.withIndex()) {
            val file = fileSubtitles.firstOrNull { !it.forced && SubtitleLanguages.matches(it.language, target) }
            val addon = addonSubtitles.firstOrNull { SubtitleLanguages.matches(it.language, target) }
            when {
                // The file's own track in your first language wins.
                file != null && position == 0 -> return SubtitlePick.File(file.id)
                addon != null && position == 0 -> return SubtitlePick.Addon(addon)
                // Nothing in your first language yet: an addon still answering may have it.
                position == 0 && !addonsLoaded -> return SubtitlePick.Wait
                file != null -> return SubtitlePick.File(file.id)
                addon != null -> return SubtitlePick.Addon(addon)
            }
        }
        return if (addonsLoaded) SubtitlePick.Off else SubtitlePick.Wait
    }
}
