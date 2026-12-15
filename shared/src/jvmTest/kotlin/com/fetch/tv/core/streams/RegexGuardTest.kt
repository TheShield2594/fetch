package com.fetch.tv.core.streams

import com.fetch.tv.core.player.AutoPlayPattern
import com.fetch.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegexGuardTest {
    // Shapes that backtrack catastrophically in java.util.regex. Under RE2 every one is linear.
    private val runaways = listOf("(a+)+\$", "(a|aa)+\$", "(.*a){30}x", "(a|a?)+b", "((ab)*)+c")
    private val longNearMiss = "a".repeat(5_000) + "!"

    @Test
    fun `patterns that run away in a backtracking engine finish at once`() {
        for (pattern in runaways) {
            val regex = RegexGuard.compile(pattern)
            assertNotNull(pattern, regex)
            val started = System.nanoTime()
            assertFalse(pattern, regex!!.containsMatchIn(longNearMiss))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("$pattern took ${elapsedMs}ms", elapsedMs < 1_000)
        }
    }

    @Test
    fun `ordinary badge patterns match as before`() {
        val dv = RegexGuard.compile("(?i)\\b(?:dv|dovi|dolby[ ._-]?vision)\\b")!!
        assertTrue(dv.containsMatchIn("Movie.2024.2160p.Dolby Vision.mkv"))
        assertTrue(dv.containsMatchIn("Movie 2024 DV HDR10"))
        assertFalse(dv.containsMatchIn("Movie.2024.1080p.mkv"))
        assertTrue(RegexGuard.compile("2160p|4k", ignoreCase = true)!!.containsMatchIn("Movie 4K"))
    }

    @Test
    fun `refuses what RE2 can't run, and what is too long`() {
        assertNull(RegexGuard.compile("(?<![A-Za-z])ts"))
        assertNull(RegexGuard.compile("(a)\\1"))
        assertNull(RegexGuard.compile("a".repeat(RegexGuard.MAX_PATTERN_LENGTH + 1)))
        assertNull(RegexGuard.compile("  "))
    }

    @Test
    fun `badge filters RE2 can't compile are skipped and the others still match`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(id = "look", name = "Look", pattern = "(?<!x)HDR", isEnabled = true),
                        StreamBadgeFilter(id = "bad", name = "Bad", pattern = "(a|aa)+\$", isEnabled = true),
                        StreamBadgeFilter(id = "hdr", name = "HDR", pattern = "(?i)hdr", isEnabled = true),
                    ),
                    isActive = true,
                )
            )
        )
        val filters = StreamBadgeMatcher.compile(rules)
        val stream = Stream(
            name = longNearMiss,
            title = "HDR $longNearMiss",
            description = null,
            url = "https://example.com/movie.mkv",
            ytId = null,
            infoHash = null,
            fileIdx = null,
            externalUrl = null,
            behaviorHints = null,
            addonName = "Addon",
            addonLogo = null
        )

        assertEquals(listOf("Bad", "HDR"), filters.map { it.name })
        val started = System.nanoTime()
        assertEquals(listOf("HDR"), StreamBadgeMatcher.matchedNames(stream, filters))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }

    @Test
    fun `auto-play presets keep working without lookahead support`() {
        val noCam = AutoPlayPattern.compile("^(?!.*\\b(cam|hdcam|ts|telesync)\\b).*\$")!!
        assertTrue(noCam.matches("Movie 2024 1080p WEB-DL"))
        assertFalse(noCam.matches("Movie 2024 HDCAM"))
        assertFalse(noCam.matches("Movie.2024.TS.x264"))
        // A word inside another word isn't excluded, as \b wouldn't have.
        assertTrue(noCam.matches("Movie 2024 tsunami edition"))
        // The whole text, not only its first line.
        assertFalse(noCam.matches("Movie 2024\nCAM"))

        val noHdr = AutoPlayPattern.compile("(?is)^(?!.*\\b(hdr|hdr10|dv|dolby|vision|hevc|remux|2160p)\\b).+\$")!!
        assertTrue(noHdr.matches("Movie 1080p x264"))
        assertFalse(noHdr.matches("Movie 2160p HDR10"))
    }

    @Test
    fun `auto-play refuses other lookaround and runs a runaway shape in linear time`() {
        assertNull(AutoPlayPattern.compile("1080p(?!.*cam)"))
        assertNull(AutoPlayPattern.compile("   "))
        assertNull(AutoPlayPattern.compile("^.*\$"))
        val runaway = AutoPlayPattern.compile("(a|aa)+\$")!!
        val started = System.nanoTime()
        assertFalse(runaway.matches(longNearMiss))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 1_000)
        assertTrue(AutoPlayPattern.compile("2160p.*REMUX")!!.matches("Movie 2160p UHD BluRay REMUX"))
    }

    @Test
    fun `leading lookaheads of any shape are checked exactly, after flags too`() {
        val nested = AutoPlayPattern.compile("^(?!.*(a(b|c))).*")!!
        assertFalse(nested.matches("Movie abc 1080p"))
        assertTrue(nested.matches("Movie 1080p"))

        val wordsAnyLine = AutoPlayPattern.compile("^(?!.*(hdr10+)).*")!!
        assertFalse(wordsAnyLine.matches("Movie\nHDR10+"))
        assertTrue(wordsAnyLine.matches("Movie SDR"))

        val mustHave = AutoPlayPattern.compile("(?i)^(?=.*2160p)(?!.*cam).*remux")!!
        assertTrue(mustHave.matches("Movie 2160p UHD REMUX"))
        assertFalse(mustHave.matches("Movie 1080p REMUX"))
        assertFalse(mustHave.matches("Movie 2160p CAM REMUX"))

        // A lookahead's own parentheses and classes don't end it early.
        assertNotNull(AutoPlayPattern.compile("^(?![^)]*\\)x).*"))
    }
}
