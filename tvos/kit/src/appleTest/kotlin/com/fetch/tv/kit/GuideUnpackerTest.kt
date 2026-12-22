package com.fetch.tv.kit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Unpacking a gzipped guide as it downloads (#1693). */
class GuideUnpackerTest {
    /** "guide", gzipped. */
    @OptIn(ExperimentalStdlibApi::class)
    private val file = "1f8b08000000000002ff4b2fcd4c49050035c79eca05000000".hexToByteArray()

    private fun unpack(bytes: ByteArray, piece: Int, maxBytes: Long = 1_000): String {
        val unpacker = GuideUnpacker(maxBytes)
        val text = StringBuilder()
        try {
            for (at in bytes.indices step piece) {
                val next = bytes.copyOfRange(at, minOf(at + piece, bytes.size))
                unpacker.feed(next, next.size) { out, length -> text.append(out.decodeToString(0, length)) }
            }
            unpacker.finish { out, length -> text.append(out.decodeToString(0, length)) }
        } finally {
            unpacker.close()
        }
        return text.toString()
    }

    @Test
    fun plainAndGzippedFilesComeThroughWhole() {
        for (piece in listOf(1, 7, 1_000)) {
            assertEquals("<tv/>", unpack("<tv/>".encodeToByteArray(), piece))
            assertEquals("guide", unpack(file, piece))
            assertEquals("guideguide", unpack(file + file, piece))
            // Padding after the file isn't part of it.
            assertEquals("guide", unpack(file + ByteArray(1), piece))
            assertEquals("guide", unpack(file + ByteArray(600), piece))
        }
    }

    @Test
    fun aFileCutShortIsAnErrorInItsFirstPartOrALaterOne() {
        for (piece in listOf(1, 7, 1_000)) {
            assertFailsWith<IllegalStateException> { unpack(file.copyOf(file.size - 9), piece) }
            assertFailsWith<IllegalStateException> { unpack(file + file.copyOf(10), piece) }
        }
    }

    @Test
    fun aFileLargerThanAllowedIsRefused() {
        assertFailsWith<IllegalStateException> { unpack(file, piece = 7, maxBytes = 4) }
    }
}
