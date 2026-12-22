@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.theme.FetchMotion
import com.fetch.tv.ui.theme.FetchTheme

/**
 * The one text dialog in the TV's settings (#900): keys, client IDs, server addresses, the
 * auto-play pattern and release groups all use it, so each follows the same rules.
 *
 * - **Buttons**: Cancel, Clear and Save, in that order; Back is Cancel. Clear only empties the
 *   field, so nothing is stored until Save, and Cancel always leaves the setting as it was.
 * - **Focus**: it opens on the field, not typing in it, so the keyboard doesn't cover the phone
 *   code below; OK on the field starts typing.
 * - **The OK that opened it**: its key-up is swallowed ([FetchDialog]'s `suppressFirstKeyUp`),
 *   so it can't start typing or press a button the moment the dialog appears.
 * - **Secrets** are masked, with Show and Hide to check what was typed.
 * - **The phone**: the phone-hub code sits under the field, so it can be typed on a phone.
 *
 * [onSave] gets the text as typed; the caller checks it, shows [errorMessage] when it is wrong,
 * and closes the dialog when it is saved. [aboveField] is for choices that fill the field, such
 * as the auto-play pattern's presets.
 */
@Composable
internal fun SettingsTextDialog(
    title: String,
    subtitle: String?,
    initialValue: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
    placeholder: String = "",
    secret: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    errorMessage: String? = null,
    onValueEdited: () -> Unit = {},
    saving: Boolean = false,
    /** What the main button says, when saving isn't what it does. */
    saveLabel: String? = null,
    width: Dp = FetchTheme.sizes.settings.textDialogWidth,
    aboveField: @Composable ColumnScope.(setValue: (String) -> Unit) -> Unit = {}
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    var revealed by remember { mutableStateOf(false) }
    val fieldFocusRequester = remember { FocusRequester() }
    val edit: (String) -> Unit = { text ->
        value = text
        onValueEdited()
    }
    val save = { if (!saving) onSave(value) }

    LaunchedEffect(Unit) { fieldFocusRequester.requestFocusAfterFrames() }

    FetchDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = subtitle,
        width = width,
        suppressFirstKeyUp = true,
        scrollable = true
    ) {
        aboveField(edit)
        SettingsTextField(
            value = value,
            onValueChange = edit,
            placeholder = placeholder,
            keyboardType = keyboardType,
            masked = secret && !revealed,
            onImeAction = save,
            modifier = Modifier.focusRequester(fieldFocusRequester)
        )
        SettingsInputErrorText(errorMessage)
        PhoneTypingHint()
        SettingsDialogActionRow {
            if (secret) {
                SettingsDialogActionButton(
                    text = stringResource(if (revealed) R.string.action_hide_secret else R.string.action_show_secret),
                    onClick = { revealed = !revealed }
                )
                Spacer(modifier = Modifier.weight(1f))
            }
            SettingsDialogActionButton(text = stringResource(R.string.action_cancel), onClick = onDismiss)
            SettingsDialogActionButton(
                text = stringResource(R.string.action_clear),
                onClick = {
                    edit("")
                    fieldFocusRequester.requestFocus()
                }
            )
            SettingsDialogActionButton(
                text = saveLabel ?: stringResource(if (saving) R.string.action_saving else R.string.action_save),
                onClick = save,
                primary = true
            )
        }
    }
}

/**
 * A single-line field for the settings dialogs. Selecting it focuses the box; OK starts typing
 * and brings up the keyboard. [masked] hides the text, as a password field does.
 */
@Composable
internal fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    masked: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onImeAction: () -> Unit = {}
) {
    var isInputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(FetchTheme.radii.sm)

    Card(
        onClick = { inputFocusRequester.requestFocus() },
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isInputFocused = it.isFocused || it.hasFocus },
        colors = CardDefaults.colors(
            containerColor = FetchTheme.colors.BackgroundElevated,
            focusedContainerColor = FetchTheme.colors.BackgroundElevated
        ),
        border = CardDefaults.border(
            border = Border(border = BorderStroke(FetchTheme.strokes.hairline, FetchTheme.colors.Border), shape = shape),
            focusedBorder = Border(border = FetchTheme.focusRing.border(), shape = shape)
        ),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = FetchMotion.tokens.reducedMotionScale)
    ) {
        Box(modifier = Modifier.padding(FetchTheme.spacing.md)) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(inputFocusRequester)
                    .onKeyEvent { event ->
                        event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                            event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                    },
                singleLine = true,
                visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = KeyboardActions(
                    onDone = {
                        keyboardController?.hide()
                        onImeAction()
                    },
                    onNext = {
                        keyboardController?.hide()
                        onImeAction()
                    }
                ),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = FetchTheme.colors.TextPrimary,
                    textDirection = TextDirection.Content
                ),
                cursorBrush = SolidColor(if (isInputFocused) FetchTheme.colors.Primary else Color.Transparent),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = FetchTheme.colors.TextTertiary
                        )
                    }
                    innerTextField()
                }
            )
        }
    }
}

/** A stored secret on its row: its last four characters, or [notSetLabel] when there is none. */
internal fun maskedSecret(value: String, notSetLabel: String): String {
    val trimmed = value.trim()
    if (trimmed.isBlank()) return notSetLabel
    return if (trimmed.length <= 4) "••••" else "••••••${trimmed.takeLast(4)}"
}
