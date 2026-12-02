@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

@Composable
fun MDBListSettingsContent(
    viewModel: MDBListSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null,
    essentialMode: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var showApiKeyDialog by remember { mutableStateOf(false) }

    val mdbListState = rememberLazyListState()
    SettingsLazyPage(
        title = stringResource(R.string.mdblist_title),
        subtitle = stringResource(R.string.mdblist_subtitle),
        listState = mdbListState
    ) {
        item(key = "mdblist_enabled") {
            SettingsToggleRow(
                title = stringResource(R.string.mdblist_enable_title),
                subtitle = stringResource(R.string.mdblist_enable_subtitle),
                checked = uiState.enabled,
                onToggle = { viewModel.onEvent(MDBListSettingsEvent.ToggleEnabled(!uiState.enabled)) },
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

        item(key = "mdblist_api_key") {
            SettingsActionRow(
                title = stringResource(R.string.mdblist_api_key_title),
                subtitle = stringResource(R.string.mdblist_ratings_credentials_subtitle),
                value = maskedSecret(uiState.apiKey, stringResource(
                    if (uiState.isConnected) R.string.mdblist_ratings_connected_account
                    else R.string.mdblist_not_set
                )),
                onClick = { showApiKeyDialog = true },
                enabled = uiState.enabled
            )
        }
        // The rows below are off with the switch: say so, not only dim them (#888).
        if (!uiState.enabled) {
            item(key = "mdblist_disabled_note") {
                SettingsNote(text = stringResource(R.string.mdblist_rows_need_enable))
            }
        }

        // Essential mode offers the switch and the key it needs; the rest stays in Advanced.
        if (!essentialMode) {
        item(key = "mdblist_show_on_hero") {
            SettingsToggleRow(
                title = stringResource(R.string.mdblist_show_on_hero_title),
                subtitle = stringResource(R.string.mdblist_show_on_hero_subtitle),
                checked = uiState.showOnHero,
                enabled = uiState.enabled,
                onToggle = { viewModel.onEvent(MDBListSettingsEvent.ToggleShowOnHero(!uiState.showOnHero)) }
            )
        }

        item(key = "mdblist_rating_order_header") {
            Text(
                text = stringResource(R.string.mdblist_rating_order_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = FetchTheme.colors.TextSecondary,
                modifier = Modifier.padding(top = FetchTheme.spacing.sm, bottom = FetchTheme.spacing.xxs)
            )
        }

        items(
            count = uiState.ratingOrder.size,
            key = { index -> "mdblist_rating_${uiState.ratingOrder[index]}" }
        ) { index ->
            val provider = uiState.ratingOrder[index]
            val isFirst = index == 0
            val isLast = index == uiState.ratingOrder.lastIndex
            val isProviderEnabled = isRatingProviderEnabled(uiState, provider)
            val toggleEvent = toggleEventForProvider(provider, !isProviderEnabled)
            RatingOrderToggleRow(
                title = ratingProviderLabel(provider),
                checked = isProviderEnabled,
                enabled = uiState.enabled,
                onToggle = { toggleEvent?.let { viewModel.onEvent(it) } },
                onMoveUp = if (!isFirst && uiState.enabled) {
                    { viewModel.onEvent(MDBListSettingsEvent.MoveRatingUp(provider)) }
                } else null,
                onMoveDown = if (!isLast && uiState.enabled) {
                    { viewModel.onEvent(MDBListSettingsEvent.MoveRatingDown(provider)) }
                } else null
            )
        }
        }

    }

    if (showApiKeyDialog) {
        MDBListApiKeyDialog(
            currentValue = uiState.apiKey,
            viewModel = viewModel,
            onSaved = { showApiKeyDialog = false },
            onDismiss = { showApiKeyDialog = false }
        )
    }
}

@Composable
private fun MDBListApiKeyDialog(
    currentValue: String,
    viewModel: MDBListSettingsViewModel,
    onSaved: () -> Unit,
    onDismiss: () -> Unit
) {
    val validating by viewModel.validating.collectAsStateWithLifecycle()
    var showInvalid by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.validationError.collect { showInvalid = true }
    }

    // Masked like the row that shows it, with Show to check it (#900).
    SettingsTextDialog(
        title = stringResource(R.string.mdblist_dialog_title),
        subtitle = stringResource(R.string.mdblist_ratings_key_override_subtitle),
        placeholder = stringResource(R.string.mdblist_dialog_placeholder),
        initialValue = currentValue,
        secret = true,
        saving = validating,
        errorMessage = if (showInvalid) stringResource(R.string.mdblist_invalid_api_key) else null,
        onValueEdited = { showInvalid = false },
        onSave = { value -> viewModel.validateAndSaveApiKey(value, onSaved) },
        onDismiss = onDismiss
    )
}

@Composable
private fun RatingOrderToggleRow(
    title: String,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
    ) {
        // The arrows are symbols: name them for TalkBack (#888).
        val moveUpDescription = stringResource(R.string.mdblist_rating_move_up, title)
        val moveDownDescription = stringResource(R.string.mdblist_rating_move_down, title)
        SettingsToggleRow(
            title = title,
            subtitle = null,
            checked = checked,
            enabled = enabled,
            onToggle = onToggle,
            modifier = Modifier.weight(1f)
        )
        Button(
            onClick = { onMoveUp?.invoke() },
            enabled = onMoveUp != null,
            modifier = Modifier
                .width(40.dp)
                .semantics { contentDescription = moveUpDescription },
            colors = ButtonDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundElevated,
                contentColor = FetchTheme.colors.TextPrimary,
                disabledContainerColor = FetchTheme.colors.BackgroundElevated,
                disabledContentColor = FetchTheme.colors.TextTertiary
            ),
            scale = ButtonDefaults.scale(focusedScale = 1.05f),
            contentPadding = PaddingValues(0.dp)
        ) {
            Text("▲", style = MaterialTheme.typography.bodySmall)
        }
        Button(
            onClick = { onMoveDown?.invoke() },
            enabled = onMoveDown != null,
            modifier = Modifier
                .width(40.dp)
                .semantics { contentDescription = moveDownDescription },
            colors = ButtonDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundElevated,
                contentColor = FetchTheme.colors.TextPrimary,
                disabledContainerColor = FetchTheme.colors.BackgroundElevated,
                disabledContentColor = FetchTheme.colors.TextTertiary
            ),
            scale = ButtonDefaults.scale(focusedScale = 1.05f),
            contentPadding = PaddingValues(0.dp)
        ) {
            Text("▼", style = MaterialTheme.typography.bodySmall)
        }
    }
}

// Brand names stay as they are; only the generic label is translated (#888).
@Composable
private fun ratingProviderLabel(provider: String): String = when (provider) {
    "trakt" -> "Trakt"
    "imdb" -> "IMDb"
    "tmdb" -> "TMDB"
    "tomatoes" -> "Rotten Tomatoes"
    "audience" -> stringResource(R.string.mdblist_rating_audience_score)
    "letterboxd" -> "Letterboxd"
    "metacritic" -> "Metacritic"
    "mal" -> "MyAnimeList"
    else -> provider.replaceFirstChar { it.uppercase() }
}

private fun isRatingProviderEnabled(state: MDBListSettingsUiState, provider: String): Boolean = when (provider) {
    "trakt" -> state.showTrakt
    "imdb" -> state.showImdb
    "tmdb" -> state.showTmdb
    "tomatoes" -> state.showTomatoes
    "audience" -> state.showAudience
    "letterboxd" -> state.showLetterboxd
    "metacritic" -> state.showMetacritic
    "mal" -> state.showMal
    else -> false
}

private fun toggleEventForProvider(provider: String, enabled: Boolean): MDBListSettingsEvent? = when (provider) {
    "trakt" -> MDBListSettingsEvent.ToggleTrakt(enabled)
    "imdb" -> MDBListSettingsEvent.ToggleImdb(enabled)
    "tmdb" -> MDBListSettingsEvent.ToggleTmdb(enabled)
    "tomatoes" -> MDBListSettingsEvent.ToggleTomatoes(enabled)
    "audience" -> MDBListSettingsEvent.ToggleAudience(enabled)
    "letterboxd" -> MDBListSettingsEvent.ToggleLetterboxd(enabled)
    "metacritic" -> MDBListSettingsEvent.ToggleMetacritic(enabled)
    "mal" -> MDBListSettingsEvent.ToggleMal(enabled)
    else -> null
}
