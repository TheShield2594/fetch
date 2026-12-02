package com.fetch.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fetch.tv.R
import com.fetch.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.fetch.tv.data.local.AudioLanguageOption
import com.fetch.tv.data.local.AudioOutputChannels
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.displayName

@Composable
internal fun PlaybackAudioSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit
) {
    val enabled = settings.playerPreference != PlayerPreference.EXTERNAL
    val isExoEngine = settings.usesExoPlayerEngine

    SettingsNote(text = stringResource(R.string.audio_passthrough_info))
    if (!enabled) {
        SettingsNote(text = stringResource(R.string.settings_external_player_disabled_note))
    }

    SettingsActionRow(
        title = stringResource(R.string.audio_preferred_lang),
        subtitle = null,
        value = audioLanguageLabel(settings.preferredAudioLanguage),
        enabled = enabled,
        onClick = { onOpenDialog(PlaybackDialog.AUDIO_LANGUAGE) }
    )
    SettingsActionRow(
        title = stringResource(R.string.audio_secondary_lang),
        subtitle = null,
        value = secondaryAudioLanguageLabel(settings.secondaryPreferredAudioLanguage),
        enabled = enabled,
        onClick = { onOpenDialog(PlaybackDialog.SECONDARY_AUDIO_LANGUAGE) }
    )

    if (isExoEngine) {
        SettingsToggleRow(
            title = stringResource(R.string.audio_skip_silence),
            subtitle = stringResource(R.string.audio_skip_silence_sub),
            checked = settings.skipSilence,
            onToggle = { onUpdate { setSkipSilence(!settings.skipSilence) } },
            enabled = enabled
        )
    }

    SettingsToggleRow(
        title = stringResource(R.string.audio_remember_delay_per_device),
        subtitle = stringResource(R.string.audio_remember_delay_per_device_sub),
        checked = settings.rememberAudioDelayPerDevice,
        onToggle = { onUpdate { setRememberAudioDelayPerDevice(!settings.rememberAudioDelayPerDevice) } },
        enabled = enabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.audio_night_mode),
        subtitle = stringResource(R.string.audio_night_mode_sub),
        checked = settings.nightModeEnabled,
        onToggle = { onUpdate { setNightModeEnabled(!settings.nightModeEnabled) } },
        enabled = enabled
    )

    if (!isExoEngine) return

    SettingsSectionLabel(text = stringResource(R.string.audio_advanced_section))
    SettingsNote(text = stringResource(R.string.audio_advanced_warning), tone = SettingsNoteTone.Warning)

    SettingsActionRow(
        title = stringResource(R.string.audio_decoder_priority),
        // The chosen option's description, as on Essential mode's page (#898).
        subtitle = decoderPriorityDescription(settings.decoderPriority),
        value = decoderPriorityLabel(settings.decoderPriority),
        enabled = enabled,
        onClick = { onOpenDialog(PlaybackDialog.DECODER_PRIORITY) }
    )
    SettingsToggleRow(
        title = stringResource(R.string.audio_enable_downmix_title),
        subtitle = stringResource(R.string.audio_enable_downmix_subtitle),
        checked = settings.effectiveDownmixEnabled,
        onToggle = { onUpdate { setDownmixEnabled(!settings.effectiveDownmixEnabled) } },
        enabled = enabled && settings.isPreferAppDecoder
    )
    SettingsDependentRows(visible = settings.effectiveDownmixEnabled) {
        SettingsActionRow(
            title = stringResource(R.string.audio_number_of_channels),
            subtitle = stringResource(R.string.audio_number_of_channels_desc),
            value = settings.audioOutputChannels.displayLabel,
            enabled = enabled,
            onClick = { onOpenDialog(PlaybackDialog.AUDIO_OUTPUT_CHANNELS) }
        )
        SettingsToggleRow(
            title = stringResource(R.string.audio_maintain_original_audio_on_downmix_title),
            subtitle = stringResource(R.string.audio_maintain_original_audio_on_downmix_subtitle),
            checked = settings.maintainOriginalAudioOnDownmix,
            onToggle = { onUpdate { setMaintainOriginalAudioOnDownmix(!settings.maintainOriginalAudioOnDownmix) } },
            enabled = enabled
        )
    }
    SettingsToggleRow(
        title = stringResource(R.string.audio_tunneled),
        subtitle = stringResource(R.string.audio_tunneled_sub),
        checked = settings.effectiveTunnelingEnabled,
        onToggle = { onUpdate { setTunnelingEnabled(!settings.effectiveTunnelingEnabled) } },
        enabled = enabled && settings.isTunnelingCompatible
    )
    SettingsToggleRow(
        title = stringResource(R.string.audio_force_optical_passthrough),
        subtitle = stringResource(R.string.audio_force_optical_passthrough_sub),
        checked = settings.forceOpticalPassthrough && settings.decoderPriority != 0,
        onToggle = { onUpdate { setForceOpticalPassthrough(!settings.forceOpticalPassthrough) } },
        enabled = enabled && settings.decoderPriority != 0
    )
}

@Composable
internal fun audioLanguageLabel(code: String): String = when (code) {
    AudioLanguageOption.DEFAULT -> stringResource(R.string.audio_lang_default)
    AudioLanguageOption.DEVICE -> stringResource(R.string.audio_lang_device)
    AudioLanguageOption.ORIGINAL -> stringResource(R.string.audio_lang_original)
    else -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == code }?.displayName ?: code
}

@Composable
private fun secondaryAudioLanguageLabel(code: String?): String = when {
    code == null -> stringResource(R.string.sub_not_set)
    code.equals(AudioLanguageOption.ORIGINAL, ignoreCase = true) -> stringResource(R.string.audio_lang_original)
    else -> AVAILABLE_SUBTITLE_LANGUAGES.find { it.code == code }?.displayName ?: code
}

/** What the chosen decoder priority does, so the row explains itself where it is shown (#902). */
@Composable
internal fun decoderPriorityDescription(priority: Int): String = when (priority) {
    0 -> stringResource(R.string.audio_decoder_device_only_desc)
    2 -> stringResource(R.string.audio_decoder_prefer_app_desc)
    else -> stringResource(R.string.audio_decoder_prefer_device_desc)
}

@Composable
internal fun decoderPriorityLabel(priority: Int): String = when (priority) {
    0 -> stringResource(R.string.audio_decoder_device_only)
    2 -> stringResource(R.string.audio_decoder_prefer_app)
    else -> stringResource(R.string.audio_decoder_prefer_device)
}

@Composable
internal fun AudioSettingsDialogs(
    dialog: PlaybackDialog?,
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onDismiss: () -> Unit
) {
    when (dialog) {
        PlaybackDialog.AUDIO_LANGUAGE -> AudioLanguageSelectionDialog(
            selectedLanguage = settings.preferredAudioLanguage,
            onLanguageSelected = { language ->
                onUpdate { setPreferredAudioLanguage(language) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.SECONDARY_AUDIO_LANGUAGE -> LanguageSelectionDialog(
            title = stringResource(R.string.audio_secondary_lang),
            selectedLanguage = settings.secondaryPreferredAudioLanguage,
            showNoneOption = true,
            extraOptions = listOf(
                AudioLanguageOption.ORIGINAL to stringResource(R.string.audio_lang_original)
            ),
            onLanguageSelected = { language ->
                onUpdate { setSecondaryPreferredAudioLanguage(language) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.AUDIO_OUTPUT_CHANNELS -> AudioOutputChannelsDialog(
            selectedChannels = settings.audioOutputChannels,
            onChannelsSelected = { channels ->
                onUpdate { setAudioOutputChannels(channels) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        PlaybackDialog.DECODER_PRIORITY -> DecoderPriorityDialog(
            selectedPriority = settings.decoderPriority,
            onPrioritySelected = { priority ->
                onUpdate { setDecoderPriority(priority) }
                onDismiss()
            },
            onDismiss = onDismiss
        )
        else -> Unit
    }
}

@Composable
private fun AudioOutputChannelsDialog(
    selectedChannels: AudioOutputChannels,
    onChannelsSelected: (AudioOutputChannels) -> Unit,
    onDismiss: () -> Unit
) {
    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_number_of_channels),
        subtitle = stringResource(R.string.audio_number_of_channels_desc),
        options = AudioOutputChannels.entries.map { SettingsPickerOption(it, it.displayLabel) },
        selectedValue = selectedChannels,
        onOptionSelected = onChannelsSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 420.dp
    )
}

@Composable
internal fun AudioLanguageSelectionDialog(
    selectedLanguage: String,
    title: String = stringResource(R.string.audio_preferred_lang),
    onLanguageSelected: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val specialOptions = listOf(
        AudioLanguageOption.DEFAULT to stringResource(R.string.audio_lang_default),
        AudioLanguageOption.DEVICE to stringResource(R.string.audio_lang_device),
        AudioLanguageOption.ORIGINAL to stringResource(R.string.audio_lang_original)
    )
    val originalHint = stringResource(R.string.audio_lang_original_hint)
    LanguagePickerDialog(
        title = title,
        leading = specialOptions.map { (code, name) ->
            SettingsPickerOption<String?>(
                value = code,
                title = name,
                description = if (code == AudioLanguageOption.ORIGINAL) originalHint else null
            )
        },
        languages = AVAILABLE_SUBTITLE_LANGUAGES.map { it.code to it.displayName },
        selectedValue = selectedLanguage,
        onOptionSelected = { code -> if (code != null) onLanguageSelected(code) },
        onDismiss = onDismiss
    )
}

@Composable
internal fun DecoderPriorityDialog(
    selectedPriority: Int,
    onPrioritySelected: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(0, stringResource(R.string.audio_decoder_device_only), stringResource(R.string.audio_decoder_device_only_desc)),
        SettingsPickerOption(1, stringResource(R.string.audio_decoder_prefer_device), stringResource(R.string.audio_decoder_prefer_device_desc)),
        SettingsPickerOption(2, stringResource(R.string.audio_decoder_prefer_app), stringResource(R.string.audio_decoder_prefer_app_desc))
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.audio_decoder_priority),
        subtitle = stringResource(R.string.audio_decoder_controls),
        options = options,
        selectedValue = selectedPriority,
        onOptionSelected = onPrioritySelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}
