package com.fetch.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #727: a chunk that is not the requested range, or is short, fails the hash. */
class OpenSubtitlesHasherTest {

    @Test
    fun `the tail chunk needs a 206 from its own offset`() {
        assertTrue(OpenSubtitlesHasher.rangeResponseUsable(206, "bytes 1000-1999/2000", 1000))
        assertFalse(OpenSubtitlesHasher.rangeResponseUsable(206, "bytes 0-999/2000", 1000))
        // A server that ignores Range answers 200 with the file's start.
        assertFalse(OpenSubtitlesHasher.rangeResponseUsable(200, null, 1000))
        assertFalse(OpenSubtitlesHasher.rangeResponseUsable(404, null, 1000))
        // A 206 that does not say where its bytes start is not trusted for the tail.
        assertFalse(OpenSubtitlesHasher.rangeResponseUsable(206, null, 1000))
        assertFalse(OpenSubtitlesHasher.rangeResponseUsable(206, "garbage", 1000))
    }

    @Test
    fun `the head chunk may come from a plain 200`() {
        assertTrue(OpenSubtitlesHasher.rangeResponseUsable(200, null, 0))
        assertTrue(OpenSubtitlesHasher.rangeResponseUsable(206, null, 0))
    }

    @Test
    fun `a short read gives no sum`() {
        assertNull(OpenSubtitlesHasher.chunkSum(ByteArray(15).inputStream(), 16))
    }

    @Test
    fun `a full read sums little-endian longs`() {
        val bytes = ByteArray(16).also { it[0] = 1; it[8] = 2 }
        assertEquals(3L, OpenSubtitlesHasher.chunkSum(bytes.inputStream(), 16))
    }
}
