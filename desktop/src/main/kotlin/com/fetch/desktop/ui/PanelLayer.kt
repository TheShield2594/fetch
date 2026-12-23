package com.fetch.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.fetch.desktop.accessibility.ScreenReader
import kotlinx.coroutines.flow.drop

/** What a layer over the window needs from the window under it. */
class PanelHost(
    /** Mouse or keys used on a panel: the window isn't idle. True when that only closed Ambient Mode. */
    val onInput: () -> Boolean,
    /** Ambient Mode is showing, which a panel would otherwise be drawn over. */
    val hidden: () -> Boolean,
    /** The window's messages, drawn over a panel too, as the panel covers them. */
    val messages: @Composable () -> Unit
)

/** The window's [PanelHost]; null in tests. */
val LocalPanelHost = staticCompositionLocalOf<PanelHost?> { null }

/**
 * A panel or prompt drawn over the whole window (#1751): the one way to show something that has to
 * be answered or closed. It takes the keyboard, keeps Tab inside, calls [onDismiss] on Escape, and
 * when it goes the page is as it was, with the focus where it was.
 *
 * It is a layer of its own, as a menu is, so the page never loses its focus: Compose has no way to
 * ask what had it. [content] fills the window and draws its own dimmer ([clickAway], so that Tab
 * doesn't stop on it). Being a layer it is over the player too: don't show a page's panel while
 * something is playing.
 *
 * [open] false gives the keyboard back at once, while the panel is still sliding away. Focus
 * starts on [first], or on the first control. With [passKeys], keys the panel has no use for go to
 * the player or the page under it (channel up on a channel that failed, Ctrl+F); with no
 * [onDismiss] Escape is one of them.
 */
@Composable
internal fun PanelLayer(
    onDismiss: (() -> Unit)?,
    open: Boolean = true,
    passKeys: Boolean = false,
    first: FocusRequester? = null,
    content: @Composable BoxScope.() -> Unit
) = Layer(WholeWindow, onDismiss, takesKeys = open, blocksPointer = open, passKeys, first) {
    Box(Modifier.fillMaxSize()) {
        content()
        val host = LocalPanelHost.current
        if (host != null) Box(Modifier.align(Alignment.BottomCenter)) { host.messages() }
    }
}

/**
 * A notice that comes up by itself in a corner while something else goes on: a reminder, a pick
 * near the end of a movie (#1751). The mouse still reaches what is around it.
 *
 * The keyboard goes to it when the keyboard or a screen reader is in use, to the notice and not to
 * a button, so a key already on its way doesn't answer it: [name] is read, Tab goes to the
 * buttons, Escape is [onDismiss], and other keys still go to the player or the page. A click
 * elsewhere gives the keyboard back.
 */
@Composable
internal fun NoticeLayer(alignment: Alignment, name: String, onDismiss: () -> Unit, margin: Dp = 0.dp, shape: Shape = RoundedCornerShape(14.dp), content: @Composable () -> Unit) {
    var takesKeys by remember { mutableStateOf(KeyboardFocus.visible || ScreenReader.connected) }
    LaunchedEffect(Unit) { snapshotFlow { KeyboardFocus.visible }.drop(1).collect { takesKeys = it } }
    val marginPx = with(LocalDensity.current) { margin.roundToPx() }
    val notice = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    Layer(remember(alignment, marginPx) { Corner(alignment, marginPx) }, onDismiss, takesKeys, blocksPointer = false, passKeys = true, first = notice) {
        Box(
            Modifier.named(name)
                .focusRequester(notice)
                .onFocusChanged { focused = it.isFocused }
                .fetchFocusRing(focused, shape)
                .focusable()
        ) { content() }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Layer(
    position: PopupPositionProvider,
    onDismiss: (() -> Unit)?,
    takesKeys: Boolean,
    blocksPointer: Boolean,
    passKeys: Boolean,
    first: FocusRequester?,
    content: @Composable () -> Unit
) {
    val dismiss by rememberUpdatedState(onDismiss)
    val host = LocalPanelHost.current
    if (takesKeys) DisposableEffect(Unit) {
        UnfocusedKeys.layers++
        onDispose { UnfocusedKeys.layers-- }
    }
    Popup(
        popupPositionProvider = position,
        properties = PopupProperties(
            focusable = takesKeys,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
            consumePointerInputOutside = blocksPointer
        ),
        onPreviewKeyEvent = { event ->
            // A key let go here may have gone down in the player, which would think it still held.
            if (event.type == KeyEventType.KeyUp) UnfocusedKeys.player?.invoke(event)
            host?.onInput?.invoke() == true
        },
        onKeyEvent = { event ->
            val close = dismiss
            when {
                event.type != KeyEventType.KeyDown -> false
                close != null && event.key == Key.Escape && event.isPlainKeyDown() -> {
                    close()
                    true
                }
                else -> passKeys && UnfocusedKeys.passOn(event)
            }
        }
    ) {
        val self = remember { FocusRequester() }
        val controls = remember { FocusRequester() }
        var empty by remember { mutableStateOf(false) }
        var hasFocus by remember { mutableStateOf(false) }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        // On opening, and when what had the focus goes away (a button of a state that has passed).
        LaunchedEffect(hasFocus, takesKeys, windowFocused) {
            if (hasFocus || !takesKeys) return@LaunchedEffect
            // The first frames of a layer may be too soon for it.
            repeat(FocusTries) {
                withFrameNanos {}
                if (first?.tryFocus() == true || controls.tryFocus()) return@LaunchedEffect
            }
            // Nothing in it to focus yet: Escape has to work all the same.
            empty = true
            withFrameNanos {}
            self.tryFocus()
        }
        Box(
            Modifier
                .trackKeyboardFocus()
                .hostInput(host)
                .alpha(if (host?.hidden?.invoke() == true) 0f else 1f)
                .onFocusChanged { hasFocus = it.hasFocus }
                .focusRequester(self)
                .focusProperties { canFocus = empty }
                .focusable()
                .then(if (blocksPointer) Modifier.panelArrowKeys(LocalFocusManager.current) else Modifier)
        ) {
            Box(Modifier.focusRequester(controls).focusGroup()) { content() }
        }
    }
}

private const val FocusTries = 5

internal fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus() }.getOrDefault(false)

@OptIn(ExperimentalComposeUiApi::class)
private fun Modifier.hostInput(host: PanelHost?): Modifier = if (host == null) this else this
    .onPointerEvent(PointerEventType.Move, PointerEventPass.Initial) { host.onInput() }
    // What closes Ambient Mode does nothing else: the panel under it can't be seen yet.
    .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { event -> if (host.onInput()) event.changes.forEach { it.consume() } }
    .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { event -> if (host.onInput()) event.changes.forEach { it.consume() } }

private object WholeWindow : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) = IntOffset.Zero
}

private class Corner(private val alignment: Alignment, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset =
        alignment.align(popupContentSize, IntSize(windowSize.width - 2 * margin, windowSize.height - 2 * margin), layoutDirection) + IntOffset(margin, margin)
}
