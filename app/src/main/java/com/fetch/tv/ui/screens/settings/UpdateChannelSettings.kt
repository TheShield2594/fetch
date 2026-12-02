package com.fetch.tv.ui.screens.settings

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import com.fetch.tv.updater.ui.MarkdownTextDialog
import com.fetch.tv.updater.ui.UpdateReleaseNotesDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.updater.UpdateChannel
import com.fetch.tv.updater.UpdateViewModel

@Composable
internal fun UpdateChannelSettings(
    initialFocusRequester: FocusRequester?,
    modifier: Modifier = Modifier,
    // Essential mode keeps "Check for updates" and leaves the channel and banner to Advanced.
    essentialMode: Boolean = false
) {
    val context = LocalContext.current
    val viewModel: UpdateViewModel = hiltViewModel(context as ComponentActivity)
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showChannelDialog by rememberSaveable { mutableStateOf(false) }
    var showReleaseNotes by rememberSaveable { mutableStateOf(false) }
    val channelName = when (state.updateChannel) {
        UpdateChannel.STABLE -> stringResource(R.string.update_channel_stable)
        UpdateChannel.BETA -> stringResource(R.string.update_channel_beta)
    }

    val firstRowModifier = modifier.then(
        if (initialFocusRequester != null) Modifier.focusRequester(initialFocusRequester)
        else Modifier
    )

    if (!essentialMode) {
    SettingsActionRow(
        title = stringResource(R.string.about_update_channel_title),
        subtitle = stringResource(R.string.about_update_channel_subtitle),
        value = channelName,
        onClick = { showChannelDialog = true },
        modifier = firstRowModifier
    )

    SettingsToggleRow(
        title = stringResource(R.string.about_update_banner_title),
        subtitle = stringResource(R.string.about_update_banner_subtitle),
        checked = state.updateBannerEnabled,
        onToggle = {
            viewModel.setUpdateBannerEnabled(!state.updateBannerEnabled)
        }
    )
    }

    // It checks in place, so it carries a refresh mark rather than "opens elsewhere" (#902).
    SettingsActionRow(
        title = stringResource(R.string.about_check_updates),
        subtitle = stringResource(
            if (state.isChecking) R.string.update_checking else R.string.about_check_updates_sub
        ),
        trailingIcon = Icons.Default.Refresh,
        modifier = if (essentialMode) firstRowModifier else Modifier,
        // Disabled while a check runs, so pressing again doesn't start it over.
        enabled = !state.isChecking,
        onClick = {
            viewModel.checkForUpdates(force = true, showNoUpdateFeedback = true)
        }
    )

    val availableUpdate = state.update?.takeIf { state.isUpdateAvailable }
    if (availableUpdate != null) {
        // Left out of settings search: the row exists only while an update is waiting, and its
        // title names that update's version.
        val whatsNewTitle = stringResource(R.string.about_whats_new_in, availableUpdate.tag)
        SettingsActionRow(
            title = whatsNewTitle,
            subtitle = stringResource(R.string.about_whats_new_sub),
            onClick = { showReleaseNotes = true }
        )
    }
    if (showReleaseNotes && availableUpdate != null) {
        UpdateReleaseNotesDialog(update = availableUpdate, onDismiss = { showReleaseNotes = false })
    }

    // What's new in the version installed now (#902), fetched once and kept. Left out of settings
    // search for the same reason as the row above: its title names a version.
    if (!essentialMode) {
        var showInstalledNotes by rememberSaveable { mutableStateOf(false) }
        val installedTitle = stringResource(R.string.about_whats_new_in, BuildConfig.VERSION_NAME)
        SettingsActionRow(
            title = installedTitle,
            subtitle = stringResource(R.string.update_release_notes),
            onClick = {
                viewModel.loadInstalledNotes()
                showInstalledNotes = true
            }
        )
        if (showInstalledNotes) {
            MarkdownTextDialog(
                title = installedTitle,
                subtitle = null,
                markdown = when {
                    state.installedNotes != null -> state.installedNotes.orEmpty()
                        .ifBlank { stringResource(R.string.update_no_release_notes) }
                    state.installedNotesFailed -> stringResource(R.string.servers_error_unreachable)
                    else -> "…"
                },
                onDismiss = { showInstalledNotes = false }
            )
        }
    }

    if (showChannelDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.about_update_channel_title),
            subtitle = stringResource(R.string.update_channel_dialog_subtitle),
            options = listOf(
                SettingsPickerOption(
                    value = UpdateChannel.STABLE,
                    title = stringResource(R.string.update_channel_stable),
                    description = stringResource(R.string.update_channel_stable_description)
                ),
                SettingsPickerOption(
                    value = UpdateChannel.BETA,
                    title = stringResource(R.string.update_channel_beta),
                    description = stringResource(R.string.update_channel_beta_description)
                )
            ),
            selectedValue = state.updateChannel,
            onOptionSelected = { channel ->
                viewModel.setUpdateChannel(channel)
                showChannelDialog = false
            },
            onDismiss = { showChannelDialog = false },
            width = 500.dp,
            maxHeight = 320.dp
        )
    }
}
