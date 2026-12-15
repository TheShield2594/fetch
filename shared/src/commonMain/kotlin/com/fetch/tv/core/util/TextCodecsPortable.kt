package com.fetch.tv.core.util

// Plain-Kotlin copies of the JDK codecs behind TextCodecs.kt, for platforms without them.
// TextCodecsParityTest runs each against the JDK's, odd inputs included.

private const val BASE64_STANDARD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
private const val BASE64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

internal fun portableBase64Encode(bytes: ByteArray): String {
    val out = StringBuilder((bytes.size + 2) / 3 * 4)
    var i = 0
    while (i + 3 <= bytes.size) {
        val bits = (bytes[i].toInt() and 0xff shl 16) or (bytes[i + 1].toInt() and 0xff shl 8) or (bytes[i + 2].toInt() and 0xff)
        out.append(BASE64_STANDARD[bits ushr 18 and 0x3f]).append(BASE64_STANDARD[bits ushr 12 and 0x3f])
            .append(BASE64_STANDARD[bits ushr 6 and 0x3f]).append(BASE64_STANDARD[bits and 0x3f])
        i += 3
    }
    when (bytes.size - i) {
        1 -> {
            val bits = bytes[i].toInt() and 0xff shl 16
            out.append(BASE64_STANDARD[bits ushr 18 and 0x3f]).append(BASE64_STANDARD[bits ushr 12 and 0x3f]).append("==")
        }
        2 -> {
            val bits = (bytes[i].toInt() and 0xff shl 16) or (bytes[i + 1].toInt() and 0xff shl 8)
            out.append(BASE64_STANDARD[bits ushr 18 and 0x3f]).append(BASE64_STANDARD[bits ushr 12 and 0x3f])
                .append(BASE64_STANDARD[bits ushr 6 and 0x3f]).append('=')
        }
    }
    return out.toString()
}

/** `Base64.getUrlDecoder().decode(String)`, step for step (`decodedOutLength`, then `decode0`). */
internal fun portableBase64UrlDecode(text: String): ByteArray {
    // The JDK reads the string as ISO-8859-1, so a char past 0xFF is '?', which is never valid.
    val src = IntArray(text.length) { text[it].code.let { c -> if (c > 0xff) '?'.code else c } }
    val n = src.size
    if (n == 0) return ByteArray(0)
    if (n < 2) throw IllegalArgumentException("Input byte[] should at least have 2 bytes for base64 bytes")
    val out = ByteArrayBuilder(n)
    var sp = 0
    var bits = 0
    var shiftTo = 18
    while (sp < n) {
        val c = src[sp++]
        if (c == '='.code) {
            if (shiftTo == 6 && (sp == n || src[sp++] != '='.code) || shiftTo == 18) {
                throw IllegalArgumentException("Input byte array has wrong 4-byte ending unit")
            }
            break
        }
        val b = BASE64_URL.indexOf(c.toChar())
        if (b < 0) throw IllegalArgumentException("Illegal base64 character ${c.toString(16)}")
        bits = bits or (b shl shiftTo)
        shiftTo -= 6
        if (shiftTo < 0) {
            out.add(bits shr 16)
            out.add(bits shr 8)
            out.add(bits)
            shiftTo = 18
            bits = 0
        }
    }
    when (shiftTo) {
        6 -> out.add(bits shr 16)
        0 -> {
            out.add(bits shr 16)
            out.add(bits shr 8)
        }
        12 -> throw IllegalArgumentException("Last unit does not have enough valid bits")
    }
    if (sp < n) throw IllegalArgumentException("Input byte array has incorrect ending byte at $sp")
    return out.toByteArray()
}

private const val UPPER_HEX = "0123456789ABCDEF"

private fun Char.isFormUnreserved(): Boolean =
    this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9' || this == '-' || this == '_' || this == '.' || this == '*'

/** `URLEncoder.encode(text, "UTF-8")`: each run of characters to escape is written as its UTF-8 bytes. */
internal fun portableFormUrlEncode(text: String): String {
    val out = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c.isFormUnreserved() -> {
                out.append(c)
                i++
            }
            c == ' ' -> {
                out.append('+')
                i++
            }
            else -> {
                val start = i
                do {
                    val ch = text[i]
                    i++
                    if (ch.isHighSurrogate() && i < text.length && text[i].isLowSurrogate()) i++
                } while (i < text.length && !text[i].isFormUnreserved() && text[i] != ' ')
                for (byte in javaUtf8Bytes(text.substring(start, i))) {
                    val b = byte.toInt() and 0xff
                    out.append('%').append(UPPER_HEX[b ushr 4]).append(UPPER_HEX[b and 0xf])
                }
            }
        }
    }
    return out.toString()
}

/** `Integer.parseInt(text, start, start + 2, 16)`: a sign is allowed, and so are non-ASCII digits. */
private fun parseHexPair(text: String, start: Int): Int {
    var i = start
    val end = start + 2
    val negative = text[i] == '-'
    if (text[i] == '-' || text[i] == '+') i++
    if (i == end) throw NumberFormatException("For input string: \"${text.substring(start, end)}\"")
    var value = 0
    while (i < end) {
        val digit = text[i].digitToIntOrNull(16)
            ?: throw NumberFormatException("For input string: \"${text.substring(start, end)}\"")
        value = value * 16 + digit
        i++
    }
    return if (negative) -value else value
}

/** `URLDecoder.decode(text, "UTF-8")`, with its quirks: `%+4` is byte 4, and `%-0` byte 0. */
internal fun portableFormUrlDecode(text: String): String {
    var changed = false
    val out = StringBuilder(text.length)
    val n = text.length
    var i = 0
    while (i < n) {
        var c = text[i]
        when (c) {
            '+' -> {
                out.append(' ')
                i++
                changed = true
            }
            '%' -> {
                val bytes = ByteArrayBuilder()
                try {
                    while (i + 2 < n && c == '%') {
                        val v = parseHexPair(text, i + 1)
                        if (v < 0) throw IllegalArgumentException("URLDecoder: Illegal hex characters in escape (%) pattern - negative value")
                        bytes.add(v)
                        i += 3
                        if (i < n) c = text[i]
                    }
                } catch (e: NumberFormatException) {
                    throw IllegalArgumentException("URLDecoder: Illegal hex characters in escape (%) pattern - ${e.message}")
                }
                if (i < n && c == '%') throw IllegalArgumentException("URLDecoder: Incomplete trailing escape (%) pattern")
                out.append(bytes.toByteArray().decodeToString())
                changed = true
            }
            else -> {
                out.append(c)
                i++
            }
        }
    }
    return if (changed) out.toString() else text
}

/**
 * `String.format(Locale.US, "%.<decimals>f", value)`. Like the JDK, this rounds the shortest
 * decimal that reads back as [value] half-up (so 0.15 gives 0.2), not its exact binary value.
 */
internal fun portableFormatFixed(value: Double, decimals: Int): String {
    require(decimals >= 0)
    if (value.isNaN()) return "NaN"
    if (value.isInfinite()) return if (value > 0) "Infinity" else "-Infinity"
    val negative = value < 0 || (value == 0.0 && 1.0 / value < 0)
    val (digits, pointPosition) = shortestDigits(kotlin.math.abs(value))
    // digits × 10^(pointPosition - digits.length); keep `decimals` places, rounding half-up.
    val keep = pointPosition + decimals
    val rounded: String
    var point = pointPosition
    if (keep < 0) {
        rounded = ""
    } else if (keep >= digits.length) {
        rounded = digits + "0".repeat(keep - digits.length)
    } else {
        val kept = digits.substring(0, keep).toCharArray()
        if (digits[keep] >= '5') {
            var j = kept.size - 1
            while (j >= 0 && kept[j] == '9') {
                kept[j] = '0'
                j--
            }
            if (j >= 0) {
                kept[j] = kept[j] + 1
                rounded = kept.concatToString()
            } else {
                rounded = "1" + kept.concatToString()
                point++
            }
        } else {
            rounded = kept.concatToString()
        }
    }
    // rounded holds the digits down to `decimals` places; the integer part is its first `point` digits.
    val total = point + decimals
    val padded = if (rounded.length < total) "0".repeat(total - rounded.length) + rounded else rounded
    val intDigits = padded.length - decimals
    val integerPart = if (intDigits <= 0) "0" else padded.substring(0, intDigits).trimStart('0').ifEmpty { "0" }
    val fraction = if (intDigits < 0) padded.padStart(decimals, '0') else padded.substring(intDigits)
    val sign = if (negative) "-" else ""
    return if (decimals == 0) "$sign$integerPart" else "$sign$integerPart.$fraction"
}

/**
 * The digits of the shortest decimal that reads back as [value] (positive, finite), without
 * leading or trailing zeros, and where the decimal point goes in them: (`"15"`, 0) for 0.15.
 */
private fun shortestDigits(value: Double): Pair<String, Int> {
    if (value == 0.0) return "0" to 1
    val text = value.toString()
    val mantissa = text.substringBefore('E').substringBefore('e')
    val exponent = if (mantissa.length < text.length) text.substring(mantissa.length + 1).toInt() else 0
    val intPart = mantissa.substringBefore('.')
    val fracPart = if ('.' in mantissa) mantissa.substringAfter('.') else ""
    val all = intPart + fracPart
    val leading = all.indexOfFirst { it != '0' }
    if (leading < 0) return "0" to 1
    val digits = all.substring(leading).trimEnd('0').ifEmpty { "0" }
    return digits to intPart.length + exponent - leading
}
