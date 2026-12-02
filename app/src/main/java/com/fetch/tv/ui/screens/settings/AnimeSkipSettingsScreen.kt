@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.R

@Composable
fun AnimeSkipSettingsContent(
    viewModel: AnimeSkipSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null
) {
    val clientId by viewModel.clientId.collectAsStateWithLifecycle()
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    var showDialog by remember { mutableStateOf(false) }

    val animeSkipListState = rememberLazyListState()
    SettingsLazyPage(
        title = stringResource(R.string.animeskip_title),
        subtitle = stringResource(R.string.animeskip_subtitle),
        listState = animeSkipListState
    ) {
        item(key = "animeskip_enabled") {
            SettingsToggleRow(
                title = stringResource(R.string.animeskip_enable_title),
                subtitle = stringResource(R.string.animeskip_enable_subtitle),
                checked = enabled,
                onToggle = { viewModel.setEnabled(!enabled) },
                modifier = Modifier
                    .padding(top = FetchTheme.spacing.xxs)
                    .then(
                        if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                })
            )
        }
        item(key = "animeskip_client_id") {
            SettingsActionRow(
                title = stringResource(R.string.animeskip_client_id_title),
                subtitle = stringResource(R.string.animeskip_client_id_subtitle),
                value = maskedSecret(clientId, stringResource(R.string.mdblist_not_set)),
                onClick = { showDialog = true },
                enabled = enabled,
                modifier = Modifier
            )
        }
        // On with no Client ID fetches nothing: say so instead of failing quietly (#888).
        if (enabled && clientId.isBlank()) {
            item(key = "animeskip_client_id_missing") {
                SettingsNote(
                    text = stringResource(R.string.animeskip_client_id_missing),
                    tone = SettingsNoteTone.Warning
                )
            }
        }

    }

    if (showDialog) {
        AnimeSkipClientIdDialog(
            currentValue = clientId,
            viewModel = viewModel,
            onSaved = { showDialog = false },
            onDismiss = {
                viewModel.cancelValidation()
                showDialog = false
            }
        )
    }
}

@Composable
private fun AnimeSkipClientIdDialog(
    currentValue: String,
    viewModel: AnimeSkipSettingsViewModel,
    onSaved: () -> Unit,
    onDismiss: () -> Unit
) {
    val validating by viewModel.validating.collectAsStateWithLifecycle()
    var showInvalid by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.validationError.collect { showInvalid = true }
    }

    // An empty ID saves without a check and turns the lookups off.
    SettingsTextDialog(
        title = stringResource(R.string.animeskip_dialog_title),
        subtitle = stringResource(R.string.animeskip_dialog_subtitle),
        placeholder = stringResource(R.string.animeskip_dialog_placeholder),
        initialValue = currentValue,
        secret = true,
        saving = validating,
        errorMessage = if (showInvalid) stringResource(R.string.animeskip_invalid_client_id) else null,
        onValueEdited = { showInvalid = false },
        onSave = { value -> viewModel.validateAndSave(value, onSaved) },
        onDismiss = onDismiss
    )
}
