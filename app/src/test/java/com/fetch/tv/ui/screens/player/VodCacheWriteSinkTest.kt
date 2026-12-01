@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.net.Uri
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSpec
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VodCacheWriteSinkTest {

    private class RecordingSink : DataSink {
        val bytes = ByteArrayOutputStream()
        var opens = 0
        var closes = 0
        var writeCalls = 0
        @Volatile var failWrites = false
        var failClose = false

        override fun open(dataSpec: DataSpec) {
            opens++
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            writeCalls++
            if (failWrites) throw IOException("disk full")
            bytes.write(buffer, offset, length)
        }

        override fun close() {
            closes++
            if (failClose) throw IOException("close failed")
        }
    }

    private val dataSpec = DataSpec(mockk<Uri>(relaxed = true))
    private val delegate = RecordingSink()
    private val counters = VodCacheWriteSink.Counters()
    private val sink = VodCacheWriteSink(delegate, counters)

    private fun payload(size: Int) = ByteArray(size) { (it * 31 + 7).toByte() }

    /** Writes [data] the way CacheDataSource does: in small read-sized pieces. */
    private fun writeInPieces(data: ByteArray, pieceSize: Int = 1_000) {
        var offset = 0
        while (offset < data.size) {
            val length = minOf(pieceSize, data.size - offset)
            sink.write(data, offset, length)
            offset += length
        }
    }

    @Test
    fun `every byte reaches the delegate in order by the time close returns`() {
        val data = payload(200_000) // spans several 64 KiB buffers plus a partial tail
        sink.open(dataSpec)
        writeInPieces(data)
        sink.close()

        assertArrayEquals(data, delegate.bytes.toByteArray())
        assertEquals(1, delegate.opens)
        assertEquals(1, delegate.closes)
        assertEquals(200_000L, counters.bytesWritten.get())
        assertEquals(1L, counters.spans.get())
        assertEquals(0L, counters.errors.get())
    }

    @Test
    fun `small reads are batched into buffer-sized writes`() {
        sink.open(dataSpec)
        writeInPieces(payload(64 * 1024 * 2), pieceSize = 1_024)
        sink.close()

        assertEquals(2, delegate.writeCalls)
    }

    @Test
    fun `a partial buffer is held back until close`() {
        sink.open(dataSpec)
        sink.write(payload(10_000), 0, 10_000)

        assertEquals(0, delegate.writeCalls)
        sink.close()
        assertEquals(10_000, delegate.bytes.size())
    }

    @Test
    fun `the write offset is honoured`() {
        val data = payload(100)
        sink.open(dataSpec)
        sink.write(data, 40, 20)
        sink.close()

        assertArrayEquals(data.copyOfRange(40, 60), delegate.bytes.toByteArray())
    }

    @Test
    fun `a failed delegate write stops caching the span without throwing`() {
        delegate.failWrites = true
        sink.open(dataSpec)
        writeInPieces(payload(200_000))
        sink.close()

        assertEquals("only the first write is attempted", 1, delegate.writeCalls)
        assertEquals(1L, counters.errors.get())
        assertEquals(0L, counters.bytesWritten.get())
        assertEquals("the delegate still commits what it has", 1, delegate.closes)
    }

    @Test
    fun `opening a new span clears an earlier failure`() {
        delegate.failWrites = true
        sink.open(dataSpec)
        writeInPieces(payload(70_000))
        sink.close()

        delegate.failWrites = false
        val data = payload(5_000)
        sink.open(dataSpec)
        sink.write(data, 0, data.size)
        sink.close()

        assertArrayEquals(data, delegate.bytes.toByteArray())
        assertEquals(2L, counters.spans.get())
    }

    @Test
    fun `a delegate close failure is counted and rethrown`() {
        delegate.failClose = true
        sink.open(dataSpec)
        sink.write(payload(10), 0, 10)
        try {
            sink.close()
            fail("close should rethrow the delegate failure")
        } catch (expected: IOException) {
            assertEquals("close failed", expected.message)
        }
        assertEquals(1L, counters.errors.get())
    }

    @Test
    fun `close keeps the caller's interrupt flag`() {
        sink.open(dataSpec)
        sink.write(payload(10), 0, 10)
        Thread.currentThread().interrupt()
        try {
            sink.close()
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `counters reset to zero`() {
        sink.open(dataSpec)
        writeInPieces(payload(70_000))
        sink.close()

        counters.reset()

        assertEquals(0L, counters.bytesWritten.get())
        assertEquals(0L, counters.spans.get())
        assertEquals(0L, counters.writeTimeMs.get())
        assertEquals(0L, counters.closeWaitMs.get())
    }
}
