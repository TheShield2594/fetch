package com.fetch.tv.ui.brand

import com.fetch.tv.domain.model.CustomThemeColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CustomThemeLookTest {
    @Test
    fun theDefaultGradientIsSavedAsPicked() {
        val look = CustomThemeLook.of(CustomThemeColors.Default)
        assertTrue(look.meetsContrast)
        assertFalse(look.adjusted)
        assertEquals(CustomThemeColors.Default.colors, look.gradient)
        assertEquals(CustomThemeColors.Default.second, look.accent)
        assertTrue(CustomThemeLook.contrast(look.accent, look.card) >= CustomThemeLook.MIN_CONTROL_CONTRAST)
    }

    @Test
    fun aDarkColourIsLightenedUntilItShowsOnTheCards() {
        val look = CustomThemeLook.of(CustomThemeColors.solid(0x101060))
        assertTrue(look.adjusted)
        assertEquals(listOf(look.accent), look.gradient)
        assertTrue(CustomThemeLook.contrast(look.accent, look.card) >= CustomThemeLook.MIN_CONTROL_CONTRAST)
        assertTrue(look.meetsContrast)
    }

    @Test
    fun whiteNextToADarkBlueHasNoLabelThatReadsOnBoth() {
        val look = CustomThemeLook.of(CustomThemeColors(0xFFFFFF, 0x1A2A8A, 0xFFFFFF))
        assertFalse(look.meetsContrast)
        // Drawn with the accent alone meanwhile, so nothing on screen is unreadable.
        assertEquals(listOf(look.accent), look.gradient)
    }

    @Test
    fun theGroundTakesAHintOfTheMiddleColour() {
        val look = CustomThemeLook.of(CustomThemeColors.solid(0x22D37C))
        val base = (BrandPalette.CustomGround.BACKGROUND and 0xFFFFFF).toInt()
        assertTrue(look.background != base)
        assertTrue(((look.background shr 8) and 0xFF) > ((base shr 8) and 0xFF))
    }
}
