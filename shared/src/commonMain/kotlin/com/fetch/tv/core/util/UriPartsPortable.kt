package com.fetch.tv.core.util

/*
 * java.net.URI's parser (RFC 2396 with the JDK's deviations: IPv6 literals, an empty authority
 * before a path, and a registry-based authority when a server-based one doesn't parse), reduced
 * to the parts UriParts holds. The structure follows the JDK's URI.Parser method for method so
 * the two can be compared; UriPartsParityTest runs both over fixed and random inputs.
 */

internal fun portableParseUri(text: String): UriParts? = try {
    UriParser(text).parse()
} catch (_: UriSyntaxError) {
    null
}

private class UriSyntaxError : Exception()

// Character classes, as sets of ASCII characters. The JDK's L_*/H_* masks.
private class CharClass(chars: String, val escaped: Boolean = false) {
    private val bits = BooleanArray(128).also { table -> chars.forEach { table[it.code] = true } }
    operator fun contains(c: Char): Boolean = c.code < 128 && bits[c.code]
    operator fun plus(other: CharClass) = CharClass(chars() + other.chars(), escaped || other.escaped)
    fun chars(): String = (0 until 128).filter { bits[it] }.map { it.toChar() }.joinToString("")
}

private val DIGIT = CharClass("0123456789")
private val UP_ALPHA = CharClass("ABCDEFGHIJKLMNOPQRSTUVWXYZ")
private val LOW_ALPHA = CharClass("abcdefghijklmnopqrstuvwxyz")
private val ALPHA = UP_ALPHA + LOW_ALPHA
private val ALPHANUM = DIGIT + ALPHA
private val HEX = DIGIT + CharClass("ABCDEFabcdef")
private val MARK = CharClass("-_.!~*'()")
private val UNRESERVED = ALPHANUM + MARK
private val RESERVED = CharClass(";/?:@&=+$,[]")
private val ESCAPED = CharClass("", escaped = true)
private val URIC = RESERVED + UNRESERVED + ESCAPED
private val PCHAR = UNRESERVED + ESCAPED + CharClass(":@&=+$,")
private val PATH = PCHAR + CharClass(";/")
private val DASH = CharClass("-")
private val DOT = CharClass(".")
private val USERINFO = UNRESERVED + ESCAPED + CharClass(";:&=+$,")
private val REG_NAME = UNRESERVED + ESCAPED + CharClass("$,;:@&=+")
private val SERVER = USERINFO + ALPHANUM + DASH + CharClass(".:@[]")
private val SERVER_PERCENT = SERVER + CharClass("%")
private val SCHEME = ALPHA + DIGIT + CharClass("+-.")
private val SCOPE_ID = ALPHANUM + CharClass("_.")

private class UriParser(private val input: String) {
    private var scheme: String? = null
    private var host: String? = null
    private var path: String? = null
    private var query: String? = null
    private var ipv6ByteCount = 0

    private fun fail(): Nothing = throw UriSyntaxError()

    private fun at(start: Int, end: Int, c: Char) = start < end && input[start] == c
    private fun at(start: Int, end: Int, s: String): Boolean {
        var p = start
        val sn = s.length
        if (sn > end - p) return false
        var i = 0
        while (i < sn) {
            if (input[p++] != s[i]) break
            i++
        }
        return i == sn
    }

    /** Index of the first char in [stop] (or [end]); -1 if a char in [err] comes first. */
    private fun scan(start: Int, end: Int, err: String, stop: String): Int {
        var p = start
        while (p < end) {
            val c = input[p]
            if (err.indexOf(c) >= 0) return -1
            if (stop.indexOf(c) >= 0) break
            p++
        }
        return p
    }

    private fun scan(start: Int, end: Int, stop: String) = scan(start, end, "", stop)

    private fun scan(start: Int, end: Int, c: Char): Int = if (start < end && input[start] == c) start + 1 else start

    private fun scanEscape(start: Int, n: Int, first: Char): Int {
        if (first == '%') {
            if (start + 3 <= n && input[start + 1] in HEX && input[start + 2] in HEX) return start + 3
            fail()
        } else if (first.code > 128 && !first.isJavaSpaceChar() && !first.isISOControl()) {
            return start + 1
        }
        return start
    }

    private fun scan(start: Int, n: Int, cls: CharClass): Int {
        var p = start
        while (p < n) {
            val c = input[p]
            if (c in cls) {
                p++
                continue
            }
            if (cls.escaped) {
                val q = scanEscape(p, n, c)
                if (q > p) {
                    p = q
                    continue
                }
            }
            break
        }
        return p
    }

    private fun checkChars(start: Int, end: Int, cls: CharClass) {
        if (scan(start, end, cls) < end) fail()
    }

    private fun checkChar(p: Int, cls: CharClass) = checkChars(p, p + 1, cls)

    fun parse(): UriParts {
        val n = input.length
        var p = scan(0, n, "/?#", ":")
        if (p >= 0 && at(p, n, ':')) {
            if (p == 0) fail()
            checkChar(0, ALPHA)
            checkChars(1, p, SCHEME)
            scheme = input.substring(0, p)
            p++
            if (at(p, n, '/')) {
                p = parseHierarchical(p, n)
            } else {
                val q = scan(p, n, "#")
                if (q <= p) fail()
                checkChars(p, q, URIC)
                p = q
            }
        } else {
            p = parseHierarchical(0, n)
        }
        if (at(p, n, '#')) {
            checkChars(p + 1, n, URIC)
            p = n
        }
        if (p < n) fail()
        return UriParts(scheme, host, path, query)
    }

    private fun parseHierarchical(start: Int, n: Int): Int {
        var p = start
        if (at(p, n, '/') && at(p + 1, n, '/')) {
            p += 2
            val q = scan(p, n, "/?#")
            if (q > p) {
                p = parseAuthority(p, q)
            } else if (q >= n) {
                fail()
            }
        }
        var q = scan(p, n, "?#")
        checkChars(p, q, PATH)
        path = input.substring(p, q)
        p = q
        if (at(p, n, '?')) {
            p++
            q = scan(p, n, "#")
            checkChars(p, q, URIC)
            query = input.substring(p, q)
            p = q
        }
        return p
    }

    private fun parseAuthority(start: Int, n: Int): Int {
        val p = start
        var q = p
        var failure: UriSyntaxError? = null
        val serverChars = if (scan(p, n, "]") > p) {
            scan(p, n, SERVER_PERCENT) == n
        } else {
            scan(p, n, SERVER) == n
        }
        val regChars = scan(p, n, REG_NAME) == n
        if (regChars && !serverChars) return n
        if (serverChars) {
            try {
                q = parseServer(p, n)
                if (q < n) fail()
            } catch (x: UriSyntaxError) {
                host = null
                failure = x
                q = p
            }
        }
        if (q < n) {
            if (regChars) {
                // A registry-based authority: no host.
            } else if (failure != null) {
                throw failure
            } else {
                fail()
            }
        }
        return n
    }

    private fun parseServer(start: Int, n: Int): Int {
        var p = start
        var q = scan(p, n, "/?#", "@")
        if (q >= p && at(q, n, '@')) {
            checkChars(p, q, USERINFO)
            p = q + 1
        }
        if (at(p, n, '[')) {
            p++
            q = scan(p, n, "/?#", "]")
            if (q > p && at(q, n, ']')) {
                val r = scan(p, q, "%")
                if (r > p) {
                    parseIpv6Reference(p, r)
                    if (r + 1 == q) fail()
                    checkChars(r + 1, q, SCOPE_ID)
                } else {
                    parseIpv6Reference(p, q)
                }
                host = input.substring(p - 1, q + 1)
                p = q + 1
            } else {
                fail()
            }
        } else {
            q = parseIpv4Address(p, n)
            if (q <= p) q = parseHostname(p, n)
            p = q
        }
        if (at(p, n, ':')) {
            p++
            q = scan(p, n, "", "/")
            if (q > p) {
                checkChars(p, q, DIGIT)
                input.substring(p, q).toIntOrNull() ?: fail()
                p = q
            }
        }
        if (p < n) fail()
        return p
    }

    private fun scanByte(start: Int, n: Int): Int {
        val q = scan(start, n, DIGIT)
        if (q <= start) return q
        val value = input.substring(start, q).toIntOrNull() ?: throw NumberFormatException()
        return if (value > 255) start else q
    }

    private fun scanIpv4Address(start: Int, n: Int, strict: Boolean): Int {
        var p = start
        var q: Int
        val m = scan(p, n, DIGIT + DOT)
        if (m <= p || (strict && m != n)) return -1
        while (true) {
            q = scanByte(p, m); if (q <= p) break; p = q
            q = scan(p, m, '.'); if (q <= p) break; p = q
            q = scanByte(p, m); if (q <= p) break; p = q
            q = scan(p, m, '.'); if (q <= p) break; p = q
            q = scanByte(p, m); if (q <= p) break; p = q
            q = scan(p, m, '.'); if (q <= p) break; p = q
            q = scanByte(p, m); if (q <= p) break; p = q
            if (q < m) break
            return q
        }
        fail()
    }

    private fun takeIpv4Address(start: Int, n: Int): Int {
        val p = try {
            scanIpv4Address(start, n, true)
        } catch (_: NumberFormatException) {
            fail()
        }
        if (p <= start) fail()
        return p
    }

    private fun parseIpv4Address(start: Int, n: Int): Int {
        var p = try {
            scanIpv4Address(start, n, false)
        } catch (_: UriSyntaxError) {
            return -1
        } catch (_: NumberFormatException) {
            -1
        }
        if (p > start && p < n && input[p] != ':') p = -1
        if (p > start) host = input.substring(start, p)
        return p
    }

    private fun parseHostname(start: Int, n: Int): Int {
        var p = start
        var q: Int
        var l = -1
        do {
            q = scan(p, n, ALPHANUM)
            if (q <= p) break
            l = p
            p = q
            q = scan(p, n, ALPHANUM + DASH)
            if (q > p) {
                if (input[q - 1] == '-') fail()
                p = q
            }
            q = scan(p, n, '.')
            if (q <= p) break
            p = q
        } while (p < n)
        if (p < n && !at(p, n, ':')) fail()
        if (l < 0) fail()
        if (l > start && input[l] !in ALPHA) fail()
        host = input.substring(start, p)
        return p
    }

    private fun parseIpv6Reference(start: Int, n: Int): Int {
        var p = start
        var compressedZeros = false
        val q = scanHexSeq(p, n)
        if (q > p) {
            p = q
            if (at(p, n, "::")) {
                compressedZeros = true
                p = scanHexPost(p + 2, n)
            } else if (at(p, n, ':')) {
                p = takeIpv4Address(p + 1, n)
                ipv6ByteCount += 4
            }
        } else if (at(p, n, "::")) {
            compressedZeros = true
            p = scanHexPost(p + 2, n)
        }
        if (p < n) fail()
        if (ipv6ByteCount > 16) fail()
        if (!compressedZeros && ipv6ByteCount < 16) fail()
        if (compressedZeros && ipv6ByteCount == 16) fail()
        return p
    }

    private fun scanHexPost(start: Int, n: Int): Int {
        var p = start
        if (p == n) return p
        val q = scanHexSeq(p, n)
        if (q > p) {
            p = q
            if (at(p, n, ':')) {
                p++
                p = takeIpv4Address(p, n)
                ipv6ByteCount += 4
            }
        } else {
            p = takeIpv4Address(p, n)
            ipv6ByteCount += 4
        }
        return p
    }

    private fun scanHexSeq(start: Int, n: Int): Int {
        var p = start
        var q = scan(p, n, HEX)
        if (q <= p) return -1
        if (at(q, n, '.')) return -1
        if (q > p + 4) fail()
        ipv6ByteCount += 2
        p = q
        while (p < n) {
            if (!at(p, n, ':')) break
            if (at(p + 1, n, ':')) break
            p++
            q = scan(p, n, HEX)
            if (q <= p) fail()
            if (at(q, n, '.')) {
                p--
                break
            }
            if (q > p + 4) fail()
            ipv6ByteCount += 2
            p = q
        }
        return p
    }
}

/** `Character.isSpaceChar`: the Unicode space, line and paragraph separators. */
private fun Char.isJavaSpaceChar(): Boolean =
    category == CharCategory.SPACE_SEPARATOR || category == CharCategory.LINE_SEPARATOR ||
        category == CharCategory.PARAGRAPH_SEPARATOR
