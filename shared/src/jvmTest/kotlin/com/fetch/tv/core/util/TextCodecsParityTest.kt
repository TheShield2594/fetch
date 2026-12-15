package com.fetch.tv.core.util

import java.util.Base64
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** The portable codecs in TextCodecsPortable.kt (used on tvOS) against the JDK's. */
class TextCodecsParityTest {

    private val random = Random(1215)

    @Test
    fun `base64 encoding matches`() {
        for (size in 0..200) {
            val bytes = random.nextBytes(size)
            assertEquals(Base64.getEncoder().encodeToString(bytes), portableBase64Encode(bytes))
        }
    }

    @Test
    fun `url-safe base64 decoding matches, errors included`() {
        val fixed = listOf(
            "", "A", "AA", "AAA", "AAAA", "AA==", "AA=", "AAA=", "A===", "=", "==", "AAAA=", "AA==AA", "AB",
            "AAAAA", "ab-_", "ab+/", "Eg", "EgZ2aWRlb3M", "EgZ2aWRlb3PyBgQKAjoA", "AA AA", "AA\nAA", "é", "AAé="
        )
        val tokens = listOf("A", "B", "z", "0", "9", "-", "_", "+", "/", "=", " ", "é", "Ā", "Eg", "QUJD")
        val inputs = fixed + List(30_000) { random.stitch(tokens, 12) }
        for (input in inputs) {
            assertSameOutcome(input.visible(), { Base64.getUrlDecoder().decode(input).toList() }, { portableBase64UrlDecode(input).toList() })
        }
    }

    @Test
    fun `form url encoding matches`() {
        val tokens = listOf(
            "a", "Z", "0", "-", "_", ".", "*", " ", "+", "%", "&", "=", "/", "?", "#", "~", "!", "'", "(", "é", "€",
            "😀", "\uD83D", "\uDE00", "\u0000", "\u007f", "tt0111161", "tmdb:603"
        )
        val inputs = listOf("", "Breaking Bad", "a+b", "tt1/2", "naïve café") + List(30_000) { random.stitch(tokens, 10) }
        for (input in inputs) {
            assertEquals(input.visible(), java.net.URLEncoder.encode(input, "UTF-8"), portableFormUrlEncode(input))
        }
    }

    @Test
    fun `form url decoding matches, errors and quirks included`() {
        val fixed = listOf(
            "", "a+b", "%41", "%4", "%", "%%", "%zz", "%-0", "%+4", "%-1", "%+-", "%C3%A9", "%C3", "%E2%82", "%FF",
            "%ED%A0%80", "%٣٣", "%ＡＢ", "abc", "%2B%20+", "x%41y%42z"
        )
        val tokens = listOf("%", "4", "1", "C3", "A9", "E2", "82", "AC", "FF", "-", "+", "0", "z", "a", " ", "é", "٣", "Ａ", "%2")
        val inputs = fixed + List(40_000) { random.stitch(tokens, 10) }
        for (input in inputs) {
            assertSameOutcome(input.visible(), { java.net.URLDecoder.decode(input, "UTF-8") }, { portableFormUrlDecode(input) })
        }
    }

    @Test
    fun `fixed-point formatting matches String format with Locale US`() {
        val special = listOf(
            0.0, -0.0, 0.15, 1.005, 0.00005, -0.00004, 2.675, 9.99995, 0.5, 1.5, 2.5, -0.5, 123456.78905, 1e-5, 5e-324,
            1e20, 1e22, 1.7976931348623157e308, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
            0.1f.toDouble(), 0.7f.toDouble(), 3.0f.toDouble(), 0.99995, 0.049999, 0.05
        )
        val randoms = List(60_000) {
            when (it % 4) {
                0 -> random.nextDouble(-10.0, 10.0)
                1 -> random.nextDouble() * 10.0.pow(random.nextInt(-12, 25))
                2 -> random.nextInt(-100_000, 100_000) / 10.0.pow(random.nextInt(0, 7))
                else -> random.nextFloat().toDouble() * random.nextInt(-50, 50)
            }
        }
        for (value in special + randoms) {
            for (decimals in 0..6) {
                assertEquals(
                    "$value %.${decimals}f",
                    String.format(java.util.Locale.US, "%.${decimals}f", value),
                    portableFormatFixed(value, decimals)
                )
            }
        }
    }

    private fun Double.pow(n: Int): Double = Math.pow(this, n.toDouble())
}
