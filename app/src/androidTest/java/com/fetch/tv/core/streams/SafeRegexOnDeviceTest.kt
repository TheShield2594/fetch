package com.fetch.tv.core.streams

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fetch.tv.core.player.AutoPlayPattern
import com.fetch.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Badge and auto-play patterns finish on the Android runtime itself, not only on the desktop JVM
 * the shared unit tests run on (#1025).
 *
 * On Android `java.util.regex` is ICU's native engine, which nothing can interrupt, so a
 * backtracking pattern from a badge pack could stall matching for minutes. These patterns go
 * through RE2/J instead, which matches in linear time. Each runaway shape here is run, through the
 * same code the app uses, against a long near-miss that would take a backtracking engine
 * effectively forever; the bounds are generous so a slow emulator can't make the test flaky.
 */
@RunWith(AndroidJUnit4::class)
class SafeRegexOnDeviceTest {
    private val runaways = listOf("(a+)+\$", "(a|aa)+\$", "(.*a){30}x", "(a|a?)+b", "((ab)*)+c")
    private val nearMiss = "a".repeat(5_000) + "!"

    @Test
    fun runawayShapesFinishOnDevice() {
        for (pattern in runaways) {
            val regex = RegexGuard.compile(pattern)
            assertNotNull(pattern, regex)
            val elapsed = timed { assertFalse(pattern, regex!!.containsMatchIn(nearMiss)) }
            assertTrue("$pattern took ${elapsed}ms", elapsed < 5_000)
        }
    }

    @Test
    fun badgeMatchingSkipsNothingUsefulAndStaysFast() {
        val rules = StreamBadgeRules(
            imports = listOf(
                StreamBadgeImport(
                    sourceUrl = "https://example.com/badges.json",
                    filters = listOf(
                        StreamBadgeFilter(id = "bad", name = "Bad", pattern = "(a|aa)+\$", isEnabled = true),
                        StreamBadgeFilter(id = "dv", name = "DV", pattern = "(?i)\\b(?:dv|dolby[ ._-]?vision)\\b", isEnabled = true),
                    ),
                    isActive = true,
                )
            )
        )
        val filters = StreamBadgeMatcher.compile(rules)
        val stream = Stream(
            name = nearMiss,
            title = "Movie 2160p Dolby Vision $nearMiss",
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

        var names: List<String> = emptyList()
        val elapsed = timed { names = StreamBadgeMatcher.matchedNames(stream, filters) }
        assertEquals(listOf("DV"), names)
        assertTrue("badge matching took ${elapsed}ms", elapsed < 5_000)
    }

    @Test
    fun autoPlayPresetsAndRunawaysOnDevice() {
        val noCam = AutoPlayPattern.compile("^(?!.*\\b(cam|hdcam|ts|telesync)\\b).*\$")!!
        assertTrue(noCam.matches("Movie 2024 1080p WEB-DL"))
        assertFalse(noCam.matches("Movie 2024 HDCAM"))

        val runaway = AutoPlayPattern.compile("(a|aa)+\$")!!
        val elapsed = timed { assertFalse(runaway.matches(nearMiss)) }
        assertTrue("auto-play match took ${elapsed}ms", elapsed < 5_000)
    }

    private inline fun timed(block: () -> Unit): Long {
        val started = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - started
    }
}
