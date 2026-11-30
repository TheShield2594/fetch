package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.DesktopDefaults
import com.fetch.desktop.data.AutoPlayMode
import com.fetch.tv.core.streams.ranking.AudioFormat
import com.fetch.tv.core.streams.ranking.ReleaseSource
import com.fetch.tv.core.streams.ranking.StreamLanguage
import com.fetch.tv.core.streams.ranking.StreamRankingRules
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.core.streams.ranking.VideoCodec

// Settings › Playback › Stream Selection.

private val QualityOptions = listOf(
    StreamResolution.UHD_2160, StreamResolution.QHD_1440, StreamResolution.FHD_1080, StreamResolution.HD_720, StreamResolution.SD_480
).map { DropdownOption(it, it.label) }

private val PreferredSizeOptions = listOf<Double?>(null, 5.0, 10.0, 15.0, 25.0, 40.0, 60.0).map { sizeOption(it) }
private val MinSizeOptions = listOf<Double?>(null, 0.5, 1.0, 2.0, 5.0, 10.0).map { sizeOption(it) }
private val LimitOptions = listOf(0, 5, 10, 20, 50).map { DropdownOption(it, if (it == 0) "No limit" else "$it") }

private fun sizeOption(gb: Double?) = DropdownOption(
    gb,
    when {
        gb == null -> "No limit"
        gb % 1.0 == 0.0 -> "${gb.toInt()} GB"
        else -> "$gb GB"
    }
)

@Composable
internal fun StreamSelectionPage(state: AppState) {
    val rules = state.settings.rankingRules
    val update: (StreamRankingRules) -> Unit = { new -> state.updateSettings { it.copy(rankingRules = new) } }

    PageHeader("Stream Selection", subtitle = "How Fetch picks the best match when you press Play. Every source stays in All sources.")

    SettingsSection("When you press Play") {
        val s = state.settings
        SettingsChoice("Play", "What Play starts once the sources are in.", s.autoPlayMode, AutoPlayMode.entries.map { DropdownOption(it, it.label) }) { v ->
            state.updateSettings { it.copy(autoPlayMode = v) }
        }
        if (s.autoPlayMode == AutoPlayMode.REGEX_MATCH) {
            TextRow("Pattern", "A regular expression matched against each source's name and release, any case. Example: 2160p.*REMUX", s.autoPlayRegex) { v ->
                state.updateSettings { it.copy(autoPlayRegex = v) }
            }
        }
        // Timeout, Start early, Reuse Last Link, the pick on the Play button (AutoPlaySettingsUi.kt).
        StreamAutoPlaySettings(state)
    }

    SettingsSection(null) {
        SettingsRow(
            "Stream badges",
            if (state.badges.sources.isEmpty()) tr("Fusion badge URLs: labels and images on each source. None imported.")
            else tr("Fusion badge URLs: labels and images on each source. %1\$d imported.", state.badges.sources.size),
            onClick = { state.navigate(Screen.Settings(SettingsPage.STREAM_BADGES)) }
        ) { Chevron() }
    }

    SettingsSection("Quality") {
        SettingsChoice("Preferred quality", "Aim for this; higher still plays but ranks lower.", rules.preferredResolution, QualityOptions) {
            update(rules.copy(preferredResolution = it))
        }
        SettingsChoice("Maximum quality", "Anything above this isn't auto-played.", rules.maxResolution, QualityOptions) {
            update(rules.copy(maxResolution = it))
        }
        SettingsChoice(
            "Preferred video codec",
            null,
            rules.preferredCodecs.firstOrNull(),
            listOf<DropdownOption<VideoCodec?>>(DropdownOption(null, "Any")) +
                listOf(VideoCodec.HEVC, VideoCodec.AV1, VideoCodec.AVC).map { DropdownOption(it, it.label) }
        ) { update(rules.copy(preferredCodecs = listOfNotNull(it))) }
    }

    SettingsSection("File size") {
        SettingsChoice("Preferred file size", "Larger files still play but rank lower.", rules.preferredMaxSizeGb, PreferredSizeOptions) {
            update(rules.copy(preferredMaxSizeGb = it))
        }
        SettingsChoice("Maximum file size", null, rules.maxSizeGb, PreferredSizeOptions) { update(rules.copy(maxSizeGb = it)) }
        SettingsChoice("Minimum file size", null, rules.minSizeGb, MinSizeOptions) { update(rules.copy(minSizeGb = it)) }
    }

    SettingsSection("Languages") {
        SettingsRow("Preferred audio languages", "Most wanted first. Click in the order you want them.")
        ChipPicker(
            options = StreamLanguage.entries.map { DropdownOption(it, it.label) },
            selected = rules.preferredLanguages,
            onChange = { update(rules.copy(preferredLanguages = it)) },
            ordered = true
        )
        SettingsRow("Skip audio languages", "A source in only these languages isn't auto-played.")
        ChipPicker(
            options = StreamLanguage.entries.map { DropdownOption(it, it.label) },
            selected = rules.excludedLanguages.toList(),
            onChange = { update(rules.copy(excludedLanguages = it.toSet())) }
        )
    }

    SettingsSection("Skip") {
        SettingsRow("Skip release types")
        ChipPicker(
            options = ReleaseSource.entries.filter { it != ReleaseSource.UNKNOWN }.map { DropdownOption(it, it.label) },
            selected = rules.excludedSources.toList(),
            onChange = { update(rules.copy(excludedSources = it.toSet())) }
        )
        SettingsRow("Skip audio formats", "A source with only these formats isn't auto-played.")
        ChipPicker(
            options = AudioFormat.entries.map { DropdownOption(it, it.label) },
            selected = rules.excludedAudio.toList(),
            onChange = { update(rules.copy(excludedAudio = it.toSet())) }
        )
        SettingsToggle("Never auto-play CAM or telesync", null, rules.excludeCamAndTelesync) {
            update(rules.copy(excludeCamAndTelesync = it))
        }
        SettingsToggle("Skip Dolby Vision profile 5", "Profile 5 shows purple and green colours on many screens.", 5 in rules.excludedDolbyVisionProfiles) {
            update(rules.copy(excludedDolbyVisionProfiles = if (it) rules.excludedDolbyVisionProfiles + 5 else rules.excludedDolbyVisionProfiles - 5))
        }
    }

    SettingsSection("Addons") {
        TextListRow("Preferred addons", rules.preferredAddons) { update(rules.copy(preferredAddons = it)) }
    }

    SettingsSection("Release groups") {
        TextListRow("Preferred release groups", rules.preferredReleaseGroups) { update(rules.copy(preferredReleaseGroups = it)) }
        TextListRow("Skip release groups", rules.excludedReleaseGroups) { update(rules.copy(excludedReleaseGroups = it)) }
    }

    SettingsSection("Results") {
        SettingsToggle("Prefer my own library", "Files on your Jellyfin, Emby or Plex server beat anything streamed.", rules.preferOwnLibrary) {
            update(rules.copy(preferOwnLibrary = it))
        }
        SettingsToggle("Prefer cached debrid results", "Cached links start instantly.", rules.preferCachedDebrid) {
            update(rules.copy(preferCachedDebrid = it))
        }
        SettingsChoice("Results to keep", null, rules.maxResults, LimitOptions) { update(rules.copy(maxResults = it)) }
        SettingsChoice("Results per resolution", null, rules.maxPerResolution, LimitOptions) { update(rules.copy(maxPerResolution = it)) }
    }

    Row {
        SecondaryButton("Reset to defaults", onClick = { update(DesktopDefaults.rankingRules) }, enabled = rules != DesktopDefaults.rankingRules)
    }
}

/** A comma-separated list, saved on Enter or when the field loses focus ([SettingsTextField]). */
@Composable
private fun TextListRow(title: String, values: List<String>, onChange: (List<String>) -> Unit) {
    SettingsRow(title, "Comma-separated, any case.") {
        SettingsTextField(values.joinToString(", "), onCommit = { text ->
            val parsed = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (parsed != values) onChange(parsed)
        })
    }
}
