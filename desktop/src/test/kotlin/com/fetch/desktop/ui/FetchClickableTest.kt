package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class FetchClickableTest {
    @Test
    fun `a control is a button, and Tab skips what only catches clicks`() = runComposeUiTest {
        val done = mutableListOf<String>()
        setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().testTag("dimmer").clickAway { done += "away" })
                Row {
                    Box(Modifier.testTag("one").size(40.dp).fetchClickable { done += "one" })
                    Box(Modifier.testTag("two").size(40.dp).fetchClickable { done += "two" })
                }
            }
        }
        onNodeWithTag("one").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("one").assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("two").assertIsFocused()
        onRoot().performKeyInput { pressKey(Key.Tab) }
        onNodeWithTag("one").assertIsFocused()
        onNodeWithTag("dimmer").performTouchInput { click(bottomRight) }
        assertEquals(listOf("one", "away"), done)
    }
}
