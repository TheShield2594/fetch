package com.fetch.tv.core.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class PinWaitTest {
    @Test
    fun `says the wait in words, rounding minutes up`() {
        assertEquals("30 seconds", PinWait.inWords(30))
        assertEquals("1 second", PinWait.inWords(1))
        assertEquals("a minute", PinWait.inWords(60))
        assertEquals("2 minutes", PinWait.inWords(61))
        assertEquals("5 minutes", PinWait.inWords(300))
    }
}
