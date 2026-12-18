package com.fetch.tv.kit

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSDataCompressionAlgorithmZlib
import platform.Foundation.dataWithBytes
import platform.Foundation.decompressedDataUsingAlgorithm
import platform.posix.memcpy

/** Unpacks gzip files (`guide.xml.gz`) with Foundation's DEFLATE decoder. */
@OptIn(ExperimentalForeignApi::class)
internal object Gunzip {
    /** Whether [bytes] start with gzip's magic number: providers serve `.gz` files with any content type. */
    fun isGzip(bytes: ByteArray): Boolean = bytes.size > 18 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    /**
     * The contents of the gzip file [bytes] (its first member), or null when it can't be read or
     * would unpack to more than [maxBytes].
     */
    fun inflate(bytes: ByteArray, maxBytes: Int): ByteArray? {
        if (!isGzip(bytes) || bytes[2] != 8.toByte()) return null
        val flags = bytes[3].toInt() and 0xff
        var at = 10
        // The optional header fields: extra (4), file name (8), comment (16), header CRC (2).
        if (flags and 4 != 0) {
            if (at + 2 > bytes.size) return null
            at += 2 + ((bytes[at].toInt() and 0xff) or ((bytes[at + 1].toInt() and 0xff) shl 8))
        }
        if (flags and 8 != 0) at = zeroEnd(bytes, at) ?: return null
        if (flags and 16 != 0) at = zeroEnd(bytes, at) ?: return null
        if (flags and 2 != 0) at += 2
        // The member ends with its CRC and length (8 bytes); Foundation reads the raw DEFLATE between.
        val end = bytes.size - 8
        if (at >= end) return null
        val deflated = bytes.copyOfRange(at, end)
        val data = deflated.usePinned { NSData.dataWithBytes(it.addressOf(0), deflated.size.toULong()) }
        val inflated = data.decompressedDataUsingAlgorithm(NSDataCompressionAlgorithmZlib, null) ?: return null
        val size = inflated.length.toLong()
        if (size > maxBytes) return null
        val out = ByteArray(size.toInt())
        if (size > 0) out.usePinned { memcpy(it.addressOf(0), inflated.bytes, inflated.length) }
        return out
    }

    private fun zeroEnd(bytes: ByteArray, from: Int): Int? {
        var i = from
        while (i < bytes.size && bytes[i] != 0.toByte()) i++
        return if (i < bytes.size) i + 1 else null
    }
}
