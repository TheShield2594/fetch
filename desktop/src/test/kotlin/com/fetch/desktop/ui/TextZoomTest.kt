package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Appearance › Text size (#1754). */
@OptIn(ExperimentalTestApi::class)
class TextZoomTest {
    @After
    fun forget() { TextZoom.change = null }

    @Test
    fun `the steps go from 100 to 200 percent and stop there`() {
        assertEquals(110, TextZoom.larger(100))
        assertEquals(200, TextZoom.larger(175))
        assertEquals(200, TextZoom.larger(200))
        assertEquals(175, TextZoom.smaller(200))
        assertEquals(100, TextZoom.smaller(100))
    }

    @Test
    fun `Ctrl with plus, minus and zero changes it`() = runComposeUiTest {
        var size = 100
        setContent { Box(Modifier.fillMaxSize().onPreviewKeyEvent(TextZoom::onWindowKey)) { SecondaryButton("One", onClick = {}) } }
        fun press(key: Key, ctrl: Boolean = true) {
            onNode(isRoot()).performKeyInput { if (ctrl) withKeyDown(Key.CtrlLeft) { pressKey(key) } else pressKey(key) }
            waitForIdle()
        }
        press(Key.Tab, ctrl = false)
        // Before a profile is open there is nothing to change.
        press(Key.Equals)
        TextZoom.change = { step -> size = step(size) }
        press(Key.Equals)
        assertEquals(110, size)
        press(Key.NumPadAdd)
        assertEquals(125, size)
        press(Key.Minus)
        assertEquals(110, size)
        press(Key.Zero)
        assertEquals(100, size)
        press(Key.Equals, ctrl = false)
        assertEquals("only with Ctrl", 100, size)
    }

    private fun ComposeUiTest.height(text: String) = onNode(hasText(text)).fetchSemanticsNode().size.height

    @Test
    fun `the page, its panels and its dialogs all grow`() = runComposeUiTest {
        setContent {
            Box(Modifier.fillMaxSize()) {
                Text("Plain", fontSize = 16.sp)
                ScaledText(200) {
                    Text("Page", fontSize = 16.sp)
                    NoticeLayer(Alignment.TopEnd, name = "Notice", onDismiss = {}) { Text("Panel", fontSize = 16.sp) }
                    Dialog(onDismissRequest = {}) { Text("Dialog", fontSize = 16.sp) }
                }
            }
        }
        waitForIdle()
        val plain = height("Plain")
        listOf("Page", "Panel", "Dialog").forEach { assertTrue("$it ${height(it)} beside $plain", height(it) >= plain * 1.9) }
    }
}
