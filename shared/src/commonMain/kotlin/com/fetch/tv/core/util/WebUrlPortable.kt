package com.fetch.tv.core.util

/*
 * OkHttp 5's HttpUrl parser and printer (HttpUrl.Builder.parse, canonicalize, percentDecode,
 * toCanonicalHost), for platforms without OkHttp. It follows OkHttp's code step for step so the
 * two can be compared; WebUrlParityTest runs both over fixed and random inputs.
 *
 * The differences are in international names. A host with non-ASCII characters (after
 * percent-decoding) is refused here; OkHttp converts it (IDNA mapping and Punycode), which this does
 * not reproduce. And an `xn--` label is taken as written, where OkHttp decodes it to check it. The
 * apps only parse server addresses people type, where neither comes up.
 */

internal fun portableWebUrlOrNull(input: String): WebUrl? = try {
    PortableHttpUrl.Builder().parse(null, input).build()
} catch (_: IllegalArgumentException) {
    null
}

private const val USERNAME_ENCODE_SET = " \"':;<=>@[]^`{}|/\\?#"
private const val PASSWORD_ENCODE_SET = " \"':;<=>@[]^`{}|/\\?#"
private const val PATH_SEGMENT_ENCODE_SET = " \"<>^`{}|/\\?#"
private const val QUERY_ENCODE_SET = " \"'<>#"
private const val FRAGMENT_ENCODE_SET = ""
private const val HEX_DIGITS = "0123456789ABCDEF"

private fun defaultPort(scheme: String): Int = when (scheme) {
    "http" -> 80
    "https" -> 443
    else -> -1
}

/** `String.codePointAt`: a surrogate pair anywhere in the string counts as one code point. */
private fun String.codePointAt(index: Int): Int {
    val c = this[index]
    if (c.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
        return 0x10000 + ((c.code - 0xd800) shl 10) + (this[index + 1].code - 0xdc00)
    }
    return c.code
}

private fun charCount(codePoint: Int) = if (codePoint >= 0x10000) 2 else 1

/** okio's `writeUtf8CodePoint`: a lone surrogate is written as `?`. */
private fun ByteArrayBuilder.addUtf8CodePoint(cp: Int) {
    when {
        cp < 0x80 -> add(cp)
        cp < 0x800 -> {
            add(0xc0 or (cp shr 6))
            add(0x80 or (cp and 0x3f))
        }
        cp in 0xd800..0xdfff -> add('?'.code)
        cp < 0x10000 -> {
            add(0xe0 or (cp shr 12))
            add(0x80 or ((cp shr 6) and 0x3f))
            add(0x80 or (cp and 0x3f))
        }
        else -> {
            add(0xf0 or (cp shr 18))
            add(0x80 or ((cp shr 12) and 0x3f))
            add(0x80 or ((cp shr 6) and 0x3f))
            add(0x80 or (cp and 0x3f))
        }
    }
}

private fun ByteArrayBuilder.addUtf8(text: String, start: Int, end: Int) {
    var i = start
    while (i < end) {
        val cp = text.codePointAt(i)
        addUtf8CodePoint(cp)
        i += charCount(cp)
    }
}

private fun String.isPercentEncoded(pos: Int, limit: Int): Boolean =
    pos + 2 < limit && this[pos] == '%' && this[pos + 1].parseHexDigit() != -1 && this[pos + 2].parseHexDigit() != -1

private fun Char.parseHexDigit(): Int = when (this) {
    in '0'..'9' -> this - '0'
    in 'a'..'f' -> this - 'a' + 10
    in 'A'..'F' -> this - 'A' + 10
    else -> -1
}

private fun String.canonicalize(
    pos: Int = 0,
    limit: Int = length,
    encodeSet: String,
    alreadyEncoded: Boolean = false,
    strict: Boolean = false,
    plusIsSpace: Boolean = false,
    unicodeAllowed: Boolean = false
): String {
    var i = pos
    while (i < limit) {
        val codePoint = codePointAt(i)
        if (codePoint < 0x20 ||
            codePoint == 0x7f ||
            codePoint >= 0x80 && !unicodeAllowed ||
            codePoint.toChar() in encodeSet ||
            codePoint == '%'.code && (!alreadyEncoded || strict && !isPercentEncoded(i, limit)) ||
            codePoint == '+'.code && plusIsSpace
        ) {
            val out = ByteArrayBuilder(limit - pos + 16)
            out.addUtf8(this, pos, i)
            out.writeCanonicalized(this, i, limit, encodeSet, alreadyEncoded, strict, plusIsSpace, unicodeAllowed)
            return out.toByteArray().decodeToString()
        }
        i += charCount(codePoint)
    }
    return substring(pos, limit)
}

private fun ByteArrayBuilder.writeCanonicalized(
    input: String,
    pos: Int,
    limit: Int,
    encodeSet: String,
    alreadyEncoded: Boolean,
    strict: Boolean,
    plusIsSpace: Boolean,
    unicodeAllowed: Boolean
) {
    var i = pos
    while (i < limit) {
        val codePoint = input.codePointAt(i)
        if (alreadyEncoded && (codePoint == '\t'.code || codePoint == '\n'.code || codePoint == '\u000c'.code || codePoint == '\r'.code)) {
            // Skipped.
        } else if (codePoint == '+'.code && plusIsSpace) {
            addUtf8(if (alreadyEncoded) "+" else "%2B", 0, if (alreadyEncoded) 1 else 3)
        } else if (codePoint < 0x20 ||
            codePoint == 0x7f ||
            codePoint >= 0x80 && !unicodeAllowed ||
            codePoint.toChar() in encodeSet ||
            codePoint == '%'.code && (!alreadyEncoded || strict && !input.isPercentEncoded(i, limit))
        ) {
            val encoded = ByteArrayBuilder(4).also { it.addUtf8CodePoint(codePoint) }.toByteArray()
            for (byte in encoded) {
                val b = byte.toInt() and 0xff
                add('%'.code)
                add(HEX_DIGITS[b shr 4 and 0xf].code)
                add(HEX_DIGITS[b and 0xf].code)
            }
        } else {
            addUtf8CodePoint(codePoint)
        }
        i += charCount(codePoint)
    }
}

private fun String.percentDecode(pos: Int = 0, limit: Int = length, plusIsSpace: Boolean = false): String {
    for (i in pos until limit) {
        val c = this[i]
        if (c == '%' || c == '+' && plusIsSpace) {
            val out = ByteArrayBuilder(limit - pos)
            out.addUtf8(this, pos, i)
            var j = i
            while (j < limit) {
                val codePoint = codePointAt(j)
                if (codePoint == '%'.code && j + 2 < limit) {
                    val d1 = this[j + 1].parseHexDigit()
                    val d2 = this[j + 2].parseHexDigit()
                    if (d1 != -1 && d2 != -1) {
                        out.add((d1 shl 4) + d2)
                        j += 3
                        continue
                    }
                } else if (codePoint == '+'.code && plusIsSpace) {
                    out.add(' '.code)
                    j++
                    continue
                }
                out.addUtf8CodePoint(codePoint)
                j += charCount(codePoint)
            }
            return out.toByteArray().decodeToString()
        }
    }
    return substring(pos, limit)
}

private fun String.delimiterOffset(delimiters: String, start: Int, end: Int): Int {
    for (i in start until end) if (this[i] in delimiters) return i
    return end
}

private fun String.delimiterOffset(delimiter: Char, start: Int, end: Int): Int {
    for (i in start until end) if (this[i] == delimiter) return i
    return end
}

private fun Char.isAsciiWhitespace() = this == '\t' || this == '\n' || this == '\u000C' || this == '\r' || this == ' '

private class PortableHttpUrl(
    override val scheme: String,
    private val encodedUsername: String,
    private val encodedPassword: String,
    override val host: String,
    override val port: Int,
    override val encodedPathSegments: List<String>,
    private val encodedQuery: String?,
    private val encodedFragment: String?,
    private val url: String
) : WebUrl {
    override val username: String get() = encodedUsername.percentDecode()
    override val password: String get() = encodedPassword.percentDecode()
    override val encodedPath: String get() = encodedPathSegments.joinToString("") { "/$it" }

    override fun resolve(link: String): WebUrl? = try {
        Builder().parse(this, link).build()
    } catch (_: IllegalArgumentException) {
        null
    }

    fun newBuilder(): Builder = Builder().also { result ->
        result.scheme = scheme
        result.encodedUsername = encodedUsername
        result.encodedPassword = encodedPassword
        result.host = host
        result.port = if (port != defaultPort(scheme)) port else -1
        result.encodedPathSegments.clear()
        result.encodedPathSegments.addAll(encodedPathSegments)
        result.encodedQuery = encodedQuery?.canonicalize(encodeSet = QUERY_ENCODE_SET, alreadyEncoded = true, plusIsSpace = true)
        result.encodedFragment = encodedFragment
    }

    override fun rebuild(encodedPath: String?, port: Int?, clearQuery: Boolean, clearFragment: Boolean): WebUrl {
        val builder = newBuilder()
        if (port != null) {
            require(port in 1..65535) { "unexpected port: $port" }
            builder.port = port
        }
        if (encodedPath != null) {
            require(encodedPath.startsWith("/")) { "unexpected encodedPath: $encodedPath" }
            builder.resolvePath(encodedPath, 0, encodedPath.length)
        }
        if (clearQuery) builder.encodedQuery = null
        if (clearFragment) builder.encodedFragment = null
        return builder.build()
    }

    override fun toString(): String = url

    class Builder {
        var scheme: String? = null
        var encodedUsername = ""
        var encodedPassword = ""
        var host: String? = null
        var port = -1
        val encodedPathSegments = mutableListOf("")

        /** Kept as the canonical string: OkHttp's name/value list prints back to exactly this. */
        var encodedQuery: String? = null
        var encodedFragment: String? = null

        private fun effectivePort(): Int = if (port != -1) port else defaultPort(scheme!!)

        fun build(): PortableHttpUrl = PortableHttpUrl(
            scheme = scheme ?: throw IllegalStateException("scheme == null"),
            encodedUsername = encodedUsername,
            encodedPassword = encodedPassword,
            host = host ?: throw IllegalStateException("host == null"),
            port = effectivePort(),
            encodedPathSegments = encodedPathSegments.toList(),
            encodedQuery = encodedQuery,
            encodedFragment = encodedFragment,
            url = toString()
        )

        override fun toString(): String = buildString {
            if (scheme != null) {
                append(scheme)
                append("://")
            } else {
                append("//")
            }
            if (encodedUsername.isNotEmpty() || encodedPassword.isNotEmpty()) {
                append(encodedUsername)
                if (encodedPassword.isNotEmpty()) {
                    append(':')
                    append(encodedPassword)
                }
                append('@')
            }
            host?.let { h ->
                if (':' in h) {
                    append('[')
                    append(h)
                    append(']')
                } else {
                    append(h)
                }
            }
            if (port != -1 || scheme != null) {
                val effectivePort = effectivePort()
                if (scheme == null || effectivePort != defaultPort(scheme!!)) {
                    append(':')
                    append(effectivePort)
                }
            }
            for (segment in encodedPathSegments) {
                append('/')
                append(segment)
            }
            encodedQuery?.let {
                append('?')
                append(it)
            }
            encodedFragment?.let {
                append('#')
                append(it)
            }
        }

        fun parse(base: PortableHttpUrl?, input: String): Builder {
            var pos = 0
            while (pos < input.length && input[pos].isAsciiWhitespace()) pos++
            var limit = input.length
            while (limit > pos && input[limit - 1].isAsciiWhitespace()) limit--

            val schemeDelimiterOffset = schemeDelimiterOffset(input, pos, limit)
            if (schemeDelimiterOffset != -1) {
                when {
                    input.startsWith("https:", ignoreCase = true, startIndex = pos) -> {
                        scheme = "https"
                        pos += "https:".length
                    }
                    input.startsWith("http:", ignoreCase = true, startIndex = pos) -> {
                        scheme = "http"
                        pos += "http:".length
                    }
                    else -> throw IllegalArgumentException("Expected URL scheme 'http' or 'https'")
                }
            } else if (base != null) {
                scheme = base.scheme
            } else {
                throw IllegalArgumentException("Expected URL scheme 'http' or 'https' but no scheme was found")
            }

            var hasUsername = false
            var hasPassword = false
            val slashCount = slashCount(input, pos, limit)
            if (slashCount >= 2 || base == null || base.scheme != scheme) {
                pos += slashCount
                authority@ while (true) {
                    val componentDelimiterOffset = input.delimiterOffset("@/\\?#", pos, limit)
                    val c = if (componentDelimiterOffset != limit) input[componentDelimiterOffset].code else -1
                    when (c) {
                        '@'.code -> {
                            if (!hasPassword) {
                                val passwordColonOffset = input.delimiterOffset(':', pos, componentDelimiterOffset)
                                val canonicalUsername = input.canonicalize(pos, passwordColonOffset, USERNAME_ENCODE_SET, alreadyEncoded = true)
                                encodedUsername = if (hasUsername) "$encodedUsername%40$canonicalUsername" else canonicalUsername
                                if (passwordColonOffset != componentDelimiterOffset) {
                                    hasPassword = true
                                    encodedPassword = input.canonicalize(passwordColonOffset + 1, componentDelimiterOffset, PASSWORD_ENCODE_SET, alreadyEncoded = true)
                                }
                                hasUsername = true
                            } else {
                                encodedPassword = encodedPassword + "%40" +
                                    input.canonicalize(pos, componentDelimiterOffset, PASSWORD_ENCODE_SET, alreadyEncoded = true)
                            }
                            pos = componentDelimiterOffset + 1
                        }
                        -1, '/'.code, '\\'.code, '?'.code, '#'.code -> {
                            val portColonOffset = portColonOffset(input, pos, componentDelimiterOffset)
                            if (portColonOffset + 1 < componentDelimiterOffset) {
                                host = input.percentDecode(pos, portColonOffset).toCanonicalHost()
                                port = parsePort(input, portColonOffset + 1, componentDelimiterOffset)
                                require(port != -1) { "Invalid URL port" }
                            } else {
                                host = input.percentDecode(pos, portColonOffset).toCanonicalHost()
                                port = defaultPort(scheme!!)
                            }
                            require(host != null) { "Invalid URL host" }
                            pos = componentDelimiterOffset
                            break@authority
                        }
                    }
                }
            } else {
                encodedUsername = base.encodedUsername
                encodedPassword = base.encodedPassword
                host = base.host
                port = base.port
                encodedPathSegments.clear()
                encodedPathSegments.addAll(base.encodedPathSegments)
                if (pos == limit || input[pos] == '#') {
                    encodedQuery = base.encodedQuery?.canonicalize(encodeSet = QUERY_ENCODE_SET, alreadyEncoded = true, plusIsSpace = true)
                }
            }

            val pathDelimiterOffset = input.delimiterOffset("?#", pos, limit)
            resolvePath(input, pos, pathDelimiterOffset)
            pos = pathDelimiterOffset

            if (pos < limit && input[pos] == '?') {
                val queryDelimiterOffset = input.delimiterOffset('#', pos, limit)
                encodedQuery = input.canonicalize(pos + 1, queryDelimiterOffset, QUERY_ENCODE_SET, alreadyEncoded = true, plusIsSpace = true)
                pos = queryDelimiterOffset
            }

            if (pos < limit && input[pos] == '#') {
                encodedFragment = input.canonicalize(pos + 1, limit, FRAGMENT_ENCODE_SET, alreadyEncoded = true, unicodeAllowed = true)
            }
            return this
        }

        fun resolvePath(input: String, startPos: Int, limit: Int) {
            var pos = startPos
            if (pos == limit) return
            val c = input[pos]
            if (c == '/' || c == '\\') {
                encodedPathSegments.clear()
                encodedPathSegments.add("")
                pos++
            } else {
                encodedPathSegments[encodedPathSegments.size - 1] = ""
            }
            var i = pos
            while (i < limit) {
                val pathSegmentDelimiterOffset = input.delimiterOffset("/\\", i, limit)
                val segmentHasTrailingSlash = pathSegmentDelimiterOffset < limit
                push(input, i, pathSegmentDelimiterOffset, segmentHasTrailingSlash)
                i = pathSegmentDelimiterOffset
                if (segmentHasTrailingSlash) i++
            }
        }

        private fun push(input: String, pos: Int, limit: Int, addTrailingSlash: Boolean) {
            val segment = input.canonicalize(pos, limit, PATH_SEGMENT_ENCODE_SET, alreadyEncoded = true)
            if (segment == "." || segment.equals("%2e", ignoreCase = true)) return
            if (segment == ".." || segment.equals("%2e.", ignoreCase = true) ||
                segment.equals(".%2e", ignoreCase = true) || segment.equals("%2e%2e", ignoreCase = true)
            ) {
                pop()
                return
            }
            if (encodedPathSegments[encodedPathSegments.size - 1].isEmpty()) {
                encodedPathSegments[encodedPathSegments.size - 1] = segment
            } else {
                encodedPathSegments.add(segment)
            }
            if (addTrailingSlash) encodedPathSegments.add("")
        }

        private fun pop() {
            val removed = encodedPathSegments.removeAt(encodedPathSegments.size - 1)
            if (removed.isEmpty() && encodedPathSegments.isNotEmpty()) {
                encodedPathSegments[encodedPathSegments.size - 1] = ""
            } else {
                encodedPathSegments.add("")
            }
        }

        private fun schemeDelimiterOffset(input: String, pos: Int, limit: Int): Int {
            if (limit - pos < 2) return -1
            val c0 = input[pos]
            if ((c0 < 'a' || c0 > 'z') && (c0 < 'A' || c0 > 'Z')) return -1
            for (i in pos + 1 until limit) {
                when (input[i]) {
                    in 'a'..'z', in 'A'..'Z', in '0'..'9', '+', '-', '.' -> continue
                    ':' -> return i
                    else -> return -1
                }
            }
            return -1
        }

        private fun slashCount(input: String, pos: Int, limit: Int): Int {
            var count = 0
            for (i in pos until limit) {
                val c = input[i]
                if (c == '\\' || c == '/') count++ else break
            }
            return count
        }

        private fun portColonOffset(input: String, pos: Int, limit: Int): Int {
            var i = pos
            while (i < limit) {
                when (input[i]) {
                    '[' -> while (++i < limit) {
                        if (input[i] == ']') break
                    }
                    ':' -> return i
                }
                i++
            }
            return limit
        }

        private fun parsePort(input: String, pos: Int, limit: Int): Int {
            val portString = input.canonicalize(pos, limit, "")
            val i = portString.toIntOrNull() ?: return -1
            return if (i in 1..65535) i else -1
        }
    }
}

/** OkHttp's `toCanonicalHost`, refusing non-ASCII names (see the file comment). */
private fun String.toCanonicalHost(): String? {
    val host = this
    if (":" in host) {
        val address = (
            if (host.startsWith("[") && host.endsWith("]")) decodeIpv6(host, 1, host.length - 1)
            else decodeIpv6(host, 0, host.length)
            ) ?: return null
        return if (isIpv4Mapped(address)) {
            (12 until 16).joinToString(".") { (address[it].toInt() and 0xff).toString() }
        } else {
            inet6AddressToAscii(address)
        }
    }
    val result = idnToAsciiForAsciiInput(host)?.lowercase() ?: return null
    if (result.isEmpty()) return null
    return if (result.containsInvalidHostnameAsciiCodes()) null else result
}

/**
 * OkHttp's reading of an all-ASCII [host]: the labels as they are, refusing an empty one (except
 * after a final dot), one over 63 characters, or a name over 253. Null for non-ASCII input.
 */
private fun idnToAsciiForAsciiInput(host: String): String? {
    if (host.any { it.code > 0x7f }) return null
    if (host.length > 253) return null
    val out = StringBuilder()
    var p = 0
    while (p < host.length) {
        var q = host.indexOf('.', p)
        if (q < 0) q = host.length
        val label = host.substring(p, q)
        if (label.isEmpty() || label.length > 63) return null
        out.append(label)
        if (q != host.length) out.append('.')
        p = q + 1
    }
    return out.toString()
}

private fun String.containsInvalidHostnameAsciiCodes(): Boolean {
    for (c in this) {
        if (c <= '\u001f' || c >= '\u007f') return true
        if (" #%/:?@[\\]".indexOf(c) != -1) return true
    }
    return false
}

/** `InetAddress.getByAddress` gives an IPv4 address for `::ffff:a.b.c.d`. */
private fun isIpv4Mapped(address: ByteArray): Boolean =
    (0 until 10).all { address[it].toInt() == 0 } && address[10] == 0xff.toByte() && address[11] == 0xff.toByte()

private fun decodeIpv6(input: String, pos: Int, limit: Int): ByteArray? {
    val address = ByteArray(16)
    var b = 0
    var compress = -1
    var groupOffset = -1
    var i = pos
    while (i < limit) {
        if (b == address.size) return null
        if (i + 2 <= limit && input.startsWith("::", startIndex = i)) {
            if (compress != -1) return null
            i += 2
            b += 2
            compress = b
            if (i == limit) break
        } else if (b != 0) {
            if (input.startsWith(":", startIndex = i)) {
                i++
            } else if (input.startsWith(".", startIndex = i)) {
                if (!decodeIpv4Suffix(input, groupOffset, limit, address, b - 2)) return null
                b += 2
                break
            } else {
                return null
            }
        }
        var value = 0
        groupOffset = i
        while (i < limit) {
            val hexDigit = input[i].parseHexDigit()
            if (hexDigit == -1) break
            value = (value shl 4) + hexDigit
            i++
        }
        val groupLength = i - groupOffset
        if (groupLength == 0 || groupLength > 4) return null
        address[b++] = (value ushr 8 and 0xff).toByte()
        address[b++] = (value and 0xff).toByte()
    }
    if (b != address.size) {
        if (compress == -1) return null
        address.copyInto(address, address.size - (b - compress), compress, b)
        address.fill(0.toByte(), compress, compress + (address.size - b))
    }
    return address
}

private fun decodeIpv4Suffix(input: String, pos: Int, limit: Int, address: ByteArray, addressOffset: Int): Boolean {
    var b = addressOffset
    var i = pos
    while (i < limit) {
        if (b == address.size) return false
        if (b != addressOffset) {
            if (input[i] != '.') return false
            i++
        }
        var value = 0
        val groupOffset = i
        while (i < limit) {
            val c = input[i]
            if (c < '0' || c > '9') break
            if (value == 0 && groupOffset != i) return false
            value = value * 10 + (c - '0')
            if (value > 255) return false
            i++
        }
        if (i - groupOffset == 0) return false
        address[b++] = value.toByte()
    }
    return b == addressOffset + 4
}

private fun inet6AddressToAscii(address: ByteArray): String {
    var longestRunOffset = -1
    var longestRunLength = 0
    run {
        var i = 0
        while (i < address.size) {
            val currentRunOffset = i
            while (i < 16 && address[i].toInt() == 0 && address[i + 1].toInt() == 0) i += 2
            val currentRunLength = i - currentRunOffset
            if (currentRunLength > longestRunLength && currentRunLength >= 4) {
                longestRunOffset = currentRunOffset
                longestRunLength = currentRunLength
            }
            i += 2
        }
    }
    val result = StringBuilder()
    var i = 0
    while (i < address.size) {
        if (i == longestRunOffset) {
            result.append(':')
            i += longestRunLength
            if (i == 16) result.append(':')
        } else {
            if (i > 0) result.append(':')
            val group = (address[i].toInt() and 0xff shl 8) or (address[i + 1].toInt() and 0xff)
            result.append(group.toString(16))
            i += 2
        }
    }
    return result.toString()
}
