package com.fetch.tv.ui.components

import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Pointer remotes on Google TV (#665): when the cursor moves focus, and what the manifest says. */
class PointerRemoteTest {
    @Test
    fun `a cursor arriving or moving over a control focuses it`() {
        assertTrue(PointerRemote.shouldFocusOnHover(PointerEventType.Enter, PointerType.Mouse, pressed = false, focused = false))
        assertTrue(PointerRemote.shouldFocusOnHover(PointerEventType.Move, PointerType.Mouse, pressed = false, focused = false))
        // Pointer remotes can report themselves as touch.
        assertTrue(PointerRemote.shouldFocusOnHover(PointerEventType.Enter, PointerType.Touch, pressed = false, focused = false))
    }

    @Test
    fun `focus is left alone when there's nothing to do or the pointer is scrolling`() {
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Move, PointerType.Mouse, pressed = false, focused = true))
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Exit, PointerType.Mouse, pressed = false, focused = false))
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Scroll, PointerType.Mouse, pressed = false, focused = false))
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Move, PointerType.Touch, pressed = true, focused = false))
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Enter, PointerType.Mouse, pressed = false, focused = false, enabled = false))
        assertFalse(PointerRemote.shouldFocusOnHover(PointerEventType.Enter, PointerType.Unknown, pressed = false, focused = false))
    }

    @Test
    fun `the manifest declares pointer support without hiding the app from D-pad-only TVs`() {
        val manifest = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.exists() }.readText()
        assertTrue(
            Regex("""android:name="android\.software\.leanback\.supports_touch"\s+android:value="true"""").containsMatchIn(manifest)
        )
        assertTrue(
            Regex("""android:name="android\.hardware\.touchscreen"\s+android:required="false"""").containsMatchIn(manifest)
        )
        // No feature that a D-pad-only TV lacks may be required.
        val required = Regex("""<uses-feature\s+android:name="([^"]+)"\s+android:required="true"""")
            .findAll(manifest).map { it.groupValues[1] }.toList()
        assertTrue(required.toString(), required.all { it == "android.software.leanback" })
    }
}
