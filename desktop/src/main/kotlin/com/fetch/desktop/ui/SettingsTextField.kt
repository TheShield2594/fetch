package com.fetch.desktop.ui

import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * The settings text fields' widths (#895): [Standard] for names, keys and lists, [Wide] for a
 * URL pattern.
 */
internal object SettingsFieldWidth {
    val Standard: Dp = 320.dp
    val Wide: Dp = 420.dp
}

/** When a settings text field has an edit to save (#892); pure, for tests. */
internal object TextCommit {
    /** Both Enter keys: the main one and the numpad's. */
    fun isEnter(key: Key): Boolean = key == Key.Enter || key == Key.NumPadEnter

    /**
     * The text to save from [text], or null when there is nothing new: it matches the saved
     * [value] or was just saved ([lastSaved]: Enter then the field leaving the screen saves once).
     */
    fun pending(text: String, value: String, lastSaved: String?): String? =
        text.trim().takeIf { it != value && it != lastSaved }
}

/** Whether a [SettingsTextField] has focus: Esc then puts its text back instead of leaving the page. */
internal object SettingsTextFocus {
    @Volatile var active: Boolean = false
}

/** Runs [action] on Enter or the numpad's Enter (#892); other keys pass through. */
internal fun Modifier.onEnterKey(action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown && TextCommit.isEnter(event.key)) {
        action()
        true
    } else false
}

/**
 * The settings' one-line text field (#892): saves on Enter (either Enter key) and when it loses
 * focus, puts the saved text back on Esc, and saves an edit still in it when it leaves the screen
 * (a rail click, a search result) without losing focus first. "Saved" shows briefly after.
 * [onFinish] runs after Enter, a blur or Esc, changed or not (an inline rename ends with it).
 */
@Composable
internal fun SettingsTextField(
    value: String,
    onCommit: (String) -> Unit,
    width: Dp = SettingsFieldWidth.Standard,
    masked: Boolean = false,
    autoFocus: Boolean = false,
    /** Off where the save is checked first and the row says how it went. */
    showSaved: Boolean = true,
    onFinish: (() -> Unit)? = null
) {
    var text by remember(value) { mutableStateOf(value) }
    var lastSaved by remember(value) { mutableStateOf<String?>(null) }
    var focused by remember { mutableStateOf(false) }
    var savedShown by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val focus = remember { FocusRequester() }
    val latestValue by rememberUpdatedState(value)
    val latestCommit by rememberUpdatedState(onCommit)

    fun save(): Boolean {
        val pending = TextCommit.pending(text, value, lastSaved) ?: return false
        lastSaved = pending
        onCommit(pending)
        savedShown = showSaved
        return true
    }

    if (autoFocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(savedShown) {
        if (savedShown) {
            delay(2_000)
            savedShown = false
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (focused) SettingsTextFocus.active = false
            // The page went away with the edit still in the field (text is read live: Esc has put it back).
            TextCommit.pending(text, latestValue, lastSaved)?.let(latestCommit)
        }
    }
    Announce(if (savedShown) tr("Saved") else null)
    val name = LocalSettingName.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (savedShown) Text(tr("Saved"), color = FetchPalette.TextMuted, fontSize = 13.sp)
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            singleLine = true,
            visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 15.sp),
            cursorBrush = SolidColor(FetchPalette.Accent),
            modifier = Modifier
                .then(if (name != null) Modifier.named(name) else Modifier)
                .width(width)
                .focusRequester(focus)
                .clip(RoundedCornerShape(8.dp))
                .background(FetchPalette.Background)
                .border(1.dp, FetchPalette.ControlOutline, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when {
                        TextCommit.isEnter(event.key) -> {
                            save()
                            onFinish?.invoke()
                            true
                        }
                        event.key == Key.Escape -> {
                            text = value
                            focusManager.clearFocus()
                            onFinish?.invoke()
                            true
                        }
                        else -> false
                    }
                }
                .onFocusChanged { state ->
                    val was = focused
                    focused = state.isFocused
                    SettingsTextFocus.active = state.isFocused
                    // Only a real blur: the first call, on being placed, is "not focused" too.
                    if (was && !state.isFocused) {
                        save()
                        onFinish?.invoke()
                    }
                }
        )
    }
}

/**
 * A plain one-line input for forms and dialogs that save with their own button (#904): unlike
 * [SettingsTextField] it saves nothing itself, it reports every edit through [onChange].
 * [placeholder] is shown as given (already translated). [onEnter] runs on either Enter key.
 */
@Composable
internal fun InputField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    secret: Boolean = false,
    /** What a screen reader calls it: the setting's title or the [placeholder] when not given. */
    name: String = LocalSettingName.current ?: placeholder,
    onEnter: () -> Unit = {}
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(color = FetchPalette.TextPrimary, fontSize = 16.sp),
        cursorBrush = SolidColor(FetchPalette.Accent),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password) else KeyboardOptions.Default,
        decorationBox = { field ->
            Box {
                if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = FetchPalette.TextMuted, fontSize = 16.sp)
                field()
            }
        },
        modifier = modifier.named(name).clip(RoundedCornerShape(8.dp)).background(FetchPalette.Background)
            .border(1.dp, FetchPalette.ControlOutline, RoundedCornerShape(8.dp)).padding(12.dp)
            .onEnterKey(onEnter)
    )
}
