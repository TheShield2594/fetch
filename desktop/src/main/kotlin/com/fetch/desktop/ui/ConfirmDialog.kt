package com.fetch.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.i18n.tr

/**
 * The button that does something that can't be undone (Delete, Remove, Disconnect, Reset), in
 * the error tone (#900). Only inside a [ConfirmDialog]: a page's own button asks first.
 */
@Composable
internal fun DestructiveButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(50)
    Text(
        tr(text),
        color = readableOn(listOf(FetchPalette.Error)),
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        maxLines = 1,
        modifier = modifier
            .clip(shape)
            .background(if (hovered) FetchPalette.Error.copy(alpha = 0.85f) else FetchPalette.Error)
            .then(if (hovered) Modifier.border(2.dp, Color.White, shape) else Modifier)
            .fetchFocusRing(interaction, shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 24.dp, vertical = 13.dp)
    )
}

/**
 * Settings' one confirmation for a destructive action (#900): [title] asks, [message] says what
 * goes, the safe button ([dismissLabel]) has focus when it opens, so Enter or Esc keeps things as
 * they are, and the [confirmLabel] button is in the error tone. [onConfirm] runs after the dialog
 * has closed itself.
 */
@Composable
internal fun ConfirmDialog(
    title: String,
    message: String?,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    dismissLabel: String = "Cancel"
) {
    val safe = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // Once the dialog is laid out.
        withFrameNanos { }
        runCatching { safe.requestFocus() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = FetchPalette.SurfaceRaised,
        title = { Text(title, color = FetchPalette.TextPrimary) },
        text = message?.let { { Text(it, color = FetchPalette.TextSecondary) } },
        confirmButton = {
            DestructiveButton(confirmLabel, onClick = {
                onDismiss()
                onConfirm()
            })
        },
        dismissButton = { SecondaryButton(dismissLabel, onClick = onDismiss, modifier = Modifier.focusRequester(safe)) }
    )
}

/** One destructive action waiting for its [ConfirmDialog]. Texts are translated where they're made. */
internal data class ConfirmRequest(
    val title: String,
    val message: String?,
    val confirmLabel: String,
    val onConfirm: () -> Unit
)

/** Asks before a destructive action: [ask] opens a [ConfirmDialog] and runs the action on its confirm. */
@Stable
internal class ConfirmAsker {
    var pending: ConfirmRequest? by mutableStateOf(null)
        internal set

    /** [title] and [message] are shown as given (already translated); [confirmLabel] is translated. */
    fun ask(title: String, message: String?, confirmLabel: String, onConfirm: () -> Unit) {
        pending = ConfirmRequest(title, message, confirmLabel, onConfirm)
    }

    /** "Disconnect Trakt?", as on TV (`settings_confirm_disconnect_*`). */
    fun askDisconnect(name: String, onConfirm: () -> Unit) = ask(
        tr("Disconnect %1\$s?", name),
        tr("Fetch stops syncing with it on this profile. You can connect again at any time."),
        "Disconnect",
        onConfirm
    )
}

/**
 * A [ConfirmAsker] for this composable, drawing its dialog while one is asked. The dialog is a
 * window of its own, so where in a page this is called doesn't matter.
 */
@Composable
internal fun rememberConfirm(): ConfirmAsker {
    val asker = remember { ConfirmAsker() }
    asker.pending?.let { request ->
        ConfirmDialog(
            request.title,
            request.message,
            request.confirmLabel,
            onConfirm = request.onConfirm,
            onDismiss = { asker.pending = null }
        )
    }
    return asker
}
