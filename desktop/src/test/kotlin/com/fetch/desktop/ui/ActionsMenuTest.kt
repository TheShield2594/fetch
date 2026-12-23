package com.fetch.desktop.ui

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import com.fetch.tv.data.history.ProgressEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Card menus from the keyboard: the real Continue Watching row, with keys sent to it. */
@OptIn(ExperimentalTestApi::class)
class ActionsMenuTest {
    private val entries = mutableStateListOf(entry("a"), entry("b"), entry("c"))
    private val played = mutableListOf<String>()
    private val opened = mutableListOf<String>()

    private fun entry(id: String) = ProgressEntry(
        contentId = id, contentType = "movie", name = "Movie $id", videoId = id,
        positionMs = 600_000, durationMs = 6_000_000, lastWatched = 1
    )

    private fun ComposeUiTest.row() {
        KeyboardFocus.visible = false
        setContent {
            FetchTheme {
                Box(Modifier.fillMaxSize().trackKeyboardFocus().arrowKeyFocus(LocalFocusManager.current)) {
                    ContinueWatchingRow(
                        entries,
                        ContinueWatchingActions(
                            onPlay = { played += it.contentId },
                            onDetails = { opened += it.contentId },
                            onStartOver = {},
                            onRemove = { entries.remove(it) }
                        ),
                        onHover = {}
                    )
                }
            }
        }
        waitForIdle()
    }

    /** Keys go to the open menu when there is one, as the window sends them. */
    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        onAllNodes(isRoot()).onLast().performKeyInput { if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.menuShown() = onAllNodes(hasText("Go to details")).fetchSemanticsNodes().isNotEmpty()
    private fun ComposeUiTest.card(id: String) = onNode(hasText("Movie $id") and hasClickAction())

    @Test
    fun `Shift+F10 opens the focused card's menu, and arrows and Enter pick from it`() = runComposeUiTest {
        row()
        press(Key.Tab)
        card("a").assertIsFocused()
        press(Key.F10)
        assertEquals("F10 alone isn't it", false, menuShown())
        press(Key.F10, shift = true)
        assertEquals(true, menuShown())
        onNode(hasText("Resume")).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals(listOf("a"), opened)
        assertEquals(false, menuShown())
        card("a").assertIsFocused()
        assertEquals("the card itself wasn't pressed", emptyList<String>(), played)
    }

    @Test
    fun `Remove from the keyboard goes on to the next card`() = runComposeUiTest {
        row()
        press(Key.Tab)
        press(Key.DirectionRight)
        press(MenuKey)
        press(Key.DirectionUp)
        press(Key.Enter)
        assertEquals(listOf("a", "c"), entries.map { it.contentId })
        card("c").assertIsFocused()
        press(MenuKey)
        press(Key.DirectionUp)
        press(Key.Enter)
        assertEquals(listOf("a"), entries.map { it.contentId })
        card("a").assertIsFocused()
    }

    @Test
    fun `right-click still opens it`() = runComposeUiTest {
        row()
        card("b").performMouseInput { rightClick() }
        waitForIdle()
        assertEquals(true, menuShown())
    }

    @Test
    fun `a card with nothing to offer leaves the key alone`() = runComposeUiTest {
        setContent { ActionsMenuArea(items = { emptyList<ContextMenuItem>() }) { SecondaryButton("Card", onClick = {}) } }
        press(Key.Tab)
        press(MenuKey)
        assertEquals(1, onAllNodes(isRoot()).fetchSemanticsNodes().size)
    }
}
