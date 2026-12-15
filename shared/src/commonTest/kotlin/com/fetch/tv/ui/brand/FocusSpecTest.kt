package com.fetch.tv.ui.brand

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FocusSpecTest {
    @Test
    fun `the ring is 3 dp - and 4_5 dp with increase contrast`() {
        assertEquals(3f, FocusSpec.ringWidthDp(highContrast = false))
        assertEquals(4.5f, FocusSpec.ringWidthDp(highContrast = true))
    }

    @Test
    fun `a focused control grows about 5 percent - short of a card's lift`() {
        assertEquals(1.05f, FocusSpec.CONTROL_SCALE)
        assertTrue(FocusSpec.CONTROL_SCALE < FocusSpec.CARD_SCALE)
    }
}
