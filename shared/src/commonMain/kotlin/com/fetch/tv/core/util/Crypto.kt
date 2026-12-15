package com.fetch.tv.core.util

/** The SHA-256 digest of [data]. */
expect fun sha256(data: ByteArray): ByteArray

/**
 * PBKDF2 with HMAC-SHA256: [password] as UTF-8 (an unpaired surrogate as `?`), `keyBits / 8`
 * bytes long (rounded down, as the JDK does).
 * Throws IllegalArgumentException for an empty [salt] or a non-positive [iterations] or
 * [keyBits], as the JVM's `PBEKeySpec` does.
 */
expect fun pbkdf2HmacSha256(password: String, salt: ByteArray, iterations: Int, keyBits: Int): ByteArray

/** [count] bytes from the platform's cryptographically secure generator. */
expect fun secureRandomBytes(count: Int): ByteArray

/** Two lowercase hex digits per byte, as `"%02x".format` gives. */
fun ByteArray.toLowerHex(): String {
    val digits = "0123456789abcdef"
    val out = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xff
        out.append(digits[value ushr 4]).append(digits[value and 0xf])
    }
    return out.toString()
}

/** True when [a] and [b] hold the same bytes, taking the same time whichever byte differs. */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (b.isEmpty()) return a.isEmpty()
    var result = a.size xor b.size
    for (i in a.indices) result = result or (a[i].toInt() xor b[i % b.size].toInt())
    return result == 0
}
