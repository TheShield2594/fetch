package com.fetch.desktop.ui

import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerFullscreenTest {
    @Test
    fun `leaving fullscreen puts a maximized window back maximized (#760)`() {
        val window = WindowState(placement = WindowPlacement.Maximized)
        val fullscreen = PlayerFullscreen(window)
        fullscreen.toggle()
        assertTrue(fullscreen.active)
        fullscreen.toggle()
        assertEquals(WindowPlacement.Maximized, window.placement)
    }

    @Test
    fun `the player closing leaves fullscreen, and does nothing to a window that isn't`() {
        val window = WindowState(placement = WindowPlacement.Floating)
        val fullscreen = PlayerFullscreen(window)
        fullscreen.exit()
        assertEquals(WindowPlacement.Floating, window.placement)
        fullscreen.enter()
        // Entering twice doesn't forget where the window was.
        fullscreen.enter()
        fullscreen.exit()
        assertEquals(WindowPlacement.Floating, window.placement)
        assertFalse(fullscreen.active)
    }

    @Test
    fun `without a window there is nothing to do`() {
        val fullscreen = PlayerFullscreen(null)
        fullscreen.toggle()
        assertFalse(fullscreen.active)
    }
}
