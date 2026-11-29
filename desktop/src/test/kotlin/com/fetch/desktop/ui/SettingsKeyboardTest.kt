package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings from the keyboard (#889), on the real rows with keys sent to them. */
@OptIn(ExperimentalTestApi::class)
class SettingsKeyboardTest {
    private class Page {
        var alpha by mutableStateOf(false)
        var beta by mutableStateOf(2)
        var gamma by mutableStateOf(false)
        val rail = FocusRequester()
    }

    /** A rail entry beside a page of three rows, with Settings' arrow keys, as SettingsScreen lays them out. */
    private fun ComposeUiTest.settings(): Page {
        val page = Page()
        KeyboardFocus.visible = false
        setContent {
            Box(Modifier.trackKeyboardFocus()) {
                Row(Modifier.settingsArrowKeys(LocalFocusManager.current)) {
                    Column(Modifier.width(200.dp)) {
                        SecondaryButton("Rail", onClick = {}, modifier = Modifier.focusRequester(page.rail))
                    }
                    Column(Modifier.width(600.dp)) {
                        SettingsSection(null) {
                            SettingsToggle("Alpha", checked = page.alpha) { page.alpha = it }
                            SettingsChoice("Beta", selected = page.beta, options = (1..3).map { DropdownOption(it, "Option $it") }) { page.beta = it }
                            SettingsToggle("Gamma", checked = page.gamma) { page.gamma = it }
                        }
                    }
                }
            }
        }
        runOnIdle { page.rail.requestFocus() }
        return page
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.row(title: String): SemanticsNodeInteraction = onNode(hasText(title) and hasClickAction())

    @Test
    fun `arrows move between the rail and the rows, and Enter activates`() = runComposeUiTest {
        val page = settings()
        assertFalse("no ring before a key is used", KeyboardFocus.visible)
        press(Key.DirectionRight)
        row("Alpha").assertIsFocused()
        assertTrue(KeyboardFocus.visible)
        press(Key.DirectionDown)
        row("Beta").assertIsFocused()
        press(Key.DirectionDown)
        row("Gamma").assertIsFocused()
        press(Key.Enter)
        assertTrue(page.gamma)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        row("Alpha").assertIsFocused()
        press(Key.DirectionLeft)
        row("Rail").assertIsFocused()
    }

    @Test
    fun `left and right step a choice row's value, and at its first value left goes on to the rail`() = runComposeUiTest {
        val page = settings()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        row("Beta").assertIsFocused()
        press(Key.DirectionRight)
        assertEquals(3, page.beta)
        // Nothing after the last value: the row keeps focus and its value.
        press(Key.DirectionRight)
        assertEquals(3, page.beta)
        row("Beta").assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        assertEquals(1, page.beta)
        row("Beta").assertIsFocused()
        press(Key.DirectionLeft)
        assertEquals(1, page.beta)
        row("Rail").assertIsFocused()
    }

    @Test
    fun `a toggle or choice row is one tab stop`() = runComposeUiTest {
        settings()
        press(Key.Tab)
        row("Alpha").assertIsFocused()
        press(Key.Tab)
        row("Beta").assertIsFocused()
        press(Key.Tab)
        row("Gamma").assertIsFocused()
    }

    @Test
    fun `a click hides the ring again`() = runComposeUiTest {
        settings()
        press(Key.Tab)
        assertTrue(KeyboardFocus.visible)
        row("Gamma").performMouseInput { click() }
        waitForIdle()
        assertFalse(KeyboardFocus.visible)
    }

    @Test
    fun `Enter opens a choice row's menu on its value, typing jumps to an option and Enter picks it`() = runComposeUiTest {
        var fruit by mutableStateOf("banana")
        val row = FocusRequester()
        setContent {
            Box(Modifier.trackKeyboardFocus().focusRequester(row)) {
                SettingsSection(null) {
                    SettingsChoice("Fruit", selected = fruit, options = listOf("apple", "banana", "cherry").map { DropdownOption(it, it.replaceFirstChar(Char::uppercase)) }) { fruit = it }
                }
            }
        }
        runOnIdle { row.requestFocus() }
        fun focused(text: String) = onNode(hasText(text) and androidx.compose.ui.test.isFocused())
        fun SemanticsNodeInteraction.key(key: Key) {
            performKeyInput { pressKey(key) }
            waitForIdle()
        }
        focused("Fruit").key(Key.Enter)
        // The menu is open, on the value the row has.
        focused("Banana").assertExists()
        focused("Banana").key(Key.C)
        focused("Cherry").key(Key.Enter)
        assertEquals("cherry", fruit)
    }

    @Test
    fun `typing in a menu finds the option that starts with it`() {
        val years = listOf("Any", "2026", "2025", "2019", "1999", "1998")
        assertEquals(1, typeAheadMatch(years, "2", from = 0))
        assertEquals(3, typeAheadMatch(years, "201", from = 1))
        assertEquals(4, typeAheadMatch(years, "19", from = 0))
        assertEquals(0, typeAheadMatch(years, "a", from = 3))
        assertNull(typeAheadMatch(years, "x", from = 0))
        // The same letter again steps through the options that start with it.
        val languages = listOf("Danish", "Spanish", "Swedish", "Swahili")
        assertEquals(1, typeAheadMatch(languages, "s", from = 0))
        assertEquals(2, typeAheadMatch(languages, "ss", from = 1))
        assertEquals(3, typeAheadMatch(languages, "sss", from = 2))
        assertEquals(1, typeAheadMatch(languages, "ssss", from = 3))
        assertEquals(3, typeAheadMatch(languages, "swa", from = 0))
    }
}
