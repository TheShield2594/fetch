package com.fetch.tv.ui.screens.detail

import androidx.compose.ui.graphics.Color
import com.fetch.tv.ui.theme.MIN_TEXT_CONTRAST
import com.fetch.tv.ui.theme.contrastRatio
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusedAccentFillTest {
    private val accents = listOf(
        Color(0xFFDC2B33) to Color(0xFFFFFFFF), // Fetch red, white label
        Color(0xFF3185F5) to Color(0xFFFFFFFF), // blue
        Color(0xFFFFFFFF) to Color(0xFF141414), // white accent, dark label
        Color(0xFFFFD45C) to Color(0xFF141414) // amber, dark label
    )

    @Test
    fun `focused Play's fill always moves off the resting accent`() {
        accents.forEach { (accent, label) -> assertNotEquals(accent, focusedAccentFill(accent, label)) }
    }

    @Test
    fun `a lightened fill keeps the label at 4_5 to 1`() {
        accents.forEach { (accent, label) ->
            val fill = focusedAccentFill(accent, label)
            val lightened = fill.red + fill.green + fill.blue > accent.red + accent.green + accent.blue
            if (lightened) assertTrue("$accent", contrastRatio(label, fill) >= MIN_TEXT_CONTRAST)
        }
    }
}
