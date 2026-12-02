package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The row types (#900): stepping a choice, a segmented row and a stepper from the keyboard. */
@OptIn(ExperimentalTestApi::class)
class SettingsRowTypesTest {
    @Test
    fun `left and right step within the values and stop at either end`() {
        val values = listOf(1, 2, 3)
        assertEquals(2, OptionSteps.next(values, 1, 1))
        assertEquals(1, OptionSteps.next(values, 2, -1))
        assertNull(OptionSteps.next(values, 3, 1))
        assertNull(OptionSteps.next(values, 1, -1))
        // A value that isn't one of the choices (synced from elsewhere) doesn't step.
        assertNull(OptionSteps.next(values, 7, 1))
        assertNull(OptionSteps.next(values, 2, 0))
    }

    @Test
    fun `enter on a segmented row moves to the next choice, wrapping`() {
        assertEquals("b", OptionSteps.cycle(listOf("a", "b"), "a"))
        assertEquals("a", OptionSteps.cycle(listOf("a", "b"), "b"))
        assertNull(OptionSteps.cycle(emptyList<String>(), "a"))
    }

    private class Page {
        var mode by mutableStateOf("Show")
        var count by mutableStateOf(2)
        val first = FocusRequester()
    }

    private fun ComposeUiTest.page(): Page {
        val page = Page()
        setContent {
            Column(Modifier.width(700.dp).settingsArrowKeys(LocalFocusManager.current)) {
                SettingsSection(null) {
                    Column(Modifier.focusRequester(page.first)) {
                        SettingsSegmented("Ratings", selected = page.mode, options = listOf("Show", "Hide").map { DropdownOption(it, it) }) { page.mode = it }
                    }
                    SettingsStepper("Count", selected = page.count, options = (1..3).map { DropdownOption(it, "$it items") }) { page.count = it }
                }
            }
        }
        return page
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun `a segmented row is one stop whose arrows and enter change it`() = runComposeUiTest {
        val page = page()
        press(Key.Tab)
        onNode(hasText("Ratings") and hasClickAction()).assertIsFocused()
        press(Key.DirectionRight)
        assertEquals("Hide", page.mode)
        press(Key.Enter)
        assertEquals("Show", page.mode)
        // A click on a choice picks it.
        onNode(hasText("Hide") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals("Hide", page.mode)
    }

    @Test
    fun `a stepper steps with the arrows and its buttons`() = runComposeUiTest {
        val page = page()
        press(Key.Tab)
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        assertEquals(3, page.count)
        // Nothing past the last value.
        press(Key.DirectionRight)
        assertEquals(3, page.count)
        onNode(hasText("−") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(2, page.count)
    }
}
