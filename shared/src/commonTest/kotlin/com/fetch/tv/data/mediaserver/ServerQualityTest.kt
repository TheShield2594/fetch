package com.fetch.tv.data.mediaserver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Media server quality" (#1718). */
class ServerQualityTest {
    @Test
    fun `only the limits offered are limits`() {
        assertEquals(8_000, ServerQuality.normalized(8_000))
        assertNull(ServerQuality.normalized(7_999))
        assertNull(ServerQuality.normalized(0))
        assertNull(ServerQuality.normalized(null))
    }

    @Test
    fun `a file over the limit or of unknown bitrate is transcoded and Original never is`() {
        assertFalse(ServerQuality.isOver(8_000_000, 8_000))
        assertTrue(ServerQuality.isOver(8_000_001, 8_000))
        assertTrue(ServerQuality.isOver(null, 20_000))
        assertTrue(ServerQuality.isOver(0, 20_000))
        assertFalse(ServerQuality.isOver(90_000_000, null))
        assertFalse(ServerQuality.isOver(null, null))
    }
}
