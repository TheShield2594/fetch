package com.fetch.tv.ui.brand

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DotMatrixTest {
    @Test
    fun `the wordmark is as wide as the website draws it`() {
        // dotMatrix("FETCH").width is 33 on the website.
        assertEquals(33, DotMatrix.layout("FETCH").second)
    }

    @Test
    fun `F lights its stem and two arms`() {
        // 7 in the stem, 4 across the top, 3 more across the middle.
        assertEquals(14, DotMatrix.layout("F").first.size)
    }

    @Test
    fun `a missing glyph is an error - not a gap`() {
        assertFailsWith<IllegalArgumentException> { DotMatrix.layout("FIX") }
    }
}
