package com.fetch.tv.core.streams

import org.junit.Assert.assertEquals
import org.junit.Test

/** [RegexGuard.quote] is written out for every platform; it must stay RE2/J's `Pattern.quote`. */
class RegexQuoteParityTest {
    @Test
    fun `quote matches RE2J byte for byte`() {
        val samples = listOf(
            "", "plain", "Dolby Vision (HDR10+)", "a.b*c?d", "[x]{2}|^\\$", "\\Q\\E", "tab\there",
            "naïve 電影 🎬", "nul\u0000byte", "-_/:=#&!@%~`'\" <>,;"
        )
        for (sample in samples) {
            assertEquals(sample, com.google.re2j.Pattern.quote(sample), RegexGuard.quote(sample))
        }
    }
}
