package com.fetch.tv.kit

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.inflateReset
import platform.zlib.z_stream

/**
 * A file that may be gzipped (`guide.xml.gz`), unpacked piece by piece as it downloads, so
 * neither the file nor what it unpacks to is ever whole in memory. One that isn't gzipped comes
 * through as it is: providers serve either with any name and content type. [close] it when done.
 *
 * Throws [IllegalStateException] when the file is broken or unpacks to more than [maxBytes].
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal class GuideUnpacker(private val maxBytes: Long) {
    private var stream: z_stream? = null
    private var decided = false
    /** The first byte, while the second hasn't come. */
    private var first = ByteArray(0)
    private val out = ByteArray(64 * 1024)
    private var total = 0L

    /** gzip files put one after the other are one file; and how many ended. */
    private var ended = 0
    private var betweenFiles = false
    private var restIgnored = false

    /** The next [length] of [bytes]; [onBytes] is given what they unpack to, in a buffer that is used again. */
    fun feed(bytes: ByteArray, length: Int, onBytes: (ByteArray, Int) -> Unit) {
        if (length == 0) return
        if (decided) return unpack(bytes, length, onBytes)
        val start = first + bytes.copyOf(length)
        if (start.size < 2) {
            first = start
            return
        }
        decided = true
        first = ByteArray(0)
        if (start[0] == 0x1f.toByte() && start[1] == 0x8b.toByte()) stream = open()
        unpack(start, start.size, onBytes)
    }

    /** The file ended; throws when it was cut short. */
    fun finish(onBytes: (ByteArray, Int) -> Unit) {
        if (!decided && first.isNotEmpty()) onBytes(first, first.size)
        val zipped = stream ?: return
        if (!restIgnored && !betweenFiles && (ended == 0 || startedAnother(zipped))) error("The gzip file is cut short")
    }

    fun close() {
        stream?.let {
            inflateEnd(it.ptr)
            nativeHeap.free(it)
        }
        stream = null
    }

    private fun open(): z_stream {
        val opened = nativeHeap.alloc<z_stream>()
        opened.zalloc = null
        opened.zfree = null
        opened.opaque = null
        opened.next_in = null
        opened.avail_in = 0u
        // The largest window, and 16 for gzip's own header and checksum.
        if (inflateInit2_(opened.ptr, 15 + 16, ZLIB_VERSION, sizeOf<z_stream>().toInt()) != Z_OK) {
            nativeHeap.free(opened)
            error("Couldn't start unpacking")
        }
        return opened
    }

    private fun unpack(bytes: ByteArray, length: Int, onBytes: (ByteArray, Int) -> Unit) {
        val zipped = stream ?: return give(bytes, length, onBytes)
        if (restIgnored) return
        bytes.usePinned { input ->
            zipped.next_in = input.addressOf(0).reinterpret()
            zipped.avail_in = length.convert()
            while (true) {
                if (betweenFiles) {
                    if (zipped.avail_in == 0u) return
                    inflateReset(zipped.ptr)
                    betweenFiles = false
                }
                val (result, produced) = out.usePinned { output ->
                    zipped.next_out = output.addressOf(0).reinterpret()
                    zipped.avail_out = out.size.convert()
                    inflate(zipped.ptr, Z_NO_FLUSH) to out.size - zipped.avail_out.toInt()
                }
                if (produced > 0) {
                    give(out, produced, onBytes)
                }
                when (result) {
                    Z_STREAM_END -> {
                        ended++
                        betweenFiles = true
                    }
                    // Nothing more to do until there is more input.
                    Z_OK, Z_BUF_ERROR -> if (zipped.avail_in == 0u && produced < out.size) return
                    else -> {
                        // What follows a whole file and isn't another is padding.
                        if (ended == 0 || startedAnother(zipped, refused = true)) error("The gzip file is broken")
                        restIgnored = true
                        return
                    }
                }
            }
        }
    }

    /**
     * Whether what follows a whole file is another one, by its first two bytes, and not padding:
     * zlib takes both to look at them, and goes no further when they are [refused].
     */
    private fun startedAnother(zipped: z_stream, refused: Boolean = false): Boolean =
        zipped.total_in.toLong() >= if (refused) 3L else 2L

    private fun give(bytes: ByteArray, length: Int, onBytes: (ByteArray, Int) -> Unit) {
        total += length
        check(total <= maxBytes) { "The file is too large" }
        onBytes(bytes, length)
    }
}
