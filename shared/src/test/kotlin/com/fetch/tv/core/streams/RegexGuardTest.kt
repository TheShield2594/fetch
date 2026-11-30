package com.fetch.tv.core.streams

import com.fetch.tv.domain.model.Stream
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RegexGuardTest {
    // Polynomial backtracking (~n^30 ways to place the a's before the missing "x" fails it). The
    // classic (a+)+$ is no use here: the JDK memoises that shape and answers it at once.
    private val runaway = "(.*a){30}x"
    private val longInput = "a".repeat(40) + "!"

    @Test
    fun `a normal match answers as usual`() {
        val matcher = Pattern.compile("dolby\\s*vision", Pattern.CASE_INSENSITIVE).matcher("")
        assertEquals(true, RegexGuard.find(matcher, "Movie.2024.2160p.Dolby Vision.mkv"))
        assertEquals(false, RegexGuard.find(matcher, "Movie.2024.1080p.mkv"))
    }

    @Test
    fun `runaway backtracking gives up within its budget instead of hanging`() {
        val started = System.nanoTime()
        val result = RegexGuard.find(Pattern.compile(runaway).matcher(""), longInput, budgetNanos = 20_000_000L)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertNull(result)
        assertTrue("took ${elapsedMs}ms", elapsedMs < 2_000)
        assertNull(RegexGuard.containsMatchIn(Regex(runaway), longInput, budgetNanos = 20_000_000L))
    }

    @Test
    fun `a badge pattern that runs away is switched off and the others still match`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(id = "bad", name = "Bad", pattern = runaway, isEnabled = true),
                        StreamBadgeFilter(id = "hdr", name = "HDR", pattern = "(?i)hdr", isEnabled = true),
                    ),
                    isActive = true,
                )
            )
        )
        val filters = StreamBadgeMatcher.compile(rules)
        val stream = Stream(
            name = longInput,
            title = "HDR $longInput",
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

        assertEquals(listOf("HDR"), StreamBadgeMatcher.matchedNames(stream, filters))
        assertTrue(filters.first { it.name == "Bad" }.timedOut)
    }

    @Test
    fun `refuses a pattern longer than the cap`() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(id = "long", name = "Long", pattern = "a".repeat(RegexGuard.MAX_PATTERN_LENGTH + 1), isEnabled = true),
                    ),
                    isActive = true,
                )
            )
        )
        assertTrue(StreamBadgeMatcher.compile(rules).isEmpty())
    }
}
