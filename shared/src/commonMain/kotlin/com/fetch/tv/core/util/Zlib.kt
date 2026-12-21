package com.fetch.tv.core.util

/**
 * The contents of the zlib stream [bytes] (RFC 1950: a two-byte header, DEFLATE data and an
 * Adler-32 trailer), as `java.util.zip.Inflater` reads it; null when it can't be read or would
 * unpack to more than [maxBytes].
 */
expect fun zlibInflate(bytes: ByteArray, maxBytes: Int): ByteArray?

/** Whether [bytes] start with a zlib header Fetch can read: DEFLATE, a valid check, no preset dictionary. */
internal fun isZlibHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 2) return false
    val cmf = bytes[0].toInt() and 0xff
    val flg = bytes[1].toInt() and 0xff
    return cmf and 0x0f == 8 && (cmf shr 4) <= 7 && (cmf * 256 + flg) % 31 == 0 && flg and 0x20 == 0
}
