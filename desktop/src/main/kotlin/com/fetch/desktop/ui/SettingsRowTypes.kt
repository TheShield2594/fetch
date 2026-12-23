package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.i18n.tr

/*
 * Settings' row types (#900), one control for each kind of value:
 * - on or off: SettingsToggle;
 * - two to four choices: SettingsSegmented, the choices side by side;
 * - more choices: SettingsChoice, a menu;
 * - a number: SettingsStepper, − and + around the value;
 * - free text: TextRow (SettingsTextField's one commit rule);
 * - another page: a SettingsRow with a Chevron, and only then.
 * The choice rows are one keyboard stop each, whose Left and Right step the value.
 */

/** The most choices a [SettingsSegmented] row shows side by side; more go in a menu. */
internal const val MaxSegments = 4

/** Stepping through a row's choices with Left and Right (pure, for tests). */
internal object OptionSteps {
    /**
     * The value [step] places from [selected] among [values], or null at either end or when
     * [selected] isn't one of them: the arrow is then left for Settings' own focus moves.
     */
    fun <T> next(values: List<T>, selected: T, step: Int): T? {
        val at = values.indexOf(selected)
        if (step == 0 || at < 0) return null
        return values.getOrNull(at + step)
    }

    /** The value after [selected], wrapping round: Enter on a segmented row. */
    fun <T> cycle(values: List<T>, selected: T): T? {
        if (values.isEmpty()) return null
        val at = values.indexOf(selected)
        return values[(at + 1).mod(values.size)]
    }

    /** -1 for Left, 1 for Right, 0 for any other key or a key with a modifier held. */
    fun direction(event: KeyEvent): Int = when {
        !event.isPlainKeyDown() -> 0
        event.key == Key.DirectionLeft -> -1
        event.key == Key.DirectionRight -> 1
        else -> 0
    }
}

/** A choice row's Left and Right: true when the value stepped. */
internal fun <T> stepKey(options: List<DropdownOption<T>>, selected: T, onSelect: (T) -> Unit): (KeyEvent) -> Boolean = { event ->
    val next = OptionSteps.next(options.map { it.value }, selected, OptionSteps.direction(event))
    if (next == null) false else {
        onSelect(next)
        true
    }
}

/**
 * A setting with two to four choices (#900), shown side by side with the current one filled.
 * Click a choice to pick it; from the keyboard the row is one stop whose Left and Right step
 * the value and whose Enter moves to the next.
 */
@Composable
fun <T> SettingsSegmented(
    title: String,
    description: String? = null,
    selected: T,
    options: List<DropdownOption<T>>,
    onSelect: (T) -> Unit
) {
    SettingsRow(
        title,
        description,
        onClick = { OptionSteps.cycle(options.map { it.value }, selected)?.let(onSelect) },
        onKey = stepKey(options, selected, onSelect),
        value = options.firstOrNull { it.value == selected }?.let { tr(it.label) } ?: "—"
    ) {
        SegmentedChoices(selected, options, onSelect)
    }
}

/** The choices of a [SettingsSegmented] row, or of a dialog's two-to-four-way choice. */
@Composable
internal fun <T> SegmentedChoices(selected: T, options: List<DropdownOption<T>>, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(50)
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.clip(shape).background(FetchPalette.TextPrimary.copy(alpha = 0.08f)).padding(3.dp)
    ) {
        options.forEach { option ->
            val on = option.value == selected
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            Text(
                tr(option.label),
                fontSize = 14.sp,
                maxLines = 1,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                color = if (on) FetchPalette.OnAccent else FetchPalette.TextPrimary,
                modifier = Modifier
                    .clip(shape)
                    .background(
                        when {
                            on -> FetchPalette.Accent
                            hovered -> FetchPalette.TextPrimary.copy(alpha = 0.12f)
                            else -> Color.Transparent
                        }
                    )
                    .hoverable(interaction)
                    // The row is the keyboard stop; its arrows step the value.
                    .focusProperties { canFocus = false }
                    .choice(on)
                    .clickable(interactionSource = interaction, indication = null, role = Role.RadioButton) { if (!on) onSelect(option.value) }
                    .pointerHoverIcon(PointerIcon.Hand)
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

/**
 * A number setting (#900): − and + either side of the value, stepping through [options] in
 * order. Left and Right step it from the keyboard, as on a choice row; at either end the arrow
 * goes on to Settings' focus moves, so Left still reaches the rail.
 */
@Composable
fun <T> SettingsStepper(
    title: String,
    description: String? = null,
    selected: T,
    options: List<DropdownOption<T>>,
    onSelect: (T) -> Unit
) {
    val values = options.map { it.value }
    val shown = options.firstOrNull { it.value == selected }?.let { tr(it.label) } ?: "—"
    SettingsRow(title, description, onKey = stepKey(options, selected, onSelect), value = shown) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StepButton("−", "Less", enabled = OptionSteps.next(values, selected, -1) != null) {
                OptionSteps.next(values, selected, -1)?.let(onSelect)
            }
            Text(
                shown,
                color = FetchPalette.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.widthIn(min = 84.dp)
            )
            StepButton("+", "More", enabled = OptionSteps.next(values, selected, 1) != null) {
                OptionSteps.next(values, selected, 1)?.let(onSelect)
            }
        }
    }
}

@Composable
private fun StepButton(symbol: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(SettingsIconButtonSize)
            .clip(CircleShape)
            .background(if (hovered && enabled) FetchPalette.TextPrimary.copy(alpha = 0.18f) else FetchPalette.TextPrimary.copy(alpha = 0.08f))
            .hoverable(interaction)
            .named(settingControlName(tr(description)))
            .focusProperties { canFocus = false }
            .clickable(enabled = enabled, interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .alpha(if (enabled) 1f else 0.35f)
    ) {
        Text(symbol, color = FetchPalette.TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * Settings' one free-text row (#900): the field saves on Enter or when it loses focus, Esc puts
 * the saved text back ([SettingsTextField]). A [masked] value (a key, a client ID) shows dots
 * with a Show / Hide button beside it. [isError] shows the description in the error colour (a
 * failed check); [showSaved] is off where the save is checked first and the description says how
 * it went.
 */
@Composable
internal fun TextRow(
    title: String,
    description: String?,
    value: String,
    masked: Boolean = false,
    width: androidx.compose.ui.unit.Dp = SettingsFieldWidth.Standard,
    isError: Boolean = false,
    showSaved: Boolean = true,
    autoFocus: Boolean = false,
    onFinish: (() -> Unit)? = null,
    onCommit: (String) -> Unit
) {
    var revealed by remember { mutableStateOf(false) }
    SettingsRow(title, description, descriptionIsError = isError) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingsTextField(
                value,
                onCommit,
                width = width,
                masked = masked && !revealed,
                autoFocus = autoFocus,
                showSaved = showSaved,
                onFinish = onFinish
            )
            if (masked) RevealButton(revealed) { revealed = !revealed }
        }
    }
}

/** Show / Hide beside a masked field (#900), as the TV's `action_show_secret`. */
@Composable
internal fun RevealButton(revealed: Boolean, onClick: () -> Unit) {
    SecondaryButton(if (revealed) "Hide" else "Show", onClick = onClick)
}
