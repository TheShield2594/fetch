package com.fetch.tv.core.streams

import com.fetch.tv.core.player.AutoPlayPattern
import com.fetch.tv.domain.model.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.time.TimeSource

class RegexGuardTest {
    // Shapes that backtrack catastrophically in java.util.regex and Kotlin Regex on Native. Under RE2 every one is linear.
    private val runaways = listOf("(a+)+\$", "(a|aa)+\$", "(.*a){30}x", "(a|a?)+b", "((ab)*)+c")
    private val longNearMiss = "a".repeat(5_000) + "!"

    @Test
    fun `patterns that run away in a backtracking engine finish at once`() {
        for (pattern in runaways) {
            val regex = RegexGuard.compile(pattern)
            assertNotNull(regex, pattern)
            val started = TimeSource.Monotonic.markNow()
            assertFalse(regex!!.containsMatchIn(longNearMiss), pattern)
            val elapsedMs = started.elapsedNow().inWholeMilliseconds
            assertTrue(elapsedMs < 1_000, "$pattern took ${elapsedMs}ms")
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
    fun `refuses what RE2 can't run and what is too long`() {
        assertNull(RegexGuard.compile("(?<![A-Za-z])ts"))
        assertNull(RegexGuard.compile("(a)\\1"))
        assertNull(RegexGuard.compile("a".repeat(RegexGuard.MAX_PATTERN_LENGTH + 1)))
        assertNull(RegexGuard.compile("  "))
    }

    @Test
    fun `both named group spellings compile and lookbehind stays refused`() {
        assertTrue(RegexGuard.compile("(?<quality>2160p)")!!.containsMatchIn("Movie 2160p"))
        assertTrue(RegexGuard.compile("(?P<quality>2160p)")!!.containsMatchIn("Movie 2160p"))
        assertNull(RegexGuard.compile("(?<=x)HDR"))
        assertNull(RegexGuard.compile("(?<!x)HDR"))
        assertEquals("(?P<q>a)", RegexGuard.pythonNamedGroups("(?<q>a)"))
        assertEquals("\\(?<q>a", RegexGuard.pythonNamedGroups("\\(?<q>a"))
        assertEquals("[(?<q>]x", RegexGuard.pythonNamedGroups("[(?<q>]x"))
        assertEquals("[]](?P<q>a)", RegexGuard.pythonNamedGroups("[]](?<q>a)"))
        // Quoted text is literal on both engines, so it is left as written.
        assertEquals("\\Q(?<q>a)\\E(?P<r>b)", RegexGuard.pythonNamedGroups("\\Q(?<q>a)\\E(?<r>b)"))
        assertEquals("\\Q(?<q>a", RegexGuard.pythonNamedGroups("\\Q(?<q>a"))
        assertTrue(RegexGuard.compile("\\Q(?<q>\\E")!!.containsMatchIn("x(?<q>y"))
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
        val started = TimeSource.Monotonic.markNow()
        assertEquals(listOf("HDR"), StreamBadgeMatcher.matchedNames(stream, filters))
        assertTrue(started.elapsedNow().inWholeMilliseconds < 2_000)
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
        val started = TimeSource.Monotonic.markNow()
        assertFalse(runaway.matches(longNearMiss))
        assertTrue(started.elapsedNow().inWholeMilliseconds < 1_000)
        assertTrue(AutoPlayPattern.compile("2160p.*REMUX")!!.matches("Movie 2160p UHD BluRay REMUX"))
    }

    @Test
    fun `leading lookaheads of any shape are checked exactly - after flags too`() {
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

    @Test
    fun `a quoted word matches itself and nothing wider`() {
        val words = listOf("Dolby Vision (HDR10+)", "a.b*c?", "[x]{2}|^\\$", "naïve 電影", "")
        for (word in words) {
            val quoted = RegexGuard.quote(word)
            if (word.isEmpty()) continue
            val regex = RegexGuard.compile(quoted)
            assertNotNull(regex, quoted)
            assertTrue(regex.containsMatchIn("before $word after"), quoted)
        }
        assertFalse(RegexGuard.compile(RegexGuard.quote("a.c"))!!.containsMatchIn("abc"))
        assertEquals("1\\.0\\+", RegexGuard.quote("1.0+"))
    }

    @Test
    fun `case folding and text past ASCII work the same on every engine`() {
        assertTrue(RegexGuard.compile("ÉTÉ", ignoreCase = true)!!.containsMatchIn("un été chaud"))
        assertFalse(RegexGuard.compile("ÉTÉ")!!.containsMatchIn("un été chaud"))
        assertTrue(RegexGuard.compile("\\p{Han}+")!!.containsMatchIn("Movie 电影 2024"))
        assertTrue(RegexGuard.compile("^$")!!.containsMatchIn(""))
        assertTrue(RegexGuard.compile("a\\x00b")!!.containsMatchIn("xa\u0000b"))
    }
}
