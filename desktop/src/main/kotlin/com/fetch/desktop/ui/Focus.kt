package com.fetch.desktop.ui

import com.fetch.tv.ui.brand.FocusSpec
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * Whether focus is being moved with the keyboard (#889). The focus ring shows only then: a click
 * also focuses what it lands on, and a ring following the mouse around would be noise.
 * [trackKeyboardFocus] at the window's root keeps it up to date.
 */
object KeyboardFocus {
    var visible by mutableStateOf(false)
        internal set

    private val focusKeys = setOf(
        Key.Tab, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Enter, Key.NumPadEnter
    )

    /**
     * Tab, the arrows and Enter: the keys that say "I am finding my way with the keyboard". Enter
     * is here because pressing it moves on (a wizard step, a dialog) to a screen that puts focus
     * somewhere, and that somewhere should show.
     */
    fun movesFocus(key: Key): Boolean = key in focusKeys

    /**
     * For the window's own preview of every key. [trackKeyboardFocus] sits on the app's page, and
     * keys pressed in a menu, a dialog or the profile picker never pass through that. Takes nothing.
     */
    fun onWindowKey(event: KeyEvent): Boolean {
        if (event.type == KeyEventType.KeyDown && movesFocus(event.key)) visible = true
        return false
    }
}

/** Shows focus rings from the first Tab or arrow key, and hides them again at the next click. */
fun Modifier.trackKeyboardFocus(): Modifier = this
    .onPreviewKeyEvent(KeyboardFocus::onWindowKey)
    .pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) KeyboardFocus.visible = false
            }
        }
    }

/** The ring's width: the TV app's 2 dp, 3 dp with Increase contrast. */
val FocusRingWidth: Dp get() = FocusSpec.ringWidthDp(FetchPalette.HighContrast).dp

/**
 * The focus ring every control draws while it has keyboard focus: the TV app's near-white ring
 * just inside the control's [shape], with a dark hairline inside that so it still reads on a
 * light fill (a selected chip, a white accent). Drawn over the content, so nothing moves.
 *
 * [interaction] is the one the control's `clickable` reports focus to.
 */
@Composable
fun Modifier.fetchFocusRing(interaction: InteractionSource, shape: Shape = RoundedCornerShape(10.dp)): Modifier {
    val focused by interaction.collectIsFocusedAsState()
    return fetchFocusRing(focused, shape)
}

/** [fetchFocusRing] for a control that tracks focus itself (a text field's `onFocusChanged`). */
fun Modifier.fetchFocusRing(focused: Boolean, shape: Shape = RoundedCornerShape(10.dp)): Modifier {
    if (!focused || !KeyboardFocus.visible) return this
    val ring = FetchPalette.FocusRing
    val width = FocusRingWidth
    return drawWithContent {
        drawContent()
        val w = width.toPx()
        val hairline = 1.dp.toPx()
        fun stroke(color: Color, strokeWidth: Float, from: Float) {
            val by = from + strokeWidth / 2
            if (size.width <= by * 2 || size.height <= by * 2) return
            inset(by) {
                drawOutline(shape.createOutline(Size(size.width, size.height), LayoutDirection.Ltr, this), color, style = Stroke(strokeWidth))
            }
        }
        stroke(ring, w, 0f)
        stroke(Color.Black.copy(alpha = 0.55f), hairline, w)
    }
}

/**
 * What a control is made of: clickable, the hand cursor, the keyboard's ring in the control's
 * [shape], and the [role] a screen reader names it by. Pass the [interaction] a control already
 * watches for hover. FocusRingSourceTest fails on a clickable that shows no focus.
 *
 * For a card whose picture carries the ring (its title sits below), pass a null [shape] and put
 * [fetchFocusRing] on the picture.
 */
@Composable
fun Modifier.fetchClickable(
    interaction: MutableInteractionSource = remember { MutableInteractionSource() },
    shape: Shape? = RoundedCornerShape(10.dp),
    role: Role? = Role.Button,
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = this
    .remembersFocus()
    .then(if (shape != null) Modifier.fetchFocusRing(interaction, shape) else Modifier)
    .hoverable(interaction)
    .clickable(enabled = enabled, interactionSource = interaction, indication = null, role = role, onClick = onClick)
    .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)

/**
 * A click on something that isn't a control: the dimmed page behind a panel, or a panel that keeps
 * clicks to itself. For the pointer only, so Tab never stops where there is nothing to see.
 */
@Composable
fun Modifier.clickAway(onClick: () -> Unit = {}): Modifier = this
    .focusProperties { canFocus = false }
    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)

/**
 * Arrow keys in Settings, as on the TV app (#889): Up and Down move between rows, Left goes
 * towards the rail and Right into the page.
 *
 * Up and Down are taken before the focused control sees them, so a text field or a slider in a
 * row doesn't hold focus in the column. Left and Right are taken only when the control didn't
 * want them: a text field moves its cursor, a slider its thumb, and a choice row steps its value.
 */
fun Modifier.settingsArrowKeys(focus: FocusManager): Modifier = this
    .onPreviewKeyEvent { event ->
        if (!event.isPlainKeyDown()) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            else -> false
        }
    }
    .onKeyEvent { event ->
        if (!event.isPlainKeyDown()) return@onKeyEvent false
        when (event.key) {
            Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
            Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
            else -> false
        }
    }

/**
 * Arrow keys on a page (#889, #1752; see [PageHost]): Up and Down move between the rows, Left and Right along
 * a row, as on the TV. Compose on the desktop moves focus only with Tab, so without this a
 * keyboard user tabs through every poster of a row to reach the next one.
 *
 * Taken only when the focused control didn't want the key, so a text field keeps its cursor keys.
 * Moving focus brings the card into view, and a lazy row composes the next card for it.
 */
fun Modifier.arrowKeyFocus(focus: FocusManager): Modifier = this
    .onKeyEvent { event ->
        if (!event.isPlainKeyDown()) return@onKeyEvent false
        focus.moveFocus(arrowDirections[event.key] ?: return@onKeyEvent false)
    }

/** [arrowKeyFocus] in a panel: an arrow with nowhere to go doesn't seek or change the volume under it. */
internal fun Modifier.panelArrowKeys(focus: FocusManager): Modifier = this
    .onKeyEvent { event ->
        val direction = event.takeIf { it.isPlainKeyDown() }?.let { arrowDirections[it.key] } ?: return@onKeyEvent false
        focus.moveFocus(direction)
        true
    }

/** Up and Down out of a one-line field, which would keep them; Left and Right move in its text. */
internal fun Modifier.fieldArrowKeys(focus: FocusManager): Modifier = this
    .onPreviewKeyEvent { event ->
        val direction = event.takeIf { it.isPlainKeyDown() }?.let { arrowDirections[it.key] }
        (direction == FocusDirection.Up || direction == FocusDirection.Down) && focus.moveFocus(direction!!)
    }

internal val arrowDirections = mapOf(
    Key.DirectionUp to FocusDirection.Up,
    Key.DirectionDown to FocusDirection.Down,
    Key.DirectionLeft to FocusDirection.Left,
    Key.DirectionRight to FocusDirection.Right
)

/**
 * The rail's way in: the page's current entry, focused when Left runs out of a row (as on the TV).
 * Null where there is no rail (a dialog, the first run).
 */
val LocalRailFocus = staticCompositionLocalOf<FocusRequester?> { null }

/**
 * A row of cards or buttons, for the arrow keys: Left past its first item goes to the rail, and
 * Right past its last stays put rather than jumping to whatever is nearest on the next row.
 */
@Composable
fun Modifier.arrowKeyRow(): Modifier {
    val rail = LocalRailFocus.current
    return focusProperties {
        onExit = {
            when (requestedFocusDirection) {
                FocusDirection.Left -> {
                    cancelFocusChange()
                    rail?.let { runCatching { it.requestFocus() } }
                }
                FocusDirection.Right -> cancelFocusChange()
                else -> Unit
            }
        }
    }.focusGroup()
}

/**
 * Arrow keys on the rail: Up and Down along it, Right back into the page. Compose on the desktop
 * moves focus only with Tab otherwise.
 */
fun Modifier.railArrowKeys(focus: FocusManager): Modifier = this
    .onKeyEvent { event ->
        if (!event.isPlainKeyDown()) return@onKeyEvent false
        when (event.key) {
            Key.DirectionUp -> focus.moveFocus(FocusDirection.Up)
            Key.DirectionDown -> focus.moveFocus(FocusDirection.Down)
            Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
            else -> false
        }
    }

/** A key going down with no Ctrl, Alt or Meta held, which belong to shortcuts. */
internal fun KeyEvent.isPlainKeyDown(): Boolean = type == KeyEventType.KeyDown && !isCtrlPressed && !isAltPressed && !isMetaPressed

/**
 * Where typing [typed] in an open menu should land: the first of [labels] that starts with it,
 * ignoring case; else, for a repeated letter ("ss"), the next label starting with that letter
 * after [from]. Null when nothing matches.
 */
internal fun typeAheadMatch(labels: List<String>, typed: String, from: Int): Int? {
    if (typed.isEmpty()) return null
    labels.indexOfFirst { it.startsWith(typed, ignoreCase = true) }.takeIf { it >= 0 }?.let { return it }
    if (typed.toSet().size != 1) return null
    val letter = typed.take(1)
    val matches = labels.indices.filter { labels[it].startsWith(letter, ignoreCase = true) }
    return matches.firstOrNull { it > from } ?: matches.firstOrNull()
}

/**
 * Keys pressed while nothing in the window has focus, as after a click opens another page and the
 * card or button that had it is gone. Compose sends those to no composable, so the window hands
 * them here: without it Escape doesn't go back until something is clicked or tabbed to.
 */
object UnfocusedKeys {
    var focused = false
    var handler: ((androidx.compose.ui.input.key.KeyEvent) -> Boolean)? = null

    /** How many open layers ([PanelLayer]) have the keyboard: their keys aren't lost ones. */
    internal var layers = 0

    /** The built-in player's keys, while it is open ([playerKeys]). */
    internal var player: ((androidx.compose.ui.input.key.KeyEvent) -> Boolean)? = null

    fun onKey(event: androidx.compose.ui.input.key.KeyEvent): Boolean = !focused && layers == 0 && handler?.invoke(event) == true

    /** A key a layer had no use for, to what is under it: the player, or else the app. */
    internal fun passOn(event: androidx.compose.ui.input.key.KeyEvent): Boolean = (player ?: handler)?.invoke(event) == true
}
