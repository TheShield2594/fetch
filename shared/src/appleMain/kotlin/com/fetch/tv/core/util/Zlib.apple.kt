package com.fetch.tv.core.util

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSDataCompressionAlgorithmZlib
import platform.Foundation.dataWithBytes
import platform.Foundation.decompressedDataUsingAlgorithm
import platform.posix.memcpy

/**
 * Foundation's "zlib" algorithm is raw DEFLATE (RFC 1951), so the two-byte header and the
 * four-byte Adler-32 trailer are taken off first. The trailer isn't checked, as a stream cut
 * short fails to inflate anyway.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun zlibInflate(bytes: ByteArray, maxBytes: Int): ByteArray? {
    if (!isZlibHeader(bytes) || bytes.size < 2 + 4 + 1) return null
    val deflated = bytes.copyOfRange(2, bytes.size - 4)
    val data = deflated.usePinned { NSData.dataWithBytes(it.addressOf(0), deflated.size.toULong()) }
    val inflated = data.decompressedDataUsingAlgorithm(NSDataCompressionAlgorithmZlib, null) ?: return null
    val size = inflated.length.toLong()
    if (size > maxBytes) return null
    val out = ByteArray(size.toInt())
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), inflated.bytes, inflated.length) }
    return out
}
