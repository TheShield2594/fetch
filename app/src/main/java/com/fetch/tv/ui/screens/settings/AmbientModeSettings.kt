package com.fetch.tv.ui.screens.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.domain.model.AmbientFace
import com.fetch.tv.domain.model.AmbientModeSettings

@Composable
internal fun AmbientModeSettingsCard(
    viewModel: AmbientModeSettingsViewModel = hiltViewModel(),
    // Essential mode offers only the on/off switch.
    essentialMode: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings = uiState.settings
    var showTimeoutDialog by remember { mutableStateOf(false) }
    var showCatalogsDialog by remember { mutableStateOf(false) }
    var showFaceDialog by remember { mutableStateOf(false) }
    val selectedCatalogs = settings.catalogKeys.filter { key -> uiState.catalogs.any { it.key == key } }

    SettingsGroupCard(
        modifier = Modifier.fillMaxWidth(),
        title = stringResource(R.string.ambient_mode_title),
        subtitle = stringResource(R.string.ambient_mode_subtitle)
    ) {
        SettingsToggleRow(
            title = stringResource(R.string.ambient_mode_title),
            subtitle = stringResource(R.string.ambient_mode_enabled_subtitle),
            checked = settings.enabled,
            onToggle = { viewModel.setEnabled(!settings.enabled) }
        )
        if (settings.enabled && !essentialMode) {
            SettingsActionRow(
                title = stringResource(R.string.ambient_mode_timeout),
                subtitle = stringResource(R.string.ambient_mode_timeout_subtitle),
                value = timeoutLabel(settings.timeoutMinutes),
                onClick = { showTimeoutDialog = true }
            )
            SettingsActionRow(
                title = stringResource(R.string.ambient_mode_face),
                subtitle = stringResource(R.string.ambient_mode_face_subtitle),
                value = faceLabel(settings.face),
                onClick = { showFaceDialog = true }
            )
            SettingsActionRow(
                title = stringResource(R.string.ambient_mode_catalogs),
                // Off when there is nothing to pick: the subtitle says why (#888).
                subtitle = stringResource(
                    if (uiState.catalogs.isEmpty()) R.string.ambient_mode_catalogs_none_available
                    else R.string.ambient_mode_catalogs_subtitle
                ),
                value = if (selectedCatalogs.isEmpty()) {
                    stringResource(R.string.ambient_mode_catalogs_default)
                } else {
                    stringResource(
                        R.string.ambient_mode_catalogs_count,
                        selectedCatalogs.size,
                        AmbientModeSettings.MAX_CATALOGS
                    )
                },
                enabled = uiState.catalogs.isNotEmpty(),
                onClick = { showCatalogsDialog = true }
            )
        }
        if (!essentialMode) {
            SettingsResetButton(
                text = stringResource(R.string.playback_reset_to_default),
                confirmTitle = stringResource(R.string.playback_reset_to_default),
                onConfirm = viewModel::resetToDefaults
            )
        }
    }

    if (showTimeoutDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.ambient_mode_timeout),
            subtitle = stringResource(R.string.ambient_mode_timeout_subtitle),
            options = AmbientModeSettings.TIMEOUT_OPTIONS_MINUTES.map { minutes ->
                SettingsPickerOption(minutes, timeoutLabel(minutes))
            },
            selectedValue = settings.timeoutMinutes,
            onOptionSelected = { minutes ->
                viewModel.setTimeoutMinutes(minutes)
                showTimeoutDialog = false
            },
            onDismiss = { showTimeoutDialog = false },
            maxHeight = 360.dp
        )
    }

    if (showFaceDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.ambient_mode_face),
            subtitle = stringResource(R.string.ambient_mode_face_subtitle),
            options = AmbientFace.entries.map { face ->
                SettingsPickerOption(face, faceLabel(face))
            },
            selectedValue = settings.face ?: AmbientFace.ARTWORK,
            onOptionSelected = { face ->
                viewModel.setFace(face)
                showFaceDialog = false
            },
            onDismiss = { showFaceDialog = false }
        )
    }

    if (showCatalogsDialog) {
        SettingsMultiChoiceDialog(
            title = stringResource(R.string.ambient_mode_catalogs),
            subtitle = stringResource(R.string.ambient_mode_catalogs_dialog_subtitle),
            options = uiState.catalogs.map { catalog ->
                SettingsPickerOption(catalog.key, catalog.title, description = catalog.source)
            },
            selectedValues = selectedCatalogs,
            onValuesSelected = { keys ->
                viewModel.setCatalogKeys(keys)
                showCatalogsDialog = false
            },
            onDismiss = { showCatalogsDialog = false },
            width = 620.dp,
            maxHeight = 460.dp,
            maxSelections = AmbientModeSettings.MAX_CATALOGS
        )
    }
}

@Composable
private fun faceLabel(face: AmbientFace?): String = when (face ?: AmbientFace.ARTWORK) {
    AmbientFace.ARTWORK -> stringResource(R.string.ambient_mode_face_artwork)
    AmbientFace.CLOCK -> stringResource(R.string.ambient_mode_face_clock)
}

@Composable
private fun timeoutLabel(minutes: Int): String =
    pluralStringResource(R.plurals.ambient_mode_timeout_minutes, minutes, minutes)
