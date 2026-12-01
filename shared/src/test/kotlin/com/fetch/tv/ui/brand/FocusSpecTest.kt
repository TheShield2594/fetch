package com.fetch.tv.ui.brand

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusSpecTest {
    @Test
    fun `the ring is 2 dp, and 3 dp with increase contrast`() {
        assertEquals(2f, FocusSpec.ringWidthDp(highContrast = false))
        assertEquals(3f, FocusSpec.ringWidthDp(highContrast = true))
    }
}
