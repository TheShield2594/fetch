package com.fetch.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fetch.tv.R
import com.fetch.tv.data.local.AutoSkipSegmentType
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsGroup

@Composable
internal fun PlaybackPlayerSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate,
    onOpenDialog: (PlaybackDialog) -> Unit
) {
    val usesExternalPlayer = settings.playerPreference == PlayerPreference.EXTERNAL

    SettingsActionRow(
        title = stringResource(R.string.playback_default_player),
        subtitle = null,
        value = playerPreferenceLabel(settings.playerPreference),
        onClick = { onOpenDialog(PlaybackDialog.PLAYER_PREFERENCE) }
    )
    if (usesExternalPlayer) {
        SettingsNote(text = stringResource(R.string.settings_external_player_disabled_note))
    }
    SettingsActionRow(
        title = stringResource(R.string.playback_internal_player_engine),
        // What the chosen engine is for, as its option in the picker says (#898).
        subtitle = internalEngineDescription(settings.internalPlayerEngine),
        value = internalEngineLabel(settings.internalPlayerEngine),
        enabled = !usesExternalPlayer,
        onClick = { onOpenDialog(PlaybackDialog.INTERNAL_ENGINE) }
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_auto_switch_internal_player_on_error),
        subtitle = stringResource(R.string.playback_auto_switch_internal_player_on_error_sub),
        checked = settings.autoSwitchInternalPlayerOnError,
        onToggle = { onUpdate { setAutoSwitchInternalPlayerOnError(!settings.autoSwitchInternalPlayerOnError) } },
        enabled = !usesExternalPlayer
    )

    if (settings.playerPreference != PlayerPreference.INTERNAL) {
        SettingsSectionLabel(text = stringResource(R.string.playback_external_player_label))
        SettingsToggleRow(
            title = stringResource(R.string.playback_external_forward_subtitles),
            subtitle = stringResource(R.string.playback_external_forward_subtitles_sub),
            checked = settings.externalPlayerForwardSubtitles,
            onToggle = { onUpdate { setExternalPlayerForwardSubtitles(!settings.externalPlayerForwardSubtitles) } }
        )
        SettingsToggleRow(
            title = stringResource(R.string.playback_external_send_skip_segments),
            subtitle = stringResource(R.string.playback_external_send_skip_segments_sub),
            checked = settings.externalPlayerSendSkipSegments,
            onToggle = { onUpdate { setExternalPlayerSendSkipSegments(!settings.externalPlayerSendSkipSegments) } }
        )
    }
}

@Composable
internal fun PlaybackSkipSegmentsSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate
) {
    val internalPlayer = settings.playerPreference != PlayerPreference.EXTERNAL
    val autoSkipEnabled = internalPlayer && settings.skipIntroEnabled

    if (!internalPlayer) {
        SettingsNote(text = stringResource(R.string.settings_external_player_disabled_note))
    }

    SettingsToggleRow(
        title = stringResource(R.string.playback_skip_intro),
        subtitle = stringResource(R.string.playback_skip_intro_sub),
        checked = settings.skipIntroEnabled,
        onToggle = { onUpdate { setSkipIntroEnabled(!settings.skipIntroEnabled) } },
        enabled = internalPlayer
    )

    // One rule for rows that depend on a switch (#897): hidden while it is off, animated in and out.
    SettingsDependentRows(visible = autoSkipEnabled) {
        SettingsSectionLabel(
            text = stringResource(R.string.playback_auto_skip_segments),
            description = stringResource(R.string.playback_auto_skip_segments_sub)
        )
        AutoSkipToggle(
            segment = AutoSkipSegmentType.INTRO,
            title = stringResource(R.string.auto_skip_intro),
            subtitle = stringResource(R.string.auto_skip_intro_sub),
            settings = settings,
            onUpdate = onUpdate
        )
        AutoSkipToggle(
            segment = AutoSkipSegmentType.RECAP,
            title = stringResource(R.string.auto_skip_recap),
            subtitle = stringResource(R.string.auto_skip_recap_sub),
            settings = settings,
            onUpdate = onUpdate
        )
        AutoSkipToggle(
            segment = AutoSkipSegmentType.OUTRO,
            title = stringResource(R.string.auto_skip_outro),
            subtitle = stringResource(R.string.auto_skip_outro_sub),
            settings = settings,
            onUpdate = onUpdate
        )
        AutoSkipToggle(
            segment = AutoSkipSegmentType.MOVIE_CREDITS,
            title = stringResource(R.string.auto_skip_movie_credits),
            subtitle = stringResource(R.string.auto_skip_movie_credits_sub),
            settings = settings,
            onUpdate = onUpdate
        )
    }
    // Above the marker sources, which it leaves alone.
    PlaybackSectionResetButton(PlayerSettingsGroup.SKIP_SEGMENTS, onUpdate)
    // Where the markers come from: the IntroDB server and key, drawn by the screen that has them.
    LocalSkipMarkerRows.current()
    // Anime Skip, the other marker source, a level below so every skip setting is reached from
    // here (#902).
    SettingsChildPageRows()
}

/**
 * The IntroDB rows under Skip segments. The settings screen provides [SkipMarkerSettingsGroup];
 * the default draws nothing, so the section still composes where no Hilt activity is present.
 */
internal val LocalSkipMarkerRows = staticCompositionLocalOf<@Composable () -> Unit> { {} }

@Composable
private fun AutoSkipToggle(
    segment: AutoSkipSegmentType,
    title: String,
    subtitle: String,
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate
) {
    val checked = segment in settings.autoSkipSegmentTypes
    SettingsToggleRow(
        title = title,
        subtitle = subtitle,
        checked = checked,
        onToggle = { onUpdate { setAutoSkipSegmentTypeEnabled(segment, !checked) } }
    )
}

@Composable
internal fun PlaybackPlayerInterfaceSection(
    settings: PlayerSettings,
    onUpdate: PlaybackSettingsUpdate
) {
    val internalPlayer = settings.playerPreference != PlayerPreference.EXTERNAL

    SettingsToggleRow(
        title = stringResource(R.string.playback_loading_overlay),
        subtitle = stringResource(R.string.playback_loading_overlay_sub),
        checked = settings.loadingOverlayEnabled,
        onToggle = { onUpdate { setLoadingOverlayEnabled(!settings.loadingOverlayEnabled) } },
        enabled = internalPlayer
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_show_loading_status),
        subtitle = stringResource(R.string.playback_show_loading_status_sub),
        checked = settings.showPlayerLoadingStatus,
        onToggle = { onUpdate { setShowPlayerLoadingStatus(!settings.showPlayerLoadingStatus) } }
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_pause_overlay),
        subtitle = stringResource(R.string.playback_pause_overlay_sub),
        checked = settings.pauseOverlayEnabled,
        onToggle = { onUpdate { setPauseOverlayEnabled(!settings.pauseOverlayEnabled) } },
        enabled = internalPlayer
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_osd_clock),
        subtitle = stringResource(R.string.playback_show_clock_sub),
        checked = settings.osdClockEnabled,
        onToggle = { onUpdate { setOsdClockEnabled(!settings.osdClockEnabled) } },
        enabled = internalPlayer
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_seek_thumbnails),
        subtitle = stringResource(R.string.playback_seek_thumbnails_sub),
        checked = settings.seekThumbnailsEnabled,
        onToggle = { onUpdate { setSeekThumbnailsEnabled(!settings.seekThumbnailsEnabled) } },
        enabled = internalPlayer
    )
    // One pair of seek steps for the D-pad, the remote's media keys and the on-screen buttons.
    SliderSettingsItem(
        title = stringResource(R.string.playback_seek_back_step),
        subtitle = stringResource(R.string.playback_seek_step_sub),
        values = PlayerSettings.SEEK_BACK_SECONDS_VALUES,
        selected = settings.seekBackSeconds,
        valueText = stringResource(R.string.playback_seek_step_value, settings.seekBackSeconds),
        onValueChange = { seconds -> onUpdate { setSeekBackSeconds(seconds) } },
        enabled = internalPlayer
    )
    SliderSettingsItem(
        title = stringResource(R.string.playback_seek_forward_step),
        subtitle = stringResource(R.string.playback_seek_step_sub),
        values = PlayerSettings.SEEK_FORWARD_SECONDS_VALUES,
        selected = settings.seekForwardSeconds,
        valueText = stringResource(R.string.playback_seek_step_value, settings.seekForwardSeconds),
        onValueChange = { seconds -> onUpdate { setSeekForwardSeconds(seconds) } },
        enabled = internalPlayer
    )
    SliderSettingsItem(
        title = stringResource(R.string.playback_controls_auto_hide),
        subtitle = stringResource(R.string.playback_controls_auto_hide_sub),
        values = PlayerSettings.CONTROLS_AUTO_HIDE_SECONDS_VALUES,
        selected = settings.controlsAutoHideSeconds,
        valueText = stringResource(R.string.playback_seek_step_value, settings.controlsAutoHideSeconds),
        onValueChange = { seconds -> onUpdate { setControlsAutoHideSeconds(seconds) } },
        enabled = internalPlayer
    )
    SliderSettingsItem(
        title = stringResource(R.string.playback_seek_feedback_linger),
        subtitle = stringResource(R.string.playback_seek_feedback_linger_sub),
        values = PlayerSettings.SEEK_FEEDBACK_LINGER_MS_VALUES,
        selected = settings.seekFeedbackLingerMs,
        valueText = stringResource(
            R.string.playback_seconds_decimal_value,
            String.format(
                androidx.compose.ui.platform.LocalConfiguration.current.locales[0],
                "%.1f",
                settings.seekFeedbackLingerMs / 1_000f
            )
        ),
        onValueChange = { ms -> onUpdate { setSeekFeedbackLingerMs(ms) } },
        enabled = internalPlayer
    )
    SliderSettingsItem(
        title = stringResource(R.string.playback_pause_overlay_delay),
        subtitle = stringResource(R.string.playback_pause_overlay_delay_sub),
        values = PlayerSettings.PAUSE_OVERLAY_DELAY_SECONDS_VALUES,
        selected = settings.pauseOverlayDelaySeconds,
        valueText = stringResource(R.string.playback_seek_step_value, settings.pauseOverlayDelaySeconds),
        onValueChange = { seconds -> onUpdate { setPauseOverlayDelaySeconds(seconds) } },
        enabled = internalPlayer && settings.pauseOverlayEnabled
    )
    SettingsToggleRow(
        title = stringResource(R.string.playback_parental_guide),
        subtitle = stringResource(R.string.playback_parental_guide_sub),
        checked = settings.parentalGuideEnabled,
        onToggle = { onUpdate { setParentalGuideEnabled(!settings.parentalGuideEnabled) } },
        enabled = internalPlayer
    )
}

@Composable
private fun playerPreferenceLabel(preference: PlayerPreference): String = when (preference) {
    PlayerPreference.INTERNAL -> stringResource(R.string.playback_player_internal)
    PlayerPreference.EXTERNAL -> stringResource(R.string.playback_player_external)
    PlayerPreference.ASK_EVERY_TIME -> stringResource(R.string.playback_player_ask)
}

@Composable
private fun internalEngineDescription(engine: InternalPlayerEngine): String = when (engine) {
    InternalPlayerEngine.EXOPLAYER -> stringResource(R.string.playback_engine_exoplayer_desc)
    InternalPlayerEngine.MPV_PLAYER -> stringResource(R.string.playback_engine_mvplayer_desc)
    InternalPlayerEngine.AUTO -> stringResource(R.string.playback_player_auto_desc)
}

@Composable
private fun internalEngineLabel(engine: InternalPlayerEngine): String = when (engine) {
    InternalPlayerEngine.EXOPLAYER -> stringResource(R.string.playback_engine_exoplayer)
    InternalPlayerEngine.MPV_PLAYER -> stringResource(R.string.playback_engine_mvplayer)
    InternalPlayerEngine.AUTO -> stringResource(R.string.playback_player_auto)
}

@Composable
internal fun PlayerPreferenceDialog(
    currentPreference: PlayerPreference,
    onPreferenceSelected: (PlayerPreference) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(PlayerPreference.INTERNAL, stringResource(R.string.playback_player_internal), stringResource(R.string.playback_player_internal_desc)),
        SettingsPickerOption(PlayerPreference.EXTERNAL, stringResource(R.string.playback_player_external), stringResource(R.string.playback_player_external_desc)),
        SettingsPickerOption(PlayerPreference.ASK_EVERY_TIME, stringResource(R.string.playback_player_ask), stringResource(R.string.playback_player_ask_desc))
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.playback_default_player),
        options = options,
        selectedValue = currentPreference,
        onOptionSelected = onPreferenceSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}

@Composable
internal fun InternalPlayerEngineDialog(
    currentEngine: InternalPlayerEngine,
    onEngineSelected: (InternalPlayerEngine) -> Unit,
    onDismiss: () -> Unit
) {
    val options = listOf(
        SettingsPickerOption(
            InternalPlayerEngine.EXOPLAYER,
            stringResource(R.string.playback_engine_exoplayer),
            stringResource(R.string.playback_engine_exoplayer_desc)
        ),
        SettingsPickerOption(
            InternalPlayerEngine.MPV_PLAYER,
            stringResource(R.string.playback_engine_mvplayer),
            stringResource(R.string.playback_engine_mvplayer_desc)
        ),
        SettingsPickerOption(
            InternalPlayerEngine.AUTO,
            stringResource(R.string.playback_player_auto),
            stringResource(R.string.playback_player_auto_desc)
        )
    )

    SettingsSingleChoiceDialog(
        title = stringResource(R.string.playback_internal_player_engine),
        options = options,
        selectedValue = currentEngine,
        onOptionSelected = onEngineSelected,
        onDismiss = onDismiss,
        width = 420.dp,
        maxHeight = 320.dp
    )
}
