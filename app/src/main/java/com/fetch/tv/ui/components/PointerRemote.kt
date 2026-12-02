package com.fetch.tv.ui.components

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Pointer remotes and mice on Google TV (#665). Fetch is built around D-pad focus, so a pointer
 * drives that same focus: resting the cursor on a control focuses it, which shows the focus ring
 * and fill as the hover state, and a click activates it as OK would. Nothing here changes how the
 * D-pad works; a pointer that stays still never takes focus back from it.
 */
object PointerRemote {
    /**
     * Whether a pointer event over a control should move focus to it: the cursor arriving or moving
     * over it, from a mouse or a pointer remote (which Android reports as a mouse or a touch). A
     * control already focused, or one that can't be focused or is disabled, is left alone, and so
     * is a pointer that is pressed: that is a drag or a swipe on the touchpad, which scrolls.
     */
    fun shouldFocusOnHover(
        type: PointerEventType,
        pointer: PointerType,
        pressed: Boolean,
        focused: Boolean,
        enabled: Boolean = true
    ): Boolean {
        if (focused || !enabled || pressed) return false
        if (type != PointerEventType.Enter && type != PointerEventType.Move) return false
        return pointer == PointerType.Mouse || pointer == PointerType.Touch || pointer == PointerType.Stylus
    }
}

/**
 * Focuses the control under a pointer (see [PointerRemote]). Put it before the control's own
 * focus target in the chain (the `modifier` passed to a tv-material Surface, Button or Chip), so
 * the requester reaches it.
 */
fun Modifier.focusOnPointerHover(enabled: Boolean = true): Modifier = composed {
    val requester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val isEnabled by rememberUpdatedState(enabled)
    this
        .focusRequester(requester)
        .onFocusChanged { focused = it.hasFocus }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    // Initial pass: only looks, never consumes, so scrolling and clicks work as before.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull() ?: continue
                    if (PointerRemote.shouldFocusOnHover(event.type, change.type, change.pressed, focused, isEnabled)) {
                        // A control that can't take focus right now (a collapsed rail) just ignores it.
                        runCatching { requester.requestFocus() }
                    }
                }
            }
        }
}

/**
 * Hover focus plus click for tv-material controls (#665): their Surface acts only on the D-pad's
 * OK key, so a pointer click, which arrives as a tap, would otherwise do nothing. A tap focuses
 * the control and runs [onClick]; a long press runs [onLongClick], like holding OK.
 */
fun Modifier.pointerClickable(
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit
): Modifier = composed {
    val currentClick by rememberUpdatedState(onClick)
    val currentLongClick by rememberUpdatedState(onLongClick)
    val isEnabled by rememberUpdatedState(enabled)
    val requester = remember { FocusRequester() }
    this
        .focusOnPointerHover(enabled)
        .focusRequester(requester)
        // Keyed on whether there is a long click: without one, holding the button still clicks.
        .pointerInput(onLongClick != null) {
            detectTapGestures(
                onLongPress = if (onLongClick != null) {
                    { if (isEnabled) currentLongClick?.invoke() }
                } else {
                    null
                },
                onTap = {
                    if (isEnabled) {
                        runCatching { requester.requestFocus() }
                        currentClick()
                    }
                }
            )
        }
}
