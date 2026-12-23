package com.fetch.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import com.fetch.desktop.accessibility.ScreenReader
import com.fetch.desktop.i18n.tr
import com.fetch.tv.domain.model.PROFILE_AVATAR_COLORS
import com.fetch.tv.domain.model.parseHexColor as parseRgb

/*
 * What a screen reader is told about a control (#1749): its name, what kind it is, and its state.
 * AccessibleControlsSourceTest fails on a clickable without a role and on a field without a name.
 *
 * On the desktop Compose passes on the name, the role, checked and selected, and nothing else: a
 * stateDescription or liveRegion is never read out. A value goes in the name, and a message that
 * appears by itself goes through [Announce].
 */

/** The name a screen reader reads for this control, in place of its text. [name] is already translated. */
fun Modifier.named(name: String): Modifier = semantics { contentDescription = name }

/**
 * A picture or icon read as part of the text around it. A contentDescription would silence the
 * rest: a control with one anywhere inside is read by descriptions alone.
 */
fun Modifier.readAsText(words: String): Modifier = semantics { text = AnnotatedString(words) }

/**
 * One of several, of which one is picked: put it before the control's click. [role] is a tab for
 * what switches the page or panel, and a radio button for a value. Null [selected] is neither.
 */
@Composable
fun Modifier.choice(selected: Boolean?, role: Role = Role.RadioButton, say: (String) -> Unit = ScreenReader::announce): Modifier {
    if (selected == null) return this
    var focused by remember { mutableStateOf(false) }
    // Compose tells the reader nothing when this changes, so picking one would be silent.
    // A tab says it on getting the focus too: Orca reads that of a radio button only.
    var before by remember { mutableStateOf(selected) }
    LaunchedEffect(focused, selected) {
        val picked = selected && !before
        before = selected
        if (focused && selected && (picked || role == Role.Tab)) say(tr("Selected"))
    }
    return onFocusChanged { focused = it.isFocused }.semantics {
        this.selected = selected
        this.role = role
    }
}

/** Something that is on or off: put it before the control's click. */
fun Modifier.onOff(on: Boolean, role: Role = Role.Checkbox): Modifier = semantics {
    toggleableState = ToggleableState(on)
    this.role = role
}

/** The title of the setting around a control: what a bare "+", a colour or a text field belongs to. */
val LocalSettingName = staticCompositionLocalOf<String?> { null }

/** "Less, Font size": [what] with the setting it's for, when there is one. */
@Composable
internal fun settingControlName(what: String): String = listOfNotNull(what, LocalSettingName.current).joinToString(", ")

/** Has a screen reader say [text] when it appears and whenever it changes. Null says nothing. */
@Composable
fun Announce(text: String?, say: (String) -> Unit = ScreenReader::announce) {
    LaunchedEffect(text) { if (text != null) say(text) }
}

/** [Announce] for a value that was there already: only later changes are said, and only while [enabled]. */
@Composable
internal fun AnnounceChanges(text: String?, enabled: Boolean = true, say: (String) -> Unit = ScreenReader::announce) {
    val on by rememberUpdatedState(enabled)
    var before by remember { mutableStateOf(text) }
    LaunchedEffect(text) {
        if (text == before) return@LaunchedEffect
        before = text
        if (on && text != null) say(text)
    }
}

/** What to call a colour choice that shows only the colour (#1749). */
internal object ColorNames {
    /** The plain name of [rgb], in the UI language where the TV has it. */
    fun of(rgb: Int): String = tr(english(rgb))

    internal fun english(rgb: Int): String {
        val hsb = java.awt.Color.RGBtoHSB((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF, null)
        val hue = hsb[0] * 360
        return when {
            hsb[2] < 0.12f -> "Black"
            hsb[1] < 0.1f -> if (hsb[2] > 0.95f) "White" else "Gray"
            hue < 14 || hue >= 345 -> "Red"
            hue < 36 -> "Orange"
            hue < 65 -> "Yellow"
            hue < 165 -> "Green"
            hue < 200 -> "Cyan"
            hue < 250 -> "Blue"
            hue < 295 -> "Purple"
            else -> "Pink"
        }
    }

    /** The name of a "#RRGGBB", or the code itself when it isn't one. */
    fun of(hex: String): String = parseRgb(hex)?.let { of(it) } ?: hex

    /** A profile colour by the name it has on the TV, whose palette all clients share. */
    fun ofProfile(hex: String): String = profileNames.getOrNull(PROFILE_AVATAR_COLORS.indexOf(hex))?.let { tr(it) } ?: of(hex)

    internal val profileNames = listOf("Crimson", "Ocean", "Violet", "Emerald", "Amber", "Rose", "Cyan", "Brown")
}
