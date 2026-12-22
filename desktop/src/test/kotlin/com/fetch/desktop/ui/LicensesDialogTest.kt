package com.fetch.desktop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings › About › Licenses & attribution (#1729). */
@OptIn(ExperimentalTestApi::class)
class LicensesDialogTest {
    @Test
    fun `every library the build packaged is listed with a license text that ships`() {
        val names = Licenses.libraries.map { it.name }
        assertTrue(names.toString(), listOf("Compose Multiplatform", "Coil 3", "dbus-java 5", "RE2/J 1").all { wanted -> names.any { it.startsWith(wanted) } })
        assertEquals(emptyList<String>(), Licenses.libraries.filter { Licenses.paragraphs(it.text).size < 3 }.map { it.name })
        assertTrue(Licenses.paragraphs(Licenses.GPL).size > 50)
    }

    @Test
    fun `it shows TMDB's notice, and opens and closes a license`() = runComposeUiTest {
        var dismissed = 0
        setContent { LicensesDialog(onDismiss = { dismissed++ }) }
        onNodeWithText("This product uses the TMDB API but is not endorsed or certified by TMDB.", substring = true).assertExists()
        onNode(hasText("GNU General Public License v3.0") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("GNU GENERAL PUBLIC LICENSE", substring = true).assertExists()
        onNode(hasText("Back") and hasClickAction()).performClick()
        waitForIdle()
        onNodeWithText("The Movie Database (TMDB)").assertExists()
        assertEquals(0, dismissed)
        onNode(hasText("Close") and hasClickAction()).performClick()
        waitForIdle()
        assertEquals(1, dismissed)
    }
}
