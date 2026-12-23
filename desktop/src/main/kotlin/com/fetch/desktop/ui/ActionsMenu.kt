package com.fetch.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalFocusManager

/** A menu entry that takes its own card away: from the keyboard, focus goes to the card beside it. */
internal class RemovingMenuItem(label: String, onClick: () -> Unit) : ContextMenuItem(label, onClick)

/** The Menu key as the window sends it. Compose's own Key.Menu is no key a desktop keyboard has. */
internal val MenuKey = Key(java.awt.event.KeyEvent.VK_CONTEXT_MENU)

/** The Menu key, or Shift+F10 on a keyboard without one. */
internal fun KeyEvent.opensMenu(): Boolean =
    isPlainKeyDown() && (key == MenuKey || key == Key.F10 && isShiftPressed)

/**
 * A card's menu (the TV's long press): right-click, or the Menu key or Shift+F10 while the card
 * has the keyboard. Use this rather than ContextMenuArea, which only a mouse can open.
 */
@Composable
internal fun ActionsMenuArea(items: () -> List<ContextMenuItem>, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    // The menu the keyboard opened. Its entries stay as they were while it fades out.
    var open by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(emptyList<ContextMenuItem>()) }
    ContextMenuArea(items = items) {
        Box(
            propagateMinConstraints = true,
            modifier = Modifier.onKeyEvent { event ->
                if (!event.opensMenu()) return@onKeyEvent false
                shown = items().ifEmpty { return@onKeyEvent false }
                open = true
                KeyboardFocus.visible = true
                true
            }
        ) {
            content()
            ActionsDropdown(shown, expanded = open, onDismiss = { open = false }) { item ->
                if (item is RemovingMenuItem) focus.moveFocus(FocusDirection.Right) || focus.moveFocus(FocusDirection.Left)
                item.onClick()
            }
        }
    }
}

/** A menu of actions that starts on its first and shows which one the keyboard is on. */
@Composable
internal fun ActionsDropdown(
    items: List<ContextMenuItem>,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPick: (ContextMenuItem) -> Unit = { it.onClick() }
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(expanded) {
        if (!expanded) return@LaunchedEffect
        // Once the menu is laid out.
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, containerColor = FetchPalette.SurfaceRaised) {
        items.forEachIndexed { index, item ->
            val interaction = remember { MutableInteractionSource() }
            DropdownMenuItem(
                text = { Text(item.label, color = FetchPalette.TextPrimary) },
                onClick = {
                    onDismiss()
                    onPick(item)
                },
                interactionSource = interaction,
                modifier = (if (index == 0) Modifier.focusRequester(first) else Modifier).fetchFocusRing(interaction)
            )
        }
    }
}
