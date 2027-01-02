package com.fetch.tv.core.util

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The portable HttpUrl parser (WebUrlPortable.kt, used on tvOS) against OkHttp's. The allowed
 * differences are in international names: a host with non-ASCII characters, which OkHttp converts
 * to Punycode and the portable parser refuses, and an `xn--` label that isn't valid Punycode,
 * which OkHttp refuses or rewrites and the portable parser takes as written.
 */
class WebUrlParityTest {

    private val fixed = listOf(
        "http://example.com", "HTTPS://EXAMPLE.COM:443/A/B?C=D#E", "http://example.com:80/", "https://example.com:80/",
        "http://192.168.1.25:7000", "http://192.168.1.25:7000/api/", "https://fetch.example.com/api",
        "http://user:pass@host/", "http://user@host/", "http://:pass@host/", "http://a@b@host/", "http://a:b:c@host/",
        "http://host:0/", "http://host:65535/", "http://host:65536/", "http://host:+80/", "http://host:/", "http://host:8 0/",
        "http://[::1]/", "http://[::1]:8096", "http://[::ffff:192.168.0.1]/", "http://[1:2:3:4:5:6:7:8]/", "http://[1::8]/",
        "http://[0:0:0:0:0:0:0:1]/", "http://[1:0:0:2:0:0:0:3]/", "http://[::1.2.3.4]/", "http://[1::01.2.3.4]/",
        "http://[1:2:3:4:5:6:7:8:9]/", "http://[::1::]/", "http://[g::]/", "http://::1/", "http://[::1]x/",
        "http://host/a/./b/../c", "http://host/a/%2e/b/%2E%2e/c", "http://host/a b/c\"d", "http://host/é?é#é",
        "http://host/a\\b", "http:\\\\host\\path", "http:/host/path", "http:host/path", "http://host?a+b=c d&e#f g",
        " \t http://host/ \n", "http://ho st/", "http://ho%20st/", "http://HoSt.CoM./", "http://./", "http://a..b/",
        "http://.a/", "http://" + "a".repeat(63) + ".com/", "http://" + "a".repeat(64) + ".com/", "http://ex_ample.com/",
        "http://" + "a.".repeat(126) + "a/", "http://" + "a.".repeat(126) + "aa/", "http://" + "a.".repeat(127) + "/",
        "http://host%2F/", "http://host%3A80/", "http://%41host/", "ftp://host/", "host", "http://", "http:///", "",
        "http://host/%zz/%4", "http://host/😀", "http://host/\uD83D", "http://host/#\uD83D", "http://host/#a\tb\uD83D",
        "http://bücher.de/", "http://b%C3%BCcher.de/", "http://xn--bcher-kva.de/", "http://host/a?b=%zz&c", "http://host?#"
    )

    private val tokens = listOf(
        "http://", "https://", "HTTP:", "http:", "//", "/", "\\", "?", "#", "@", ":", "[", "]", "::", "%", "%2e", "%2E",
        "%41", "%20", "%zz", ".", "..", "+", "&", "=", " ", "\t", "\n", "1", "255", "65535", "65536", "0", "ffff", "1.2.3.4",
        "a", "Z", "-", "_", "~", "\"", "<", "^", "{", "|", "'", "`", "é", "\u0000", "\u007f", "😀", "\uD83D",
        "example.com", "Host.Example.", "7000", "api", "web", "user", "pw"
    )

    @Test
    fun `parses and prints like OkHttp on fixed inputs`() {
        for (input in fixed) assertSame(input)
    }

    @Test
    fun `parses and prints like OkHttp on random inputs`() {
        val random = Random(7)
        var parsed = 0
        repeat(150_000) { if (assertSame(random.stitch(tokens, 10)) != null) parsed++ }
        repeat(150_000) { if (assertSame(listOf("http://", "https://")[random.nextInt(2)] + random.stitch(tokens, 8)) != null) parsed++ }
        // The inputs must reach the parser's interesting paths, not all fail the same way.
        assertTrue("parsed $parsed", parsed > 30_000)
    }

    @Test
    fun `resolves links like OkHttp`() {
        val random = Random(8)
        val bases = listOf("http://host/a/b/c?q#f", "https://u:p@host:8443/", "http://[::1]/x/", "http://host")
        val links = listOf("", "/", "x", "../y", "../../../../z", "?q2", "#f2", "//other/p", "https:p", "http:p", "/a/./b/../c", "%2e%2e/w", ".")
        for (base in bases) for (link in links) assertResolveSame(base, link)
        repeat(100_000) { assertResolveSame(bases[random.nextInt(bases.size)], random.stitch(tokens, 6)) }
    }

    @Test
    fun `rebuilds like OkHttp's builder`() {
        val random = Random(9)
        val paths = listOf(null, "/", "/api", "/a/b/", "/a b/%zz/../c", "nope", "/web/index.html", "/%2e/x")
        val ports = listOf(null, 1, 7000, 7002, 80, 443, 65535, 0, 65536)
        val inputs = fixed.filter { it.toWebUrlOrNull() != null && !it.hasNonAsciiHost() }
        repeat(20_000) {
            val input = inputs[random.nextInt(inputs.size)]
            val path = paths[random.nextInt(paths.size)]
            val port = ports[random.nextInt(ports.size)]
            val clearQuery = random.nextBoolean()
            val clearFragment = random.nextBoolean()
            assertSameOutcome(
                "${input.visible()} $path $port $clearQuery $clearFragment",
                { input.toWebUrlOrNull()!!.rebuild(path, port, clearQuery, clearFragment).describe() },
                { portableWebUrlOrNull(input)!!.rebuild(path, port, clearQuery, clearFragment).describe() }
            )
        }
    }

    private fun assertSame(input: String): WebUrl? {
        val expected = input.toWebUrlOrNull()
        val actual = portableWebUrlOrNull(input)
        if (expected != null && actual == null && input.hasNonAsciiHost()) return expected
        assertEquals(input.visible(), expected?.describe(), actual?.describe())
        return expected
    }

    private fun assertResolveSame(base: String, link: String) {
        val expected = base.toWebUrlOrNull()!!.resolve(link)
        val actual = portableWebUrlOrNull(base)!!.resolve(link)
        if (expected != null && actual == null && link.hasNonAsciiHost()) return
        assertEquals("${base.visible()} + ${link.visible()}", expected?.describe(), actual?.describe())
    }

    /** Could OkHttp have read a non-ASCII host here: a non-ASCII character, or a %XX escape of one. */
    private fun String.hasNonAsciiHost(): Boolean = any { it.code > 0x7f } || Regex("%[89a-fA-F][0-9a-fA-F]").containsMatchIn(this)

    private fun WebUrl.describe(): String =
        listOf(toString(), scheme, username, password, host, port, encodedPath, encodedPathSegments).joinToString(" | ")

    @Test
    fun `a non-ASCII host is only refused`() {
        assertNull(portableWebUrlOrNull("http://bücher.de/"))
        assertEquals("http://xn--bcher-kva.de/", "http://bücher.de/".toWebUrlOrNull().toString())
    }

    @Test
    fun `a punycode host is taken as written`() {
        for (host in listOf("xn--bcher-kva.de", "xn--p1ai", "a--b.de")) assertSame("http://$host/")
        // No name encodes to this, so OkHttp refuses it.
        assertNull("http://xn--zzzzzzzzz.de/".toWebUrlOrNull())
        assertEquals("http://xn--zzzzzzzzz.de/", portableWebUrlOrNull("http://xn--zzzzzzzzz.de/").toString())
    }
}
