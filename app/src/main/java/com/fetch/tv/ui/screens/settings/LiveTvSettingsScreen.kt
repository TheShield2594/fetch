package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.core.livetv.LiveTvSettingsDataStore

/** Settings, Live TV (#1692): everything about it in one place, where its empty guide sends people. */
@Composable
internal fun LiveTvSettingsContent(
    initialFocusRequester: FocusRequester? = null,
    viewModel: LiveTvSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var editingTeams by remember { mutableStateOf(false) }
    var editingGuide by remember { mutableStateOf<LiveTvGuideAddon?>(null) }

    SettingsPage(
        title = stringResource(R.string.live_tv_title),
        subtitle = stringResource(R.string.live_tv_settings_subtitle)
    ) {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            // Like YouTube, Live TV is in the sidebar only when there is something to show (#660).
            SettingsToggleRow(
                title = stringResource(R.string.layout_live_tv),
                subtitle = stringResource(
                    if (state.available) R.string.layout_live_tv_sub else R.string.layout_live_tv_sub_no_source
                ),
                checked = state.enabled,
                onToggle = { viewModel.setEnabled(!state.enabled) },
                modifier = initialFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier
            )
            SettingsToggleRow(
                title = stringResource(R.string.live_tv_start_last_title),
                subtitle = stringResource(R.string.live_tv_start_last_sub),
                checked = state.startOnLastChannel,
                enabled = state.enabled,
                onToggle = { viewModel.setStartOnLastChannel(!state.startOnLastChannel) }
            )
            SettingsActionRow(
                title = stringResource(R.string.live_tv_teams_title),
                subtitle = stringResource(R.string.live_tv_teams_sub),
                value = state.favouriteTeams.joinToString(", ").ifEmpty { stringResource(R.string.live_tv_teams_none) },
                enabled = state.enabled,
                onClick = { editingTeams = true }
            )
        }
        // Addons have no guide in the Stremio protocol, so each can be given an XMLTV file (#684).
        if (state.guideAddons.isNotEmpty()) {
            SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
                state.guideAddons.forEach { addon ->
                    SettingsActionRow(
                        title = stringResource(R.string.live_tv_xmltv_title),
                        subtitle = stringResource(R.string.live_tv_xmltv_sub, addon.name),
                        value = addon.xmltvUrl?.let(::guideHost) ?: stringResource(R.string.live_tv_xmltv_not_set),
                        enabled = state.enabled,
                        onClick = { editingGuide = addon }
                    )
                }
            }
        }
    }

    if (editingTeams) {
        SettingsTextDialog(
            title = stringResource(R.string.live_tv_teams_title),
            subtitle = stringResource(R.string.live_tv_teams_dialog),
            initialValue = state.favouriteTeams.joinToString(", "),
            placeholder = stringResource(R.string.live_tv_teams_placeholder),
            onSave = { value ->
                viewModel.setFavouriteTeams(value)
                editingTeams = false
            },
            onDismiss = { editingTeams = false }
        )
    }
    editingGuide?.let { addon ->
        XmltvGuideDialog(
            addon = addon,
            onSave = { url ->
                viewModel.setXmltvUrl(addon.baseUrl, url)
                editingGuide = null
            },
            onDismiss = { editingGuide = null }
        )
    }
}

@Composable
private fun XmltvGuideDialog(addon: LiveTvGuideAddon, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var invalid by remember { mutableStateOf(false) }
    // Clear empties the field and Save with it empty removes the guide, as in every text setting.
    SettingsTextDialog(
        title = stringResource(R.string.live_tv_xmltv_title),
        subtitle = stringResource(R.string.live_tv_xmltv_dialog_subtitle, addon.name),
        initialValue = addon.xmltvUrl.orEmpty(),
        placeholder = "https://…/guide.xml.gz",
        keyboardType = KeyboardType.Uri,
        onSave = { value ->
            if (value.isBlank() || LiveTvSettingsDataStore.isValidXmltvUrl(value)) onSave(value) else invalid = true
        },
        onDismiss = onDismiss,
        errorMessage = if (invalid) stringResource(R.string.live_tv_xmltv_invalid) else null,
        onValueEdited = { invalid = false }
    )
}

/** The host of a guide address, which is short enough for a settings row. */
private fun guideHost(url: String): String =
    runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url
