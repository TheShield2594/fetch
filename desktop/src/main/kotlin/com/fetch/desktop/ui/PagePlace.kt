package com.fetch.desktop.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where the keyboard was on one opened page, so that going back to it, or closing the player over
 * it, lands on the same card (#1752). One for each step of the way back, kept beside its screen;
 * the page's scrolling is saved under [id].
 *
 * A control is known by its place in the composition, as `rememberSaveable` knows its values: it is
 * the same when the page is built again, and different for each item of a row.
 */
class PagePlace {
    val id = next++

    /** The control that last had the keyboard. */
    internal var last: Long? = null
        private set

    /** The control the keyboard should go back to, once it is there: pages load what they show. */
    internal var wanted: Long? by mutableStateOf(null)
        private set

    /** The page was come back to, and nothing has been pressed or scrolled in it since. */
    internal var returning by mutableStateOf(false)
        private set

    /** The page itself, whose first control takes the focus when nothing had it. */
    internal val page = FocusRequester()
    internal var hasFocus = false

    /** The page's own; a menu or a dialog opened from it has another, and isn't a place to go back to. */
    internal var focusManager: FocusManager? = null

    /** How long it gets to turn up: pages load what they show. One more [visit] each time. */
    internal var patience = ComeBackMs
        private set
    internal var visit by mutableStateOf(0)
        private set

    fun comeBack() = comeBack(ComeBackMs)

    private fun comeBack(within: Long) {
        patience = within
        visit++
        // Left with the keyboard on it, the page isn't told that it lost it.
        hasFocus = false
        returning = true
        wanted = last
    }

    internal fun onFocused(control: Long) {
        // What a page focuses by itself while it opens isn't where the user was.
        if (wanted == null || wanted == control) last = control
    }

    internal fun arrived() { wanted = null }

    private val kept = HashMap<String, Any>()

    /** [key]'s value for as long as Back leads here: what the page was showing, for its scrolling to fit. */
    @Suppress("UNCHECKED_CAST")
    internal fun <T : Any> keep(key: String, make: () -> T): T = kept.getOrPut(key, make) as T

    /** The user is on their way again. */
    internal fun settle() {
        wanted = null
        returning = false
    }

    /** An arrow key with nothing focused: back to where it was, or into the page. */
    internal fun enter() {
        // Not there at once: scrolled away from, so what is on the screen instead.
        if (last != null) comeBack(EnterMs) else page.tryFocus()
    }

    private companion object {
        var next = 0
    }
}

/** The page's [PagePlace]; null outside one (Settings, the player, tests of a single control). */
val LocalPagePlace = staticCompositionLocalOf<PagePlace?> { null }

/** How long a page gets to load what the user came back to. */
private const val ComeBackMs = 4_000L

private const val EnterMs = 150L

private const val ComeBackFrames = 5

/**
 * A page: the arrow keys move over it as on the TV (Left from its edge goes to the rail), and it
 * remembers its [place].
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PageHost(place: PagePlace, content: @Composable () -> Unit) {
    val focus = LocalFocusManager.current
    val rail = LocalRailFocus.current
    place.focusManager = focus
    LaunchedEffect(place, place.visit, place.returning) {
        if (!place.returning) return@LaunchedEffect
        delay(place.patience)
        // What had the keyboard is gone (a title removed from the row).
        val missing = place.wanted != null
        place.settle()
        if (missing && !place.hasFocus && !UnfocusedKeys.focused && KeyboardFocus.visible) place.page.tryFocus()
    }
    CompositionLocalProvider(LocalPagePlace provides place) {
        Box(
            Modifier.fillMaxSize()
                .onFocusChanged { place.hasFocus = it.hasFocus }
                .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { place.settle() }
                .onPointerEvent(PointerEventType.Scroll, PointerEventPass.Initial) { place.settle() }
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown) place.settle()
                    false
                }
                .arrowKeyFocus(focus)
                .focusRequester(place.page)
                .focusProperties {
                    onExit = {
                        when (requestedFocusDirection) {
                            FocusDirection.Left -> {
                                cancelFocusChange()
                                rail?.tryFocus()
                            }
                            FocusDirection.Right, FocusDirection.Up, FocusDirection.Down -> cancelFocusChange()
                            else -> Unit
                        }
                    }
                }
                .focusGroup()
        ) { content() }
    }
}

/**
 * On a control of a page, before its click: it gets the keyboard back when the user comes back to
 * the page from here ([PagePlace]). [fetchClickable] and the shared buttons and cards have it.
 */
@Composable
fun Modifier.remembersFocus(): Modifier {
    val place = LocalPagePlace.current ?: return this
    if (LocalFocusManager.current !== place.focusManager) return this
    val control = currentCompositeKeyHashCode
    val requester = remember { FocusRequester() }
    if (place.wanted == control) LaunchedEffect(place) {
        repeat(ComeBackFrames) {
            withFrameNanos {}
            if (place.wanted != control) return@LaunchedEffect
            if (requester.tryFocus()) return@LaunchedEffect place.arrived()
        }
    }
    return focusRequester(requester).onFocusChanged { if (it.isFocused) place.onFocused(control) }
}

/** [remember] that is still there when the user comes back to the page: its filters and its open tab. */
@Composable
internal fun <T : Any> rememberOnPage(key: String, make: () -> T): T {
    val place = LocalPagePlace.current
    return remember(place, key) { place?.keep(key, make) ?: make() }
}

/** The keyboard on the rail: a page still loading what the user came back to doesn't take it from there. */
internal fun Modifier.settlesPage(place: PagePlace): Modifier = this
    .onFocusChanged { if (it.hasFocus) place.settle() }
    .onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) place.settle()
        false
    }

/**
 * Puts a page's list back where it was when the user comes back to it before its items have
 * loaded: a list shorter than its saved position forgets it.
 */
@Composable
internal fun RestoreScroll(state: LazyListState) =
    RestoreScroll(state, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, { state.firstVisibleItemIndex }, { state.layoutInfo.totalItemsCount }, state::scrollToItem)

@Composable
internal fun RestoreScroll(state: LazyGridState) =
    RestoreScroll(state, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, { state.firstVisibleItemIndex }, { state.layoutInfo.totalItemsCount }, state::scrollToItem)

@Composable
private fun RestoreScroll(key: Any, index: Int, offset: Int, at: () -> Int, count: () -> Int, scroll: suspend (Int, Int) -> Unit) {
    val place = LocalPagePlace.current ?: return
    // As saved: the first layout may cut it.
    val saved = remember(key) { index to offset }
    LaunchedEffect(key) {
        if (!place.returning || saved.first == 0) return@LaunchedEffect
        withTimeoutOrNull(ComeBackMs) {
            snapshotFlow { !place.returning || count() > saved.first }.first { it }
            if (place.returning && at() != saved.first) scroll(saved.first, saved.second)
        }
    }
}
