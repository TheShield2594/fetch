package com.fetch.tv.kit

import com.fetch.tv.core.player.AudioLanguagePreference
import com.fetch.tv.core.player.AutoPlayPattern
import com.fetch.tv.core.player.PlayerControlSettings
import com.fetch.tv.core.player.StreamAutoPlaySettings
import com.fetch.tv.data.local.StreamAutoPlayMode

/**
 * The profile's "Auto stream selection", as the Android TV's Playback settings show it (synced
 * from the website, the Android TV's defaults while unpaired). Saved with
 * [FetchKit.saveAutoPlaySettings].
 */
data class AutoPlaySettingsSummary(
    /** "manual", "first", "best" or "regex" ([MANUAL], [FIRST], [BEST], [REGEX]). */
    val mode: String,
    val regex: String,
    /** The addons Play may pick from; empty for every installed addon. */
    val selectedAddons: List<String>,
    /** One of [timeoutChoices]; [UNLIMITED] waits for every addon. */
    val timeoutSeconds: Int,
    /** Best match starts a good enough source without waiting for every addon. */
    val startEarly: Boolean,
) {
    /** The pattern runs (RE2, as on the other apps); false for a blank or broken one, which Play then ignores. */
    val regexUsable: Boolean get() = AutoPlayPattern.compile(regex) != null

    internal fun toSettings() = StreamAutoPlaySettings(
        mode = modeOf(mode),
        regex = regex.trim(),
        selectedAddons = selectedAddons.toSet(),
        timeoutSeconds = StreamAutoPlaySettings.timeoutFromStored(timeoutSeconds),
        startEarly = startEarly,
    )

    companion object {
        const val MANUAL = "manual"
        const val FIRST = "first"
        const val BEST = "best"
        const val REGEX = "regex"
        const val UNLIMITED = StreamAutoPlaySettings.UNLIMITED

        /** The Android TV's presets for the pattern, by their English names ([FetchKit.autoPlayRegexPresets]). */
        internal val regexPresets: List<RegexPresetSummary> get() = listOf(
            RegexPresetSummary("Any 1080p+", "(2160p|4k|1080p)"),
            RegexPresetSummary("4K / Remux", "(2160p|4k|remux)"),
            RegexPresetSummary("1080p standard", "(1080p|full\\s*hd)"),
            RegexPresetSummary("720p / smaller", "(720p|webrip|web-dl)"),
            RegexPresetSummary("WEB sources", "(web[-\\s]?dl|webrip)"),
            RegexPresetSummary("BluRay quality", "(bluray|b[dr]rip|remux)"),
            RegexPresetSummary("HEVC / x265", "(hevc|x265|h\\.265)"),
            RegexPresetSummary("AVC / x264", "(x264|h\\.264|avc)"),
            RegexPresetSummary("HDR / Dolby Vision", "(hdr|hdr10\\+?|dv|dolby\\s*vision)"),
            RegexPresetSummary("Dolby Atmos / DTS", "(atmos|truehd|dts[-\\s]?hd|dtsx?)"),
            RegexPresetSummary("English", "(\\beng\\b|english)"),
            RegexPresetSummary("No CAM/TS", "^(?!.*\\b(cam|hdcam|ts|telesync)\\b).*$"),
            RegexPresetSummary("No REMUX/HDR", "(?is)^(?!.*\\b(hdr|hdr10|dv|dolby|vision|hevc|remux|2160p)\\b).+$"),
        )

        internal fun of(settings: StreamAutoPlaySettings) = AutoPlaySettingsSummary(
            mode = when (settings.mode) {
                StreamAutoPlayMode.MANUAL -> MANUAL
                StreamAutoPlayMode.FIRST_STREAM -> FIRST
                StreamAutoPlayMode.BEST_MATCH -> BEST
                StreamAutoPlayMode.REGEX_MATCH -> REGEX
            },
            regex = settings.regex,
            selectedAddons = settings.selectedAddons.sorted(),
            timeoutSeconds = settings.timeoutSeconds,
            startEarly = settings.startEarly,
        )

        private fun modeOf(mode: String) = when (mode) {
            MANUAL -> StreamAutoPlayMode.MANUAL
            FIRST -> StreamAutoPlayMode.FIRST_STREAM
            REGEX -> StreamAutoPlayMode.REGEX_MATCH
            else -> StreamAutoPlayMode.BEST_MATCH
        }
    }
}

/** One of the Android TV's ready-made patterns: its English [name] and the [pattern]. */
class RegexPresetSummary(val name: String, val pattern: String)

/**
 * What Play does with the answers so far ([FetchKit.autoPlayDecision]): play [source] now, keep
 * [waiting], or neither, when the sources list should show. [note] says why when it isn't the
 * profile's mode that picked it ("Same release as last episode").
 */
class AutoPlayDecisionSummary(
    val source: StreamSummary?,
    val note: String?,
    val waiting: Boolean,
)

/**
 * How the player's controls behave and which audio it asks for: the profile's synced settings
 * (the Android TV's `player_settings`), its defaults while unpaired. Saved with
 * [FetchKit.savePlayerControls].
 */
data class PlayerControlsSummary(
    val seekBackSeconds: Int,
    val seekForwardSeconds: Int,
    val controlsAutoHideSeconds: Int,
    val seekFeedbackLingerMs: Int,
    /** "device", "default", "original" or a language code ("en", "pt-br"). */
    val preferredAudioLanguage: String,
    /** A language code, or null for none. */
    val secondaryAudioLanguage: String?,
) {
    internal fun toSettings() = PlayerControlSettings(
        seekBackSeconds = seekBackSeconds,
        seekForwardSeconds = seekForwardSeconds,
        controlsAutoHideSeconds = controlsAutoHideSeconds,
        seekFeedbackLingerMs = seekFeedbackLingerMs,
        preferredAudioLanguage = preferredAudioLanguage,
        secondaryAudioLanguage = secondaryAudioLanguage,
    )

    /**
     * The audio languages to ask the player for, best first, as the Android TV resolves them
     * ([AudioLanguagePreference]): [deviceLanguages] are this Apple TV's ("en", "fr"), and
     * [originalLanguage] the title's original one when known. Empty: the file's default track.
     */
    fun audioLanguages(deviceLanguages: List<String>, originalLanguage: String?): List<String> =
        AudioLanguagePreference.resolve(preferredAudioLanguage, secondaryAudioLanguage, deviceLanguages, originalLanguage)

    companion object {
        const val AUDIO_DEVICE = AudioLanguagePreference.DEVICE
        const val AUDIO_DEFAULT = AudioLanguagePreference.DEFAULT
        const val AUDIO_ORIGINAL = AudioLanguagePreference.ORIGINAL

        internal fun of(settings: PlayerControlSettings) = PlayerControlsSummary(
            seekBackSeconds = settings.seekBackSeconds,
            seekForwardSeconds = settings.seekForwardSeconds,
            controlsAutoHideSeconds = settings.controlsAutoHideSeconds,
            seekFeedbackLingerMs = settings.seekFeedbackLingerMs,
            preferredAudioLanguage = settings.preferredAudioLanguage,
            secondaryAudioLanguage = settings.secondaryAudioLanguage,
        )
    }
}
