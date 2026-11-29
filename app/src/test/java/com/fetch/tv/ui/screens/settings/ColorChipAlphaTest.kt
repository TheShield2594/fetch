package com.fetch.tv.ui.screens.settings

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class ColorChipAlphaTest {
    private val halfBlack = Color.Black.copy(alpha = 0.5f)

    @Test
    fun `an opaque chip picked over a transparent colour starts at full opacity`() {
        // The default subtitle background is transparent: Black → Apply used to save black at 0%.
        assertEquals(100, colorChipAlphaPercent(Color.Black, currentChip = Color.Transparent, currentAlphaPercent = 0))
    }

    @Test
    fun `an opaque chip picked after the 50 percent chip does not inherit 50 percent`() {
        assertEquals(100, colorChipAlphaPercent(Color.Black, currentChip = halfBlack, currentAlphaPercent = 50))
    }

    @Test
    fun `a translucent chip brings its own opacity`() {
        assertEquals(50, colorChipAlphaPercent(halfBlack, currentChip = Color.Black, currentAlphaPercent = 100))
        assertEquals(0, colorChipAlphaPercent(Color.Transparent, currentChip = Color.Black, currentAlphaPercent = 100))
    }

    @Test
    fun `re-picking the selected chip keeps the opacity the user set`() {
        assertEquals(60, colorChipAlphaPercent(Color.Black, currentChip = Color.Black, currentAlphaPercent = 60))
    }

    @Test
    fun `the minimum opacity is enforced`() {
        assertEquals(10, colorChipAlphaPercent(Color.Transparent, currentChip = Color.White, currentAlphaPercent = 100, minAlphaPercent = 10))
        assertEquals(10, colorChipAlphaPercent(Color.White, currentChip = Color.White, currentAlphaPercent = 0, minAlphaPercent = 10))
    }
}
