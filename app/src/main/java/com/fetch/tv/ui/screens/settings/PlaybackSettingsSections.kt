package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.fetch.tv.R
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsGroup

internal object PlaybackSettingsTestTags {
    fun section(section: PlaybackSection): String = "playback_section_${section.name.lowercase()}"
}

/**
 * [sections] one after another, each under its own heading (#896: no collapsible sections) when
 * [headed]; a page of one section is headed by the page alone (#899). A search result naming a
 * section lands on its first row.
 */
@Composable
internal fun PlaybackSettingsSections(
    playerSettings: PlayerSettings,
    transparentLetterbox: Boolean,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit,
    onMemorySettingChanged: () -> Unit,
    sections: List<PlaybackSection>,
    headed: Boolean = true
) {
    sections.forEach { section ->
        key(section) {
            val sectionTitle = stringResource(section.title)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (headed) Modifier.settingsRowTarget(sectionTitle) else Modifier)
                    .testTag(PlaybackSettingsTestTags.section(section)),
                verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing)
            ) {
                if (headed) {
                    SettingsSectionHeading(
                        text = sectionTitle,
                        description = stringResource(section.description)
                    )
                }
                PlaybackSectionContent(
                    section = section,
                    playerSettings = playerSettings,
                    transparentLetterbox = transparentLetterbox,
                    onUpdate = onUpdate,
                    onOpenDialog = onOpenDialog,
                    onMemorySettingChanged = onMemorySettingChanged
                )
                // Skip segments places its own, above the rows it doesn't reset; Buffer & network
                // has one for each half.
                if (section != PlaybackSection.SKIP_SEGMENTS) {
                    section.resetGroup?.let { group -> PlaybackSectionResetButton(group, onUpdate) }
                }
            }
        }
    }
}

@Composable
internal fun PlaybackSectionContent(
    section: PlaybackSection,
    playerSettings: PlayerSettings,
    transparentLetterbox: Boolean,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit,
    onMemorySettingChanged: () -> Unit
) {
    when (section) {
        PlaybackSection.PLAYER -> PlaybackPlayerSection(playerSettings, onUpdate, onOpenDialog)
        PlaybackSection.STREAM_SELECTION -> PlaybackStreamSelectionSection(playerSettings, onUpdate, onOpenDialog)
        PlaybackSection.UP_NEXT -> PlaybackUpNextSection(playerSettings, onUpdate, onOpenDialog)
        PlaybackSection.SKIP_SEGMENTS -> PlaybackSkipSegmentsSection(playerSettings, onUpdate)
        PlaybackSection.PLAYER_INTERFACE -> PlaybackPlayerInterfaceSection(playerSettings, onUpdate)
        PlaybackSection.AUDIO -> PlaybackAudioSection(playerSettings, onUpdate, onOpenDialog)
        PlaybackSection.SUBTITLES -> PlaybackSubtitlesSection(playerSettings, onUpdate, onOpenDialog)
        PlaybackSection.VIDEO -> PlaybackVideoSection(playerSettings, transparentLetterbox, onUpdate, onOpenDialog)
        PlaybackSection.BUFFER_NETWORK -> PlaybackBufferNetworkSection(playerSettings, onUpdate, onMemorySettingChanged)
    }
}

@Composable
internal fun PlaybackSettingsDialogs(
    dialog: PlaybackDialog?,
    settings: PlayerSettings,
    installedAddonNames: List<String>,
    onUpdate: PlaybackSettingsUpdate,
    onDismiss: () -> Unit
) {
    when (dialog) {
        null -> Unit
        PlaybackDialog.PLAYER_PREFERENCE -> PlayerPreferenceDialog(
            currentPreference = settings.playerPreference,
            onPreferenceSelected = { preference ->
                onUpdate { setPlayerPreference(preference) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.INTERNAL_ENGINE -> InternalPlayerEngineDialog(
            currentEngine = settings.internalPlayerEngine,
            onEngineSelected = { engine ->
                onUpdate { setInternalPlayerEngine(engine) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        else -> {
            AutoPlaySettingsDialogs(dialog, settings, installedAddonNames, onUpdate, onDismiss)
            AudioSettingsDialogs(dialog, settings, onUpdate, onDismiss)
            SubtitleSettingsDialogs(dialog, settings, onUpdate, onDismiss)
            VideoSettingsDialogs(dialog, settings, onUpdate, onDismiss)
        }
    }
}

/** What a section's "Reset to default" puts back (#900); null for a section with no tuned values. */
internal val PlaybackSection.resetGroup: PlayerSettingsGroup?
    get() = when (this) {
        PlaybackSection.PLAYER, PlaybackSection.BUFFER_NETWORK -> null
        PlaybackSection.STREAM_SELECTION -> PlayerSettingsGroup.STREAM_SELECTION
        PlaybackSection.UP_NEXT -> PlayerSettingsGroup.UP_NEXT
        PlaybackSection.SKIP_SEGMENTS -> PlayerSettingsGroup.SKIP_SEGMENTS
        PlaybackSection.PLAYER_INTERFACE -> PlayerSettingsGroup.PLAYER_INTERFACE
        PlaybackSection.AUDIO -> PlayerSettingsGroup.AUDIO
        PlaybackSection.SUBTITLES -> PlayerSettingsGroup.SUBTITLES
        PlaybackSection.VIDEO -> PlayerSettingsGroup.VIDEO
    }

/** "Reset to default" under a section: asks first, then puts back the rows above it. */
@Composable
internal fun PlaybackSectionResetButton(group: PlayerSettingsGroup, onUpdate: PlaybackSettingsUpdate) {
    SettingsResetButton(
        text = stringResource(R.string.playback_reset_to_default),
        confirmTitle = stringResource(R.string.playback_reset_to_default),
        onConfirm = { onUpdate { resetToDefaults(group) } }
    )
}
