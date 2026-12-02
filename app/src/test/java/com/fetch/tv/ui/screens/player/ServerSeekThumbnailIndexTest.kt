package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import com.fetch.tv.data.mediaserver.mediabrowser.TrickplayChoice
import com.fetch.tv.data.mediaserver.mediabrowser.TrickplayInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerSeekThumbnailIndexTest {

    private val tiles = ServerSeekThumbnails.Tiles(
        tileUrl = "https://jf/Videos/1/Trickplay/320/{index}.jpg?mediaSourceId=a",
        headers = emptyMap(),
        width = 320,
        height = 180,
        columns = 10,
        rows = 10,
        thumbnailCount = 250,
        intervalMs = 10_000
    )

    @Test
    fun `a trickplay thumbnail is found in its tile`() {
        assertEquals(TrickplaySpot(tile = 0, x = 0, y = 0, positionMs = 0), TrickplayLayout.locate(tiles, 0))
        // Thumbnail 23: tile 0, column 3, row 2.
        assertEquals(TrickplaySpot(tile = 0, x = 960, y = 360, positionMs = 230_000), TrickplayLayout.locate(tiles, 235_000))
        // Thumbnail 105: tile 1, column 5, row 0.
        assertEquals(TrickplaySpot(tile = 1, x = 1600, y = 0, positionMs = 1_050_000), TrickplayLayout.locate(tiles, 1_050_000))
        // Past the end: the last thumbnail.
        assertEquals(2, TrickplayLayout.locate(tiles, 99_000_000)!!.tile)
        assertEquals("https://jf/Videos/1/Trickplay/320/2.jpg?mediaSourceId=a", tiles.urlForTile(2))
    }

    @Test
    fun `the smallest trickplay width that reads well in the bubble is used`() {
        val small = TrickplayInfo(160, 90, 10, 10, 100, 10_000)
        val medium = TrickplayInfo(320, 180, 10, 10, 100, 10_000)
        val large = TrickplayInfo(640, 360, 10, 10, 100, 10_000)
        assertEquals(medium, TrickplayChoice.pick(listOf(large, small, medium)))
        assertEquals(small, TrickplayChoice.pick(listOf(small)))
        assertNull(TrickplayChoice.pick(listOf(TrickplayInfo(320, 180, 0, 10, 100, 10_000))))
    }

    @Test
    fun `a BIF file is read and its images found by time`() {
        val images = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), byteArrayOf(6))
        val bif = BifIndex.parse(bif(images, separationMs = 10_000))!!
        assertEquals(3, bif.size)
        assertEquals(0L, bif.imageAt(0)!!.first)
        assertArrayEquals(byteArrayOf(1, 2, 3), bif.imageAt(9_999)!!.second)
        assertArrayEquals(byteArrayOf(4, 5), bif.imageAt(10_000)!!.second)
        assertEquals(20_000L, bif.imageAt(500_000)!!.first)
        assertArrayEquals(byteArrayOf(6), bif.imageAt(500_000)!!.second)
    }

    @Test
    fun `a file that isn't a BIF is refused`() {
        assertNull(BifIndex.parse(ByteArray(100)))
        assertNull(BifIndex.parse(byteArrayOf(1, 2, 3)))
        // The right magic but a table that runs past the end.
        val truncated = bif(listOf(byteArrayOf(1)), separationMs = 1000).copyOf(70)
        assertNull(BifIndex.parse(truncated))
    }

    @Test
    fun `a failed download is retried after a pause, up to three times`() {
        var now = 0L
        val gate = DownloadRetryGate(nowMs = { now }, maxFailures = 3, retryAfterMs = 15_000L)
        assertEquals(true, gate.mayTry(4))
        gate.failed(4)
        assertEquals(false, gate.mayTry(4))
        now = 15_000L
        assertEquals(true, gate.mayTry(4))
        gate.failed(4); now += 15_000L; gate.failed(4); now += 15_000L
        assertEquals(false, gate.mayTry(4))
        // Another tile, or a success, starts afresh.
        assertEquals(true, gate.mayTry(5))
        gate.succeeded(4)
        assertEquals(true, gate.mayTry(4))
    }

    private fun bif(images: List<ByteArray>, separationMs: Int): ByteArray {
        val tableSize = (images.size + 1) * 8
        val total = 64 + tableSize + images.sumOf { it.size }
        val buffer = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(byteArrayOf(0x89.toByte(), 0x42, 0x49, 0x46, 0x0d, 0x0a, 0x1a, 0x0a))
        buffer.putInt(0) // version
        buffer.putInt(images.size)
        buffer.putInt(separationMs)
        buffer.position(64)
        var offset = 64 + tableSize
        images.forEachIndexed { index, image ->
            buffer.putInt(index)
            buffer.putInt(offset)
            offset += image.size
        }
        buffer.putInt(-1)
        buffer.putInt(offset)
        images.forEach { buffer.put(it) }
        return buffer.array()
    }
}
