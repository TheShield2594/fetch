package com.fetch.tv.ui.screens.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class ChunkSizeSliderTest {
    private val sizesKb = listOf(256, 512, 1024, 2048, 4096, 8192, 16384, 24576)

    @Test
    fun `a listed size maps to its own entry`() {
        assertEquals(3, nearestChunkSizeIndex(sizesKb, 2048))
    }

    @Test
    fun `an off-list size from the memory budget maps to the nearest entry, not the first`() {
        // 15 MB is not on the list; it used to show as index 0 ("256 KB").
        assertEquals(6, nearestChunkSizeIndex(sizesKb, 15 * 1024))
        assertEquals(4, nearestChunkSizeIndex(sizesKb, 5 * 1024))
    }

    @Test
    fun `an empty list maps to zero`() {
        assertEquals(0, nearestChunkSizeIndex(emptyList(), 4096))
    }

    @Test
    fun `the stored size is labelled in whole MB only when it is one`() {
        assertEquals(15, chunkSizeInWholeMb(15 * 1024))
        assertEquals(null, chunkSizeInWholeMb(768))
        assertEquals(null, chunkSizeInWholeMb(1536))
    }
}
