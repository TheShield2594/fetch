package com.fetch.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings' one confirmation for destructive actions (#900). */
@OptIn(ExperimentalTestApi::class)
class ConfirmDialogTest {
    private class Outcome {
        var confirmed = 0
        var dismissed = 0
    }

    private fun ComposeUiTest.dialog(): Outcome {
        val outcome = Outcome()
        setContent {
            ConfirmDialog(
                "Remove Home server?",
                "Its libraries leave Home.",
                "Remove",
                onConfirm = { outcome.confirmed++ },
                onDismiss = { outcome.dismissed++ }
            )
        }
        waitForIdle()
        return outcome
    }

    @Test
    fun `the safe button has focus, so Enter keeps things as they are`() = runComposeUiTest {
        val outcome = dialog()
        val cancel = onNode(hasText("Cancel") and hasClickAction())
        cancel.assertIsFocused()
        cancel.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(0, outcome.confirmed)
        assertEquals(1, outcome.dismissed)
    }

    @Test
    fun `the destructive button confirms and closes`() = runComposeUiTest {
        val outcome = dialog()
        onNode(hasText("Remove") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, outcome.confirmed)
        assertEquals(1, outcome.dismissed)
    }

    @Test
    fun `an asker runs the action only on confirm`() {
        val asker = ConfirmAsker()
        var ran = false
        asker.ask("Delete it?", null, "Delete") { ran = true }
        val request = asker.pending
        assertTrue(request != null)
        assertFalse(ran)
        request!!.onConfirm()
        assertTrue(ran)
        assertEquals("Delete", request.confirmLabel)
        asker.askDisconnect("Trakt") {}
        assertEquals("Disconnect Trakt?", asker.pending?.title)
    }
}
