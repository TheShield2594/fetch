package com.fetch.tv.core.util

// SHA-256 (FIPS 180-4), HMAC (RFC 2104) and PBKDF2 (RFC 8018) in plain Kotlin, for platforms
// without the JVM's. CryptoParityTest checks them against MessageDigest and SecretKeyFactory.

private val K = intArrayOf(
    0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
    -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
    -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
    -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e
)

private class Sha256State {
    val h = intArrayOf(
        0x6a09e667, -0x4498517b, 0x3c6ef372, -0x5ab00ac6, 0x510e527f, -0x64fa9774, 0x1f83d9ab, 0x5be0cd19
    )
    private val w = IntArray(64)

    fun compress(block: ByteArray, offset: Int) {
        for (t in 0 until 16) {
            val i = offset + t * 4
            w[t] = (block[i].toInt() and 0xff shl 24) or (block[i + 1].toInt() and 0xff shl 16) or
                (block[i + 2].toInt() and 0xff shl 8) or (block[i + 3].toInt() and 0xff)
        }
        for (t in 16 until 64) {
            val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
            val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
            w[t] = w[t - 16] + s0 + w[t - 7] + s1
        }
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
        var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (t in 0 until 64) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val temp1 = hh + s1 + ch + K[t] + w[t]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val temp2 = s0 + maj
            hh = g; g = f; f = e; e = d + temp1
            d = c; c = b; b = a; a = temp1 + temp2
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }
}

/** SHA-256 of the concatenation of [parts]. */
private fun sha256Of(vararg parts: ByteArray): ByteArray {
    val state = Sha256State()
    val buffer = ByteArray(64)
    var buffered = 0
    var total = 0L
    for (part in parts) {
        for (byte in part) {
            buffer[buffered++] = byte
            if (buffered == 64) {
                state.compress(buffer, 0)
                buffered = 0
            }
        }
        total += part.size
    }
    buffer[buffered++] = 0x80.toByte()
    if (buffered > 56) {
        buffer.fill(0, buffered, 64)
        state.compress(buffer, 0)
        buffered = 0
    }
    buffer.fill(0, buffered, 56)
    val bits = total * 8
    for (i in 0 until 8) buffer[56 + i] = (bits ushr (56 - 8 * i)).toByte()
    state.compress(buffer, 0)
    val out = ByteArray(32)
    for (i in 0 until 8) {
        out[i * 4] = (state.h[i] ushr 24).toByte()
        out[i * 4 + 1] = (state.h[i] ushr 16).toByte()
        out[i * 4 + 2] = (state.h[i] ushr 8).toByte()
        out[i * 4 + 3] = state.h[i].toByte()
    }
    return out
}

internal fun portableSha256(data: ByteArray): ByteArray = sha256Of(data)

private class HmacSha256(key: ByteArray) {
    private val inner: ByteArray
    private val outer: ByteArray

    init {
        val block = ByteArray(64)
        (if (key.size > 64) sha256Of(key) else key).copyInto(block)
        inner = ByteArray(64) { (block[it].toInt() xor 0x36).toByte() }
        outer = ByteArray(64) { (block[it].toInt() xor 0x5c).toByte() }
    }

    fun mac(vararg message: ByteArray): ByteArray = sha256Of(outer, sha256Of(inner, *message))
}

internal fun portableHmacSha256(key: ByteArray, message: ByteArray): ByteArray = HmacSha256(key).mac(message)

internal fun portablePbkdf2HmacSha256(password: String, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray {
    require(salt.isNotEmpty()) { "the salt parameter must be non-empty" }
    require(iterations > 0) { "invalid iterationCount value" }
    require(keyBits > 0) { "invalid keyLength value" }
    val prf = HmacSha256(javaUtf8Bytes(password))
    // keyBits / 8, rounded down, as the JDK does: 257 bits give 32 bytes, 7 bits none.
    val length = keyBits / 8
    val out = ByteArray(length)
    var block = 1
    var offset = 0
    while (offset < length) {
        val index = byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte())
        var u = prf.mac(salt, index)
        val t = u.copyOf()
        for (round in 1 until iterations) {
            u = prf.mac(u)
            for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
        }
        t.copyInto(out, offset, 0, minOf(32, length - offset))
        offset += 32
        block++
    }
    return out
}

/**
 * [text] as UTF-8 the way the JVM's encoder writes it: an unpaired surrogate becomes `?`.
 * Kotlin/Native's own encoder writes U+FFFD there instead.
 */
internal fun javaUtf8Bytes(text: String): ByteArray {
    val out = ByteArrayBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.code < 0x80 -> out.add(c.code)
            c.code < 0x800 -> {
                out.add(0xc0 or (c.code shr 6))
                out.add(0x80 or (c.code and 0x3f))
            }
            c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> {
                val cp = 0x10000 + ((c.code - 0xd800) shl 10) + (text[i + 1].code - 0xdc00)
                out.add(0xf0 or (cp shr 18))
                out.add(0x80 or ((cp shr 12) and 0x3f))
                out.add(0x80 or ((cp shr 6) and 0x3f))
                out.add(0x80 or (cp and 0x3f))
                i++
            }
            c.isSurrogate() -> out.add('?'.code)
            else -> {
                out.add(0xe0 or (c.code shr 12))
                out.add(0x80 or ((c.code shr 6) and 0x3f))
                out.add(0x80 or (c.code and 0x3f))
            }
        }
        i++
    }
    return out.toByteArray()
}

internal class ByteArrayBuilder(capacity: Int = 16) {
    private var bytes = ByteArray(maxOf(capacity, 16))
    var size = 0
        private set

    fun add(byte: Int) {
        if (size == bytes.size) bytes = bytes.copyOf(size * 2)
        bytes[size++] = byte.toByte()
    }

    fun toByteArray(): ByteArray = bytes.copyOf(size)
}
