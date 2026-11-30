@file:OptIn(ExperimentalTvMaterial3Api::class)


@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.settings

import androidx.core.net.toUri
import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Speed
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.data.local.AddonTimeoutPreferences
import com.fetch.tv.data.local.Dv7HandlingMode
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.domain.model.ExperienceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
private interface ClearCwCacheEntryPoint {
    fun cwEnrichmentCache(): com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
    fun profileManager(): com.fetch.tv.core.profile.ProfileManager
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
private interface ProfileManagerEntryPoint {
    fun profileManager(): com.fetch.tv.core.profile.ProfileManager
}

/** "Confirm before exiting", shared by the Advanced page in both experience modes. */
@Composable
internal fun ConfirmExitToggleRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profileManager = remember {
        dagger.hilt.android.EntryPointAccessors.fromApplication(
            context.applicationContext,
            ProfileManagerEntryPoint::class.java
        ).profileManager()
    }
    val confirmExitEnabled by profileManager.confirmExitEnabled.collectAsStateWithLifecycle()
    SettingsToggleRow(
        title = stringResource(R.string.advanced_confirm_exit),
        subtitle = stringResource(R.string.advanced_confirm_exit_subtitle),
        checked = confirmExitEnabled,
        onToggle = {
            scope.launch {
                profileManager.setConfirmExitEnabled(!confirmExitEnabled)
            }
        }
    )
}


@Composable
fun AdvancedSettingsContent(
    initialFocusRequester: FocusRequester? = null,
    viewModel: AdvancedSettingsViewModel = hiltViewModel(),
    experienceModeViewModel: ExperienceModeSettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val scope = rememberCoroutineScope()
    val unknownError = stringResource(R.string.error_unknown)

    // DV Diagnostics: reuse the playback settings store for the conversion-mode
    // override and the last-playback diagnostics card.
    val playbackVm: PlaybackSettingsViewModel = hiltViewModel()
    val dvPlayerSettings by playbackVm.playerSettings.collectAsStateWithLifecycle(
        initialValue = com.fetch.tv.data.local.PlayerSettings()
    )
    val dvDiagnostics by playbackVm.lastPlaybackDiagnostics.collectAsStateWithLifecycle(
        initialValue = com.fetch.tv.core.player.LastPlaybackDiagnostics.EMPTY
    )

    // The speed test runs in the ViewModel, so switching tab does not cancel it (#888).
    val speedTest by viewModel.streamSpeedTest.collectAsStateWithLifecycle()
    val streamTestPhase = speedTest.phase

    val lastStreamUrl = dvDiagnostics.streamUrl
    val lastHeadersJson = dvDiagnostics.headersJson

    val lastHeadersMap = remember(lastHeadersJson) {
        if (!lastHeadersJson.isNullOrBlank()) {
            runCatching {
                val json = org.json.JSONObject(lastHeadersJson)
                val map = mutableMapOf<String, String>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    map[key] = json.getString(key)
                }
                map
            }.getOrDefault(emptyMap())
        } else {
            emptyMap()
        }
    }

    var estimatedBitrate by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(dvDiagnostics) {
        val formatBitrate = dvDiagnostics.videoBitrate.takeIf { it > 0 }?.toLong()
        if (formatBitrate != null) {
            estimatedBitrate = formatBitrate
        } else if (!lastStreamUrl.isNullOrBlank() && dvDiagnostics.durationMs > 0) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val size = com.fetch.tv.core.network.StreamSpeedTester.getStreamContentLength(lastStreamUrl, lastHeadersMap)
                if (size > 0) {
                    val durationSecs = dvDiagnostics.durationMs / 1000.0
                    if (durationSecs > 0) {
                        estimatedBitrate = ((size * 8.0) / durationSecs).toLong()
                    }
                }
            }
        } else {
            estimatedBitrate = null
        }
    }

    fun runStreamDiagnostics() {
        if (lastStreamUrl.isNullOrBlank()) return
        viewModel.runStreamSpeedTest(lastStreamUrl, lastHeadersMap)
    }

    val networkListState = rememberLazyListState()
    var showExperienceModeConfirmation by remember { mutableStateOf(false) }
    var showAddonTimeoutDialog by remember { mutableStateOf(false) }
    var pendingRestartEvent by remember { mutableStateOf<AdvancedSettingsEvent?>(null) }
    // Outside the list item, so scrolling it away does not forget the done state (#888).
    var cleared by remember { mutableStateOf(false) }
    // Four parts (#902): how the app behaves, how fast it is, read-only diagnostics, and
    // maintenance, with Debug last in debug builds.
    SettingsLazyPage(
        title = stringResource(R.string.settings_advanced),
        subtitle = stringResource(R.string.settings_advanced_subtitle),
        listState = networkListState
    ) {
        item(key = "heading_experience") {
            SettingsSectionHeading(text = stringResource(R.string.advanced_heading_experience))
        }
        item(key = "experience_mode_settings") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.experience_mode_group_title)
            ) {
                SettingsActionRow(
                    title = stringResource(R.string.experience_mode_switch_to_essential),
                    subtitle = stringResource(R.string.experience_mode_switch_to_essential_subtitle),
                    value = stringResource(R.string.experience_mode_advanced),
                    onClick = { showExperienceModeConfirmation = true },
                    modifier = if (initialFocusRequester != null) {
                        Modifier.focusRequester(initialFocusRequester)
                    } else {
                        Modifier
                    }
                )
            }
        }

        item(key = "startup_settings") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.advanced_section_startup)
            ) {
                val profileManager = remember {
                    dagger.hilt.android.EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        ProfileManagerEntryPoint::class.java
                    ).profileManager()
                }
                val startupSplashEnabled by profileManager.startupSplashEnabled.collectAsStateWithLifecycle()
                SettingsToggleRow(
                    title = stringResource(R.string.appearance_startup_splash),
                    subtitle = stringResource(R.string.appearance_startup_splash_subtitle),
                    checked = startupSplashEnabled,
                    onToggle = {
                        scope.launch {
                            profileManager.setStartupSplashEnabled(!startupSplashEnabled)
                        }
                    }
                )

                ConfirmExitToggleRow()
            }
        }

        item(key = "heading_performance") {
            SettingsSectionHeading(text = stringResource(R.string.advanced_heading_performance))
        }
        item(key = "performance_settings") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.advanced_section_performance)
            ) {
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_fast_horizontal_navigation),
                    subtitle = stringResource(R.string.advanced_fast_horizontal_navigation_subtitle),
                    checked = uiState.fastHorizontalNavigationEnabled,
                    onToggle = {
                        viewModel.onEvent(
                            AdvancedSettingsEvent.SetFastHorizontalNavigationEnabled(
                                !uiState.fastHorizontalNavigationEnabled
                            )
                        )
                    }
                )
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_fetch_focus_scroll),
                    subtitle = stringResource(R.string.advanced_fetch_focus_scroll_subtitle),
                    checked = uiState.smoothBringIntoViewEnabled,
                    onToggle = {
                        viewModel.onEvent(
                            AdvancedSettingsEvent.SetSmoothBringIntoViewEnabled(
                                !uiState.smoothBringIntoViewEnabled
                            )
                        )
                    }
                )
                // Both restart the app: asked first, like the icon change, with the full
                // subtitle on focus instead of a truncated warning (#888).
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_rgb565),
                    subtitle = stringResource(R.string.advanced_rgb565_subtitle),
                    checked = uiState.rgb565Enabled,
                    onToggle = {
                        pendingRestartEvent = AdvancedSettingsEvent.SetRgb565Enabled(!uiState.rgb565Enabled)
                    },
                    expandSubtitleOnFocus = true
                )
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_hardware_bitmaps),
                    subtitle = stringResource(R.string.advanced_hardware_bitmaps_subtitle),
                    checked = uiState.hardwareBitmapsEnabled,
                    onToggle = {
                        pendingRestartEvent = AdvancedSettingsEvent.SetHardwareBitmapsEnabled(
                            !uiState.hardwareBitmapsEnabled
                        )
                    },
                    expandSubtitleOnFocus = true
                )
                pendingRestartEvent?.let { event ->
                    SettingsConfirmDialog(
                        heading = stringResource(R.string.advanced_restart_confirm_title),
                        message = stringResource(R.string.advanced_restart_confirm_message),
                        confirmText = stringResource(R.string.advanced_restart_confirm_action),
                        onConfirm = {
                            pendingRestartEvent = null
                            viewModel.onEvent(event)
                        },
                        onDismiss = { pendingRestartEvent = null }
                    )
                }
            }
        }

        item(key = "addon_request_settings") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.advanced_section_addons)
            ) {
                val fastSeconds = AddonTimeoutPreferences.FAST_TIMEOUT_SECONDS
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_skip_slow_addons),
                    subtitle = stringResource(R.string.advanced_skip_slow_addons_subtitle, fastSeconds),
                    checked = uiState.skipSlowAddons,
                    onToggle = {
                        viewModel.onEvent(AdvancedSettingsEvent.SetSkipSlowAddons(!uiState.skipSlowAddons))
                    }
                )
                SettingsActionRow(
                    title = stringResource(R.string.advanced_addon_timeout),
                    subtitle = stringResource(R.string.advanced_addon_timeout_subtitle),
                    value = stringResource(
                        R.string.advanced_addon_timeout_value,
                        if (uiState.skipSlowAddons) fastSeconds else uiState.addonTimeoutSeconds
                    ),
                    enabled = !uiState.skipSlowAddons,
                    onClick = { showAddonTimeoutDialog = true }
                )
                if (uiState.skipSlowAddons) {
                    SettingsNote(text = stringResource(R.string.advanced_addon_timeout_disabled_note))
                }
            }
        }

        item(key = "heading_diagnostics") {
            SettingsSectionHeading(text = stringResource(R.string.advanced_section_diagnostics))
        }
        item(key = "diagnostics") {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                SettingsToggleRow(
                    title = stringResource(R.string.advanced_player_stats_hud),
                    subtitle = stringResource(R.string.advanced_player_stats_hud_subtitle),
                    checked = uiState.playerStatsHudEnabled,
                    onToggle = {
                        viewModel.onEvent(
                            AdvancedSettingsEvent.SetPlayerStatsHudEnabled(
                                !uiState.playerStatsHudEnabled
                            )
                        )
                    }
                )
            }
        }

        item(key = "network_tests") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.advanced_section_network_tests)
            ) {
                val isStreamRunning = streamTestPhase.isRunning
                val hasStream = !lastStreamUrl.isNullOrBlank()
                SettingsActionRow(
                    title = stringResource(
                        if (isStreamRunning) R.string.stream_test_btn_running
                        else R.string.stream_test_card_title
                    ),
                    subtitle = if (hasStream) {
                        stringResource(R.string.stream_test_server_label, lastStreamUrl.let { it.toUri().host } ?: stringResource(R.string.stream_quality_unknown))
                    } else {
                        stringResource(R.string.stream_test_no_stream)
                    },
                    value = if (isStreamRunning) {
                        when (streamTestPhase) {
                            StreamSpeedTestPhase.BASELINE -> stringResource(R.string.stream_test_btn_measuring_baseline)
                            StreamSpeedTestPhase.PARALLEL_1 -> stringResource(R.string.stream_test_btn_measuring_parallel1)
                            StreamSpeedTestPhase.PARALLEL_4 -> stringResource(R.string.stream_test_btn_measuring_parallel4)
                            StreamSpeedTestPhase.PARALLEL_8 -> stringResource(R.string.stream_test_btn_measuring_parallel8)
                            StreamSpeedTestPhase.PARALLEL_16 -> stringResource(R.string.stream_test_btn_measuring_parallel16)
                            else -> stringResource(R.string.stream_test_btn_running)
                        }
                    } else null,
                    enabled = hasStream && !isStreamRunning,
                    onClick = { if (hasStream && !isStreamRunning) runStreamDiagnostics() }
                )
            }
        }

        if (streamTestPhase != StreamSpeedTestPhase.IDLE) {
            item(key = "stream_speed_results") {
                SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(FetchTheme.spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.stream_test_section_header),
                                style = MaterialTheme.typography.titleSmall,
                                color = FetchTheme.colors.TextSecondary
                            )

                            val bitrateMbps = estimatedBitrate?.takeIf { it > 0 }?.let { it.toDouble() / 1_000_000.0 }
                            if (bitrateMbps != null) {
                                Text(
                                    text = stringResource(R.string.stream_test_video_bitrate, "%.1f Mbps".format(bitrateMbps)),
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                    color = FetchTheme.colors.TextPrimary
                                )
                            }
                        }

                        Column(
                            verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
                        ) {
                            StreamTestResultRow(
                                label = stringResource(R.string.stream_test_label_baseline),
                                speed = speedTest.baselineMbps,
                                isRunning = streamTestPhase == StreamSpeedTestPhase.BASELINE
                            )
                            StreamTestResultRow(
                                label = stringResource(R.string.stream_test_label_parallel1),
                                speed = speedTest.parallel1Mbps,
                                isRunning = streamTestPhase == StreamSpeedTestPhase.PARALLEL_1
                            )
                            StreamTestResultRow(
                                label = stringResource(R.string.stream_test_label_parallel4),
                                speed = speedTest.parallel4Mbps,
                                isRunning = streamTestPhase == StreamSpeedTestPhase.PARALLEL_4
                            )
                            StreamTestResultRow(
                                label = stringResource(R.string.stream_test_label_parallel8),
                                speed = speedTest.parallel8Mbps,
                                isRunning = streamTestPhase == StreamSpeedTestPhase.PARALLEL_8
                            )
                            StreamTestResultRow(
                                label = stringResource(R.string.stream_test_label_parallel16),
                                speed = speedTest.parallel16Mbps,
                                isRunning = streamTestPhase == StreamSpeedTestPhase.PARALLEL_16
                            )

                            if (streamTestPhase == StreamSpeedTestPhase.ERROR) {
                                val errorText = if (speedTest.connectionFailed) {
                                    stringResource(R.string.stream_test_error_connection)
                                } else {
                                    speedTest.errorMessage ?: unknownError
                                }
                                Text(
                                    text = stringResource(R.string.stream_test_error_prefix, errorText),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = FetchTheme.colors.Error
                                )
                            }
                        }
                    }
                }
            }
        }


        if (dvPlayerSettings.internalPlayerEngine == InternalPlayerEngine.EXOPLAYER ||
            dvPlayerSettings.internalPlayerEngine == InternalPlayerEngine.AUTO) {
            item(key = "dv_conversion_mode") {
                val overrideEnabled = dvPlayerSettings.dv7HandlingMode == Dv7HandlingMode.DV81_LIBDOVI
                var showModeDialog by remember { mutableStateOf(false) }
                val modeOptions = listOf(
                    SettingsPickerOption(
                        -1,
                        stringResource(R.string.dv7_libdovi_mode_none_title),
                        stringResource(R.string.dv7_libdovi_mode_none_sub)
                    ),
                    SettingsPickerOption(0, stringResource(R.string.dv7_libdovi_mode_0_title), stringResource(R.string.dv7_libdovi_mode_0_sub)),
                    SettingsPickerOption(1, stringResource(R.string.dv7_libdovi_mode_1_title), stringResource(R.string.dv7_libdovi_mode_1_sub)),
                    SettingsPickerOption(2, stringResource(R.string.dv7_libdovi_mode_2_title), stringResource(R.string.dv7_libdovi_mode_2_sub)),
                    SettingsPickerOption(3, stringResource(R.string.dv7_libdovi_mode_3_title), stringResource(R.string.dv7_libdovi_mode_3_sub)),
                    SettingsPickerOption(4, stringResource(R.string.dv7_libdovi_mode_4_title), stringResource(R.string.dv7_libdovi_mode_4_sub))
                )
                val effectiveOverride = if (overrideEnabled) dvPlayerSettings.dv7LibdoviModeOverride else -1
                val currentLabel = modeOptions.firstOrNull { it.value == effectiveOverride }?.title
                    ?: modeOptions.first().title
                SettingsGroupCard(
                    modifier = Modifier.fillMaxWidth(),
                    title = stringResource(R.string.advanced_section_dv_diagnostics)
                ) {
                    SettingsActionRow(
                        title = stringResource(R.string.dv7_libdovi_mode_row_title),
                        // Off unless Dolby Vision handling converts to 8.1: the subtitle says so (#888).
                        subtitle = stringResource(
                            if (overrideEnabled) R.string.dv7_libdovi_mode_caption
                            else R.string.dv7_libdovi_mode_needs_conversion
                        ),
                        value = currentLabel,
                        onClick = { showModeDialog = true },
                        enabled = overrideEnabled
                    )
                }
                if (showModeDialog) {
                    SettingsSingleChoiceDialog(
                        title = stringResource(R.string.dv7_libdovi_mode_row_title),
                        subtitle = stringResource(R.string.dv7_libdovi_mode_caption),
                        options = modeOptions,
                        selectedValue = effectiveOverride,
                        onOptionSelected = { value ->
                            scope.launch { playbackVm.setDv7LibdoviModeOverride(value) }
                            showModeDialog = false
                        },
                        onDismiss = { showModeDialog = false },
                        width = 460.dp,
                        maxHeight = 360.dp
                    )
                }
            }

            diagnosticsCardItems(
                diagnostics = dvDiagnostics,
                dvCurrentlyEnabled = dvPlayerSettings.dv7HandlingMode != Dv7HandlingMode.OFF
            )
        }

        item(key = "heading_maintenance") {
            SettingsSectionHeading(text = stringResource(R.string.advanced_heading_maintenance))
        }
        item(key = "clear_cw_cache") {
            SettingsGroupCard(
                modifier = Modifier.fillMaxWidth(),
                title = stringResource(R.string.advanced_section_cache)
            ) {
                var confirmClear by remember { mutableStateOf(false) }
                if (confirmClear) {
                    SettingsConfirmDialog(
                        heading = stringResource(R.string.advanced_clear_cw_cache_confirm_title),
                        message = stringResource(R.string.advanced_clear_cw_cache_confirm_message),
                        confirmText = stringResource(R.string.action_clear),
                        onConfirm = {
                            confirmClear = false
                            scope.launch {
                                val entryPoint = dagger.hilt.android.EntryPointAccessors
                                    .fromApplication(
                                        context.applicationContext,
                                        ClearCwCacheEntryPoint::class.java
                                    )
                                entryPoint.cwEnrichmentCache().clearAll(entryPoint.profileManager().currentProfileId())
                                cleared = true
                            }
                        },
                        onDismiss = { confirmClear = false }
                    )
                }
                SettingsActionRow(
                    title = stringResource(R.string.advanced_clear_cw_cache),
                    subtitle = if (cleared) {
                        stringResource(R.string.advanced_clear_cw_cache_done)
                    } else {
                        stringResource(R.string.advanced_clear_cw_cache_subtitle)
                    },
                    onClick = { if (!cleared) confirmClear = true }
                )
            }
        }
        // Debug, in debug builds: opened from here rather than from its own rail entry.
        item(key = "child_pages") {
            Column(verticalArrangement = Arrangement.spacedBy(SettingsPageItemSpacing)) {
                SettingsChildPageRows()
            }
        }
    }

    if (showExperienceModeConfirmation) {
        ExperienceModeConfirmationDialog(
            targetMode = ExperienceMode.ESSENTIAL,
            onConfirm = { experienceModeViewModel.setMode(ExperienceMode.ESSENTIAL) },
            onDismiss = { showExperienceModeConfirmation = false }
        )
    }

    if (showAddonTimeoutDialog) {
        val defaultSeconds = AddonTimeoutPreferences.DEFAULT_TIMEOUT_SECONDS
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.advanced_addon_timeout),
            subtitle = stringResource(R.string.advanced_addon_timeout_subtitle),
            options = AddonTimeoutPreferences.TIMEOUT_OPTIONS_SECONDS.map { seconds ->
                SettingsPickerOption(
                    value = seconds,
                    title = if (seconds == defaultSeconds) {
                        stringResource(R.string.advanced_addon_timeout_default, seconds)
                    } else {
                        stringResource(R.string.advanced_addon_timeout_value, seconds)
                    }
                )
            },
            selectedValue = uiState.addonTimeoutSeconds,
            onOptionSelected = { seconds ->
                viewModel.onEvent(AdvancedSettingsEvent.SetAddonTimeoutSeconds(seconds))
                showAddonTimeoutDialog = false
            },
            onDismiss = { showAddonTimeoutDialog = false }
        )
    }

}

@Composable
private fun StreamTestResultRow(
    label: String,
    speed: Double?,
    isRunning: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = FetchTheme.colors.TextSecondary
        )
        Text(
            text = when {
                isRunning -> stringResource(R.string.stream_test_btn_running)
                speed != null -> "%.1f Mbps".format(speed)
                else -> "---"
            },
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
            color = if (speed != null && !isRunning) FetchTheme.colors.TextPrimary else FetchTheme.colors.TextTertiary
        )
    }
}
