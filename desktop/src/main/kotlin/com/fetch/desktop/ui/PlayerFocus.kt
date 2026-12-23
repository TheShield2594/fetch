package com.fetch.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo

/**
 * Where the keyboard is in the built-in player. The player's own keys work wherever it is; what
 * this settles is that it always is somewhere (Compose sends keys to nothing when the focused
 * button goes away), and that the controls stay while it is on one of them.
 */
class PlayerFocus {
    /** The player itself: the picture, with none of its buttons focused. */
    val picture = FocusRequester()
    /** The side panel that's open. */
    val panel = FocusRequester()

    /** Something in the player has the keyboard. */
    var inPlayer by mutableStateOf(false)
    /** A button, row or field has it, rather than the picture. */
    var onControl by mutableStateOf(false)
    /** A text field in a panel has it: letters are typed, not the player's keys. */
    var typing by mutableStateOf(false)
    /** A side panel has it: the arrows move in the panel, not the volume or the time. */
    var inPanel = false

    /** The panel button that has the keyboard, to go back to when its panel closes ([playerPanelButton]). */
    internal var panelButton: FocusRequester? = null

    /** Where the keyboard goes once a closed panel is gone; null when it's settled. */
    internal var returnTo: FocusRequester? by mutableStateOf(null)

    /** A button was reached with the keyboard, rather than focused by a click on it. */
    val byKeyboard: Boolean get() = onControl && KeyboardFocus.visible

    /** On to the next (or previous) button; past the last, round to the first. */
    fun move(manager: FocusManager, direction: FocusDirection) {
        if (!manager.moveFocus(direction)) picture.requestFocus()
        // Backwards from the first is the picture itself, which shows no focus: on to the last.
        if (inPlayer && !onControl) manager.moveFocus(direction)
    }
}

/** The player's [PlayerFocus]; null outside it. */
val LocalPlayerFocus = staticCompositionLocalOf<PlayerFocus?> { null }

/**
 * Keeps the keyboard somewhere useful: into a side panel opened from the keyboard and back to the
 * button that opened it; to the picture after a click, when what had it goes away, and when
 * [prompt] (something over the player that takes Enter or Escape itself) comes up.
 */
@Composable
internal fun PlayerFocusEffects(focus: PlayerFocus, panelOpen: Boolean, prompt: Boolean) {
    LaunchedEffect(focus) { focus.picture.requestFocus() }
    LaunchedEffect(prompt) { if (prompt) focus.picture.requestFocus() }
    // A click focuses what it lands on, and Space would then press it again rather than pause.
    LaunchedEffect(focus.onControl, KeyboardFocus.visible, focus.typing) {
        if (focus.onControl && !KeyboardFocus.visible && !focus.typing) focus.picture.requestFocus()
    }
    if (panelOpen) {
        DisposableEffect(focus) {
            val openedFrom = focus.panelButton
            onDispose { focus.returnTo = openedFrom?.takeIf { KeyboardFocus.visible } ?: focus.picture }
        }
        LaunchedEffect(focus) {
            withFrameNanos {}
            if (KeyboardFocus.visible) focus.panel.requestFocus()
        }
    }
    LaunchedEffect(focus.returnTo) {
        val target = focus.returnTo ?: return@LaunchedEffect
        withFrameNanos {}
        // The button may have gone with the controls.
        if (runCatching { target.requestFocus() }.getOrDefault(false).not()) focus.picture.requestFocus()
        focus.returnTo = null
    }
    // What had it is gone (Skip, a removed queue row). Not while another part of the window or
    // another window has it: asking for it then would take it from there.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focus.inPlayer, windowFocused) {
        if (focus.inPlayer || !windowFocused) return@LaunchedEffect
        withFrameNanos {}
        if (focus.inPlayer || UnfocusedKeys.focused) return@LaunchedEffect
        if (!panelOpen || !KeyboardFocus.visible || !focus.panel.requestFocus()) focus.picture.requestFocus()
    }
}

/**
 * A side panel's background: clicks on it don't reach the picture under it, and the keyboard
 * starts in it when it's opened from the keyboard ([PlayerFocusEffects]).
 */
@Composable
internal fun Modifier.playerPanel(): Modifier {
    val focus = LocalPlayerFocus.current
    return pointerInput(Unit) { detectTapGestures {} }
        .then(if (focus != null) Modifier.onFocusChanged { focus.inPanel = it.hasFocus }.focusRequester(focus.panel) else Modifier)
        // The arrows stay in it; Tab goes on to the player's buttons.
        .focusProperties { onExit = { if (requestedFocusDirection in arrowDirections.values) cancelFocusChange() } }
        .focusGroup()
}

/** On a button that opens a side panel: the keyboard comes back to it when the panel closes. */
@Composable
internal fun Modifier.playerPanelButton(): Modifier {
    val focus = LocalPlayerFocus.current ?: return this
    val requester = remember { FocusRequester() }
    return focusRequester(requester).onFocusChanged {
        if (it.isFocused) focus.panelButton = requester
        else if (focus.panelButton === requester) focus.panelButton = null
    }
}

/** On the page the player covers: Tab doesn't go to buttons nobody can see while it's [covered]. */
internal fun Modifier.underPlayer(covered: () -> Boolean): Modifier =
    focusProperties { onEnter = { if (covered()) cancelFocusChange() } }.focusGroup()

/** On a text field in a panel, so its letters don't also mute, pause or skip ([PlayerFocus.typing]). */
@Composable
internal fun Modifier.playerTextField(): Modifier {
    val focus = LocalPlayerFocus.current ?: return this
    DisposableEffect(focus) { onDispose { focus.typing = false } }
    return onFocusChanged { focus.typing = it.isFocused }
}

/** The player's own keys, which a panel over the player also passes on ([PanelLayer]). */
@Composable
internal fun Modifier.playerKeys(onKey: (KeyEvent) -> Boolean): Modifier {
    val keys by rememberUpdatedState(onKey)
    DisposableEffect(Unit) {
        val player: (KeyEvent) -> Boolean = { keys(it) }
        UnfocusedKeys.player = player
        onDispose { if (UnfocusedKeys.player === player) UnfocusedKeys.player = null }
    }
    return onKeyEvent(onKey)
}
