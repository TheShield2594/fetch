package com.fetch.desktop.ui

import androidx.compose.ui.input.key.key
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.data.HwDec
import com.fetch.desktop.data.AssOverride
import com.fetch.desktop.data.AudioChannels
import com.fetch.desktop.data.VideoFit
import com.fetch.desktop.skip.IntroDbClient
import com.fetch.desktop.data.SubtitleMode
import com.fetch.desktop.player.ExternalPlayer
import com.fetch.desktop.player.embedded.LibMpv
import com.fetch.desktop.skip.SegmentType
import androidx.compose.runtime.produceState
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

// Settings › Playback: Player, Up Next, Audio, Subtitles and Skip Segments.


/**
 * The Default Player row, the same on Player and on Essential's Playback basics: where streams
 * play, and a warning when mpv or libmpv is missing.
 */
@Composable
fun DefaultPlayerChoice(state: AppState) {
    val p = state.settings.player
    val mpv = rememberMpvPath()
    val libmpv = remember { LibMpv.available }
    SettingsChoice(
        "Default Player",
        when {
            p.askPlayer -> "Fetch asks each time you press Play."
            p.builtInPlayer && !libmpv -> "libmpv isn't installed (sudo apt install libmpv2), so mpv's window is used."
            p.builtInPlayer -> "Inside Fetch's window, with Fetch's controls."
            mpv == null -> "Checking…"
            else -> mpv.path?.let { tr("mpv (%1\$s), in its own window.", it) }
                ?: "mpv isn't installed, so streams open in your default video player. Install mpv for resume, Continue Watching, subtitles and Up Next."
        },
        if (p.askPlayer) null else p.builtInPlayer,
        listOf(DropdownOption<Boolean?>(false, "mpv window"), DropdownOption<Boolean?>(true, "Built-in (beta)"), DropdownOption<Boolean?>(null, "Ask every time"))
    ) { v -> state.updatePlayerSettings { it.copy(builtInPlayer = v ?: it.builtInPlayer, askPlayer = v == null) } }
}

/** Where mpv is ([path], null when it isn't installed), looked up on the PATH off the UI thread. */
internal class MpvLookup(val path: String?)

/** Null until the PATH has been searched for mpv. */
@Composable
internal fun rememberMpvPath(): MpvLookup? {
    val found by produceState<MpvLookup?>(null) {
        value = withContext(Dispatchers.IO) { MpvLookup(ExternalPlayer.findMpv()) }
    }
    return found
}

@Composable
internal fun PlayerPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Player", subtitle = "Fetch plays streams with mpv.")
    SettingsSection(null) {
        DefaultPlayerChoice(state)
        SettingsToggle("Start in fullscreen", "In the built-in player and in mpv's window.", p.fullscreen) { v -> state.updatePlayerSettings { it.copy(fullscreen = v) } }
    }
    SettingsSection("Player interface") {
        SettingsToggle("Pause overlay", "The title, episode and synopsis after a few seconds paused (built-in player).", p.pauseOverlay) { v ->
            state.updatePlayerSettings { it.copy(pauseOverlay = v) }
        }
        ContentWarningsSetting(state)
    }
    SettingsSection("Buffer") {
        SettingsChoice(
            "Cache size",
            "How much of the stream mpv reads ahead. More smooths out slow servers; it uses memory.",
            p.cacheMb,
            listOf<Int?>(null, 150, 300, 600, 1200).map { DropdownOption(it, it?.let { mb -> "$mb MB" } ?: "Default") }
        ) { v -> state.updatePlayerSettings { it.copy(cacheMb = v) } }
    }
    SettingsSection("Advanced") {
        TextRow(
            "Extra mpv options",
            "Added to every playback, for example --sub-font=\"Noto Sans\" --no-sub-ass. Fetch says when the built-in player doesn't take one.",
            p.extraMpvArgs
        ) { v -> state.updatePlayerSettings { it.copy(extraMpvArgs = v) } }
        StatsHudSetting(state)
    }
}

/** Playback › Video (#899): how the picture is decoded, drawn and fitted, as the TV's Video page. */
@Composable
internal fun VideoPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Video", subtitle = "Decoding, drawing and how the picture fills the screen.")
    SettingsSection(null) {
        val libmpv = remember { LibMpv.available }
        if (p.builtInPlayer && libmpv) {
            SettingsToggle(
                "Draw with the graphics card",
                if (p.builtInGpu) "OpenGL: smooth scaling and HDR tone mapping. Without a graphics card Fetch draws in software. Turn off if video shows black or glitches."
                else "Software drawing: works everywhere, but heavy for 4K, and HDR isn't tone-mapped.",
                p.builtInGpu
            ) { v -> state.updatePlayerSettings { it.copy(builtInGpu = v) } }
        }
        SettingsChoice(
            "Hardware Decoding",
            "How mpv uses the graphics card to decode video.",
            p.hwdec,
            HwDec.entries.map { DropdownOption(it, it.label) }
        ) { v -> state.updatePlayerSettings { it.copy(hwdec = v) } }
        SettingsChoice(
            "Picture",
            "How the video fills the screen. The built-in player can change it while playing.",
            p.videoFit,
            VideoFit.entries.map { DropdownOption(it, it.label) }
        ) { v -> state.updatePlayerSettings { it.copy(videoFit = v) } }
        SettingsToggle(
            "Match frame rate",
            "Time each frame to your display's refresh, so films don't judder. Audio is resampled slightly to keep up.",
            p.matchFrameRate
        ) { v -> state.updatePlayerSettings { it.copy(matchFrameRate = v) } }
    }
}

@Composable
internal fun UpNextPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Up Next", subtitle = "Next episode autoplay.")
    SettingsSection(null) {
        SettingsToggle(
            "Autoplay next episode",
            "Start the next episode's best match at the threshold below in the built-in player, at the end in mpv's window. Closing mpv early never does.",
            p.autoplayNextEpisode
        ) { v -> state.updatePlayerSettings { it.copy(autoplayNextEpisode = v) } }
        if (p.autoplayNextEpisode) {
            SettingsToggle("Are you still watching?", "Ask before starting another episode after several in a row.", p.stillWatching) { v ->
                state.updatePlayerSettings { it.copy(stillWatching = v) }
            }
            if (p.stillWatching) {
                SettingsChoice("Ask after", null, p.stillWatchingEpisodes, (1..6).map { DropdownOption(it, if (it == 1) "1 episode" else "$it episodes") }) { v ->
                    state.updatePlayerSettings { it.copy(stillWatchingEpisodes = v) }
                }
            }
        }
    }
    // Threshold, preloading, binge groups, the movie recommendation (AutoPlaySettingsUi.kt).
    UpNextAutoPlaySettings(state)
}

@Composable
internal fun AudioPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Audio")
    SettingsSection(null) {
        SettingsChoice(
            "Preferred Audio Language",
            "The audio track mpv picks when a file has several.",
            p.audioLanguage,
            listOf(DropdownOption<String?>(null, "Default (media file)")) + LanguageOptions
        ) { v -> state.updatePlayerSettings { it.copy(audioLanguage = v) } }
        SettingsChoice(
            "Secondary Audio Language",
            "Used when the first isn't in the file.",
            p.secondaryAudioLanguage,
            listOf(DropdownOption<String?>(null, "None")) + LanguageOptions
        ) { v -> state.updatePlayerSettings { it.copy(secondaryAudioLanguage = v) } }
        SettingsToggle(
            "Audio passthrough",
            "Send Dolby Digital, DD+, DTS and TrueHD to your receiver undecoded. Only with a receiver that supports them.",
            p.audioPassthrough
        ) { v -> state.updatePlayerSettings { it.copy(audioPassthrough = v) } }
    }
    SettingsSection("Mixing") {
        SettingsChoice("Channels", "Mix surround down to fewer speakers, or keep what the file has.", p.audioChannels, AudioChannels.entries.map { DropdownOption(it, it.label) }) { v ->
            state.updatePlayerSettings { it.copy(audioChannels = v) }
        }
        SettingsToggle("Normalize downmix", "Keep a downmixed track as loud as the original, so dialogue doesn't get quiet.", p.normalizeDownmix) { v ->
            state.updatePlayerSettings { it.copy(normalizeDownmix = v) }
        }
        SettingsChoice(
            "Volume boost",
            "Amplify quiet files. Not applied to passthrough audio.",
            p.volumeBoostDb,
            com.fetch.desktop.player.AudioExtras.BoostSteps.map { DropdownOption(it, if (it == 0) "Off" else "+$it dB") }
        ) { v -> state.updatePlayerSettings { it.copy(volumeBoostDb = v) } }
    }
    AudioExtrasSettings(state)
}

@Composable
internal fun SubtitlesPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Subtitles")
    SettingsSection("Languages") {
        SettingsChoice(
            "Subtitle language",
            null,
            p.subtitleLanguage,
            listOf(DropdownOption<String?>(null, "Device language")) + LanguageOptions
        ) { v -> state.updatePlayerSettings { it.copy(subtitleLanguage = v) } }
        SettingsChoice(
            "Secondary subtitle language",
            "Used when there's no subtitle in the first.",
            p.secondarySubtitleLanguage,
            listOf(DropdownOption<String?>(null, "None")) + LanguageOptions
        ) { v -> state.updatePlayerSettings { it.copy(secondarySubtitleLanguage = v) } }
        SettingsChoice("Show subtitles", null, p.subtitleMode, SubtitleMode.entries.map { DropdownOption(it, it.label) }) { v ->
            state.updatePlayerSettings { it.copy(subtitleMode = v) }
        }
        SettingsToggle(
            "Forward subtitles to external player",
            "Fetch subtitles in your language from addons (such as OpenSubtitles) and pass them to mpv.",
            p.forwardAddonSubtitles
        ) { v -> state.updatePlayerSettings { it.copy(forwardAddonSubtitles = v) } }
        SettingsToggle("Use forced subtitles", "Show the forced track (signs, lines in another language) when no other subtitle is picked.", p.useForcedSubtitles) { v ->
            state.updatePlayerSettings { it.copy(useForcedSubtitles = v) }
        }
        SettingsToggle("Remove hearing-impaired text", "Drop [MUSIC], (laughs) and speaker names.", p.stripSdh) { v ->
            state.updatePlayerSettings { it.copy(stripSdh = v) }
        }
    }
    SettingsSection("Style") {
        SettingsChoice(
            "Size",
            null,
            p.subtitleScale,
            listOf(0.75, 1.0, 1.25, 1.5, 2.0).map { DropdownOption(it, "${(it * 100).toInt()}%") }
        ) { v -> state.updatePlayerSettings { it.copy(subtitleScale = v) } }
        SettingsToggle("Bold", null, p.subtitleBold) { v -> state.updatePlayerSettings { it.copy(subtitleBold = v) } }
        SettingsChoice("Text color", null, p.subtitleColor.uppercase(), TextColors) { v -> state.updatePlayerSettings { it.copy(subtitleColor = v) } }
        SettingsToggle("Background box", "A dark box behind the text instead of an outline.", p.subtitleBackground) { v ->
            state.updatePlayerSettings { it.copy(subtitleBackground = v) }
        }
        if (!p.subtitleBackground) {
            SettingsToggle("Outline", null, p.subtitleOutline) { v -> state.updatePlayerSettings { it.copy(subtitleOutline = v) } }
            if (p.subtitleOutline) {
                SettingsChoice("Outline color", null, p.subtitleOutlineColor.uppercase(), OutlineColors) { v -> state.updatePlayerSettings { it.copy(subtitleOutlineColor = v) } }
                SettingsChoice(
                    "Outline width",
                    null,
                    p.subtitleOutlineSize,
                    listOf(1.0, 2.0, 3.0, 4.0, 5.0).map { DropdownOption(it, if (it == 3.0) "Normal" else it.toInt().toString()) }
                ) { v -> state.updatePlayerSettings { it.copy(subtitleOutlineSize = v) } }
            }
        }
        SettingsChoice(
            "Vertical position",
            "Move subtitles up from the bottom of the picture.",
            p.subtitlePosition,
            listOf(100, 95, 90, 85, 80, 70).map { DropdownOption(it, if (it == 100) "Bottom" else "${100 - it}% up") }
        ) { v -> state.updatePlayerSettings { it.copy(subtitlePosition = v) } }
        SettingsChoice(
            "Styled subtitles (ASS/SSA)",
            "Anime and fansubs often carry their own fonts and colors.",
            p.assOverride,
            AssOverride.entries.map { DropdownOption(it, it.label) }
        ) { v -> state.updatePlayerSettings { it.copy(assOverride = v) } }
    }
    SubtitleExtrasSettings(state)
}

@Composable
internal fun SkipSegmentsPage(state: AppState) {
    val p = state.settings.player
    PageHeader("Skip Segments", subtitle = "Intros, recaps and credits from introdb.app, and for anime from AniSkip and Anime Skip. mpv jumps over them and says so on screen.")
    SettingsSection("Automatic Skipping") {
        SegmentType.autoSkippable.forEach { type ->
            val (title, description) = autoSkipTitle(type)
            SettingsToggle(title, description, type in p.autoSkip) { on ->
                state.updatePlayerSettings { it.copy(autoSkip = if (on) it.autoSkip + type else it.autoSkip - type) }
            }
        }
    }
    AnimeSkipSettings(state)
    SettingsSection("Skip button") {
        SettingsToggle(
            "Show Skip button",
            "The built-in player offers Skip for intros, recaps and credits that aren't skipped automatically.",
            p.skipButton
        ) { v -> state.updatePlayerSettings { it.copy(skipButton = v) } }
    }
    SettingsSection("Advanced") {
        TextRow(
            "IntroDB server",
            "Leave empty for ${IntroDbClient.DEFAULT_URL}",
            p.introDbUrl.orEmpty()
        ) { v -> state.updatePlayerSettings { it.copy(introDbUrl = v.ifBlank { null }) } }
        TextRow(
            "IntroDB API key",
            "Lets you mark intros and end credits from the built-in player and send them to IntroDB. Create a key on introdb.app; it starts with idb_.",
            p.introDbApiKey.orEmpty()
        ) { v -> state.updatePlayerSettings { it.copy(introDbApiKey = v.ifBlank { null }) } }
    }
}

/** A free-text setting, saved on Enter or when the field loses focus ([SettingsTextField]). */
@Composable
internal fun TextRow(title: String, description: String?, value: String, onChange: (String) -> Unit) {
    SettingsRow(title, description) { SettingsTextField(value, onChange) }
}

private val TextColors = listOf(
    "#FFFFFF" to "White", "#FFFF00" to "Yellow", "#00FFFF" to "Cyan", "#00FF00" to "Green", "#FF00FF" to "Magenta", "#C0C0C0" to "Light gray"
).map { DropdownOption(it.first, it.second) }

private val OutlineColors = listOf("#000000" to "Black", "#404040" to "Dark gray", "#FFFFFF" to "White", "#000080" to "Navy")
    .map { DropdownOption(it.first, it.second) }
