package com.fetch.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one device-code sign-in dialog (#900). */
@OptIn(ExperimentalTestApi::class)
class DeviceCodeDialogTest {
    @Test
    fun `the QR carries the code where the provider's address can`() {
        assertEquals("https://trakt.tv/activate/AB12CD34", DeviceCodeQr.trakt("https://trakt.tv/activate/", "AB12CD34"))
        assertTrue(DeviceCodeQr.carriesCode("https://trakt.tv/activate/AB12CD34", "AB12CD34"))
        assertTrue(DeviceCodeQr.carriesCode("https://mdblist.com/device?user_code=ab12", "AB12"))
        assertFalse(DeviceCodeQr.carriesCode("https://simkl.com/pin", "AB12"))
        assertFalse(DeviceCodeQr.carriesCode("https://simkl.com/pin", ""))
    }

    @Test
    fun `open has focus, the buttons are the same, and Esc cancels`() = runComposeUiTest {
        var cancelled = 0
        setContent {
            DeviceCodeDialog(
                title = "Connect Simkl",
                instructions = "Open simkl.com/pin and enter this code:",
                code = "AB12",
                waiting = "Waiting…",
                openUrl = "https://simkl.com/pin",
                onCancel = { cancelled++ }
            )
        }
        waitForIdle()
        val open = onNode(hasText("Open simkl.com/pin") and hasClickAction())
        open.assertIsFocused()
        onNode(hasText("Copy code") and hasClickAction()).assertExists()
        onNode(hasText("Cancel") and hasClickAction()).assertExists()
        onNode(hasText("Scan to open it, then enter the code.")).assertExists()
        open.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertTrue(cancelled >= 1)
    }
}
