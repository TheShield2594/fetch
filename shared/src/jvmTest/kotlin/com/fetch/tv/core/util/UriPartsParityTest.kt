package com.fetch.tv.core.util

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The portable URI parser (UriPartsPortable.kt, used on tvOS) against java.net.URI. */
class UriPartsParityTest {

    private val fixed = listOf(
        "", "fetch://meta?type=movie&id=tt0111161", "fetch://search?q=breaking%20bad", "fetch://movie/tt1",
        "fetch://tmdb/series/1396", "stremio://torrentio.strem.fun/manifest.json", "stremio://my_addon.example/x",
        "https://www.example.com/a/b?c=d#e", "http://user:pw@host:8080/p", "http://[::1]:80/", "http://[fe80::1%25eth0]/",
        "http://[fe80::1%eth0]/", "http://[::ffff:1.2.3.4]/", "http://[1:2:3:4:5:6:7:8]/", "http://[1:2:3:4:5:6:7:8:9]/",
        "http://[::]/", "http://[]/", "http://[::1/", "http://1.2.3.4/", "http://1.2.3.4.5/", "http://1.2.3/",
        "http://256.1.1.1/", "http://123/", "http://a-/", "http://-a/", "http://a.1b/", "http://a.b1/", "http://exa_mple.com/",
        "http://host:99999999999/", "http://host:/", "http://host:x/", "http://@host/", "http://ho st/", "http://hé.com/",
        "fetch://", "fetch:///x", "fetch:", ":x", "1abc:x", "a+b-c.d:x", "mailto:a@b", "fetch:meta", "a b",
        "http://example.com/%zz", "http://example.com/%4", "http://example.com/é", "http://example.com/ ",
        "http://example.com/ ", "http://example.com/\u0085", "#frag", "?q", "//host", "//host/p?q#f", "/path",
        "http://example.com/a#b#c", "http://example.com/a?b?c", "http://example.com/[x]", "fetch://meta?type=movie&id=%E2%82%AC"
    )

    private val tokens = listOf(
        "fetch", "http", "stremio", "https", ":", "//", "/", "?", "#", "@", "[", "]", "::", "%", "%2", "%41", "%zz", ".", "..",
        "1", "255", "256", "0", "ffff", "a", "Z", "-", "_", "~", "!", "*", "'", "(", ")", "&", "=", "+", "$", ",", ";", " ",
        "é", " ", "\u0085", "😀", "\uD83D", "\t", "\\", "|", "^", "`", "{", "\"", "<", "example.com",
        "localhost", "1.2.3.4", "fe80::1", "%25", "eth0", "8080", "meta", "q=x", "tt0111161"
    )

    @Test
    fun `parses like java net URI on fixed inputs`() {
        for (input in fixed) assertSame(input)
    }

    @Test
    fun `parses like java net URI on random inputs`() {
        val random = Random(42)
        var parsed = 0
        var withHost = 0
        repeat(300_000) {
            val uri = assertSame(random.stitch(tokens, 10))
            if (uri != null) parsed++
            if (uri?.host != null) withHost++
        }
        // Shaped like a URI, so the authority and IPv6 code paths get exercised.
        repeat(200_000) {
            val scheme = listOf("", "fetch:", "http:", "stremio:", "a1:", "1a:")[random.nextInt(6)]
            val authority = random.stitch(tokens, 6)
            val host = if (random.nextBoolean()) "[${random.stitch(listOf("1", "ff", ":", "::", ".", "255", "%", "x", "1.2.3.4"), 8)}]" else ""
            val uri = assertSame("$scheme//$authority$host${random.stitch(tokens, 5)}")
            if (uri?.host != null) withHost++
        }
        // Built part by part, so most have an authority and the host rules decide.
        val hostTokens = listOf("a", "b1", "x-y", "-", "_", ".", "1", "12", "255", "256", "0", "%41", "é", "~", "xn--p", "com")
        repeat(200_000) {
            val userInfo = if (random.nextInt(4) == 0) random.stitch(listOf("u", ":", "p", "%20", "@", ";", "é"), 3) + "@" else ""
            val port = if (random.nextInt(3) == 0) ":" + random.stitch(listOf("8", "0", "65535", "x", "99999999999"), 2) else ""
            val path = random.stitch(listOf("/", "a", "%zz", "%41", " ", "é"), 3)
            val query = if (random.nextBoolean()) "?" + random.stitch(listOf("q", "=", "&", "%", "[", "é"), 3) else ""
            val uri = assertSame("http://$userInfo${random.stitch(hostTokens, 6)}$port$path$query")
            if (uri?.host != null) withHost++
        }
        // The inputs must reach the parser's interesting paths, not all fail the same way.
        assertTrue("parsed $parsed", parsed > 30_000)
        assertTrue("with a host $withHost", withHost > 10_000)
    }

    private fun assertSame(input: String): UriParts? {
        val expected = parseUri(input)
        assertEquals(input.visible(), expected, portableParseUri(input))
        return expected
    }
}
