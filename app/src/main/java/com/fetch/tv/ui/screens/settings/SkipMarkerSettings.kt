@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.R
import com.fetch.tv.data.local.DEFAULT_INTRODB_API_URL
import com.fetch.tv.data.local.SkipMarkerSettingsDataStore
import com.fetch.tv.data.local.normalizeIntroDbUrl
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SkipMarkerSettingsViewModel @Inject constructor(
    private val dataStore: SkipMarkerSettingsDataStore
) : ViewModel() {
    val introDbUrlOverride: StateFlow<String> = dataStore.introDbUrlOverride
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")
    val introDbBaseUrl: StateFlow<String> = dataStore.introDbBaseUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DEFAULT_INTRODB_API_URL)
    val introDbApiKey: StateFlow<String> = dataStore.introDbApiKey
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Saves [url] as the server override; returns false when it is not an http(s) address. */
    fun setIntroDbUrlOverride(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isNotEmpty() && normalizeIntroDbUrl(trimmed) == null) return false
        viewModelScope.launch { dataStore.setIntroDbUrlOverride(normalizeIntroDbUrl(trimmed).orEmpty()) }
        return true
    }

    fun setIntroDbApiKey(key: String) {
        viewModelScope.launch { dataStore.setIntroDbApiKey(key) }
    }
}

/** Advanced settings group for the community marker server (IntroDB) and the key to submit to it. */
@Composable
internal fun SkipMarkerSettingsGroup(
    viewModel: SkipMarkerSettingsViewModel = hiltViewModel()
) {
    val override by viewModel.introDbUrlOverride.collectAsStateWithLifecycle()
    val baseUrl by viewModel.introDbBaseUrl.collectAsStateWithLifecycle()
    val apiKey by viewModel.introDbApiKey.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<SkipMarkerField?>(null) }
    // Reset whenever a dialog opens or closes, so an old error never shows on a fresh dialog.
    var serverInvalid by remember(editing) { mutableStateOf(false) }

    // Under Player › Skip segments, next to the other skip settings, rather than in Advanced (#902).
    SettingsSectionLabel(text = stringResource(R.string.advanced_section_skip_markers))
    run {
        SettingsActionRow(
            title = stringResource(R.string.advanced_introdb_server),
            subtitle = stringResource(R.string.advanced_introdb_server_subtitle),
            value = if (override.isBlank()) {
                stringResource(R.string.advanced_introdb_server_default, hostOf(baseUrl))
            } else {
                hostOf(override)
            },
            onClick = { editing = SkipMarkerField.SERVER }
        )
        SettingsActionRow(
            title = stringResource(R.string.advanced_introdb_api_key),
            subtitle = stringResource(R.string.advanced_introdb_api_key_subtitle),
            value = maskedSecret(apiKey, stringResource(R.string.mdblist_not_set)),
            onClick = { editing = SkipMarkerField.API_KEY }
        )
    }

    when (editing) {
        SkipMarkerField.SERVER -> SettingsTextDialog(
            title = stringResource(R.string.advanced_introdb_server),
            subtitle = stringResource(R.string.advanced_introdb_server_dialog_subtitle),
            placeholder = DEFAULT_INTRODB_API_URL,
            initialValue = override,
            keyboardType = KeyboardType.Uri,
            // Empty goes back to the default server.
            onSave = { value ->
                if (viewModel.setIntroDbUrlOverride(value)) {
                    editing = null
                } else {
                    serverInvalid = true
                }
            },
            errorMessage = if (serverInvalid) stringResource(R.string.advanced_introdb_server_invalid) else null,
            onValueEdited = { serverInvalid = false },
            onDismiss = { editing = null }
        )
        SkipMarkerField.API_KEY -> SettingsTextDialog(
            title = stringResource(R.string.advanced_introdb_api_key),
            subtitle = stringResource(R.string.advanced_introdb_api_key_dialog_subtitle),
            placeholder = "idb_…",
            initialValue = apiKey,
            keyboardType = KeyboardType.Password,
            secret = true,
            onSave = { value -> viewModel.setIntroDbApiKey(value.trim()); editing = null },
            onDismiss = { editing = null }
        )
        null -> Unit
    }
}

private enum class SkipMarkerField { SERVER, API_KEY }

private fun hostOf(url: String): String =
    runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: url
