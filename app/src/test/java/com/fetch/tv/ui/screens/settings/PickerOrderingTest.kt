package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PickerOrderingTest {

    private val codes = listOf("ar", "de", "en", "fr", "pt", "pt-br")

    @Test
    fun `current pick then device language come first`() {
        val order = pinnedLanguageOrder(codes, selected = "fr", deviceLanguage = "de")
        assertEquals(listOf("fr", "de", "ar", "en", "pt", "pt-br"), order.codes)
        assertEquals(2, order.pinned)
    }

    @Test
    fun `a device language that is also the pick is pinned once`() {
        val order = pinnedLanguageOrder(codes, selected = "de", deviceLanguage = "de")
        assertEquals(listOf("de", "ar", "en", "fr", "pt", "pt-br"), order.codes)
        assertEquals(1, order.pinned)
    }

    @Test
    fun `a device region pins its plain language`() {
        val order = pinnedLanguageOrder(codes, selected = null, deviceLanguage = "pt-PT")
        assertEquals("pt", order.codes.first())
        assertEquals(1, order.pinned)
    }

    @Test
    fun `an exact device tag wins over its plain language`() {
        val order = pinnedLanguageOrder(listOf("en", "en-au", "fr"), selected = null, deviceLanguage = "en-AU")
        assertEquals(listOf("en-au", "en", "fr"), order.codes)
        assertEquals(1, order.pinned)
    }

    @Test
    fun `nothing to pin keeps the order`() {
        val order = pinnedLanguageOrder(codes, selected = "device", deviceLanguage = "xx")
        assertEquals(codes, order.codes)
        assertEquals(0, order.pinned)
    }

    @Test
    fun `letter jump moves between first rows of each letter`() {
        // None, a pinned row, then A A B C C.
        val letters = listOf(null, null, 'A', 'A', 'B', 'C', 'C')
        assertEquals(2, letterJumpTarget(letters, current = 0, forward = true))
        assertEquals(4, letterJumpTarget(letters, current = 2, forward = true))
        assertEquals(5, letterJumpTarget(letters, current = 4, forward = true))
        assertNull(letterJumpTarget(letters, current = 6, forward = true))
        assertEquals(5, letterJumpTarget(letters, current = 6, forward = false))
        assertEquals(4, letterJumpTarget(letters, current = 5, forward = false))
        assertEquals(2, letterJumpTarget(letters, current = 4, forward = false))
        assertNull(letterJumpTarget(letters, current = 2, forward = false))
    }

    @Test
    fun `jump letter skips leading punctuation`() {
        assertEquals('E', jumpLetter("English"))
        assertEquals('O', jumpLetter("(Original)"))
        assertNull(jumpLetter("—"))
    }
}
