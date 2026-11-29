@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.ui.theme.FetchTheme

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchDialog

@Composable
fun AnimeSkipSettingsContent(
    viewModel: AnimeSkipSettingsViewModel = hiltViewModel(),
    initialFocusRequester: FocusRequester? = null
) {
    val clientId by viewModel.clientId.collectAsStateWithLifecycle()
    val enabled by viewModel.enabled.collectAsStateWithLifecycle()
    var showDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SettingsDetailHeader(
            title = stringResource(R.string.animeskip_title),
            subtitle = stringResource(R.string.animeskip_subtitle)
        )

        SettingsGroupCard(
            modifier = Modifier.fillMaxWidth().weight(1f)
        ) {
            val animeSkipListState = rememberLazyListState()
            SettingsRowTargetScroller(animeSkipListState)
            Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = animeSkipListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = FetchTheme.spacing.sm),
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                        value = maskClientId(clientId, stringResource(R.string.mdblist_not_set)),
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
            SettingsVerticalScrollIndicators(state = animeSkipListState)
            }
        }
    }

    if (showDialog) {
        AnimeSkipClientIdDialog(
            currentValue = clientId,
            viewModel = viewModel,
            onSaved = { showDialog = false },
            onClear = { viewModel.validateAndSave("") {}; showDialog = false },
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
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember(currentValue) { mutableStateOf(currentValue) }
    var isInputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val validating by viewModel.validating.collectAsStateWithLifecycle()
    var showInvalid by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.validationError.collect { showInvalid = true }
    }

    FetchDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.animeskip_dialog_title),
        subtitle = stringResource(R.string.animeskip_dialog_subtitle),
        width = 700.dp
    ) {
        Card(
            onClick = { inputFocusRequester.requestFocus() },
            modifier = Modifier.fillMaxWidth().onFocusChanged { isInputFocused = it.isFocused || it.hasFocus },
            colors = CardDefaults.colors(
                containerColor = FetchTheme.colors.BackgroundElevated,
                focusedContainerColor = FetchTheme.colors.BackgroundElevated
            ),
            border = CardDefaults.border(
                border = Border(
                    border = androidx.compose.foundation.BorderStroke(FetchTheme.spacing.hairline, FetchTheme.colors.Border),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(FetchTheme.radii.sm)
                ),
                focusedBorder = Border(
                    border = FetchTheme.focusRing.border(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(FetchTheme.radii.sm)
                )
            ),
            shape = CardDefaults.shape(androidx.compose.foundation.shape.RoundedCornerShape(FetchTheme.radii.sm)),
            scale = CardDefaults.scale(focusedScale = 1f)
        ) {
            Box(modifier = Modifier.padding(horizontal = FetchTheme.spacing.md, vertical = FetchTheme.spacing.md)) {
                BasicTextField(
                    value = value,
                    onValueChange = {
                        value = it
                        showInvalid = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .onKeyEvent { event ->
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                                event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                        },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = FetchTheme.colors.TextPrimary,
                        textDirection = TextDirection.Content
                    ),
                    cursorBrush = SolidColor(
                        if (isInputFocused) FetchTheme.colors.Primary
                        else androidx.compose.ui.graphics.Color.Transparent
                    ),
                    decorationBox = { innerTextField ->
                        if (value.isBlank()) {
                            Text(
                                text = stringResource(R.string.animeskip_dialog_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = FetchTheme.colors.TextTertiary
                            )
                        }
                        innerTextField()
                    }
                )
            }
        }

        SettingsInputErrorText(if (showInvalid) stringResource(R.string.animeskip_invalid_client_id) else null)
        PhoneTypingHint()

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundElevated,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) { Text(stringResource(R.string.action_cancel)) }
            Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
            Button(
                onClick = onClear,
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundElevated,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) { Text(stringResource(R.string.action_clear)) }
            Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
            Button(
                onClick = { if (!validating) viewModel.validateAndSave(value, onSaved) },
                colors = ButtonDefaults.colors(
                    containerColor = FetchTheme.colors.BackgroundCard,
                    contentColor = FetchTheme.colors.TextPrimary
                )
            ) {
                Text(if (validating) stringResource(R.string.action_saving) else stringResource(R.string.action_save))
            }
        }
    }
}

private fun maskClientId(key: String, notSetLabel: String): String {
    val trimmed = key.trim()
    if (trimmed.isBlank()) return notSetLabel
    return if (trimmed.length <= 4) "••••" else "••••••${trimmed.takeLast(4)}"
}
