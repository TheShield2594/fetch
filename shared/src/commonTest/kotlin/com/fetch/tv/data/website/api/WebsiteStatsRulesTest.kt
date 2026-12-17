package com.fetch.tv.data.website.api

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Android TV's `StatsPresentation` rules, and the website's stats as it sends them. */
class WebsiteStatsRulesTest {
    @Test
    fun `badges earned and the next of each kind are the website's`() {
        val badges = WebsiteStatsRules.badges(totalMovies = 60, totalEpisodes = 99, longestStreak = 7)
        assertEquals(
            listOf(StatsBadge(StatsBadgeKind.MOVIES, 10, 60), StatsBadge(StatsBadgeKind.MOVIES, 50, 60), StatsBadge(StatsBadgeKind.STREAK, 3, 7), StatsBadge(StatsBadgeKind.STREAK, 7, 7)),
            badges.earned
        )
        assertEquals(
            listOf(StatsBadge(StatsBadgeKind.MOVIES, 100, 60), StatsBadge(StatsBadgeKind.EPISODES, 100, 99), StatsBadge(StatsBadgeKind.STREAK, 30, 7)),
            badges.upcoming
        )
        assertEquals(emptyList(), WebsiteStatsRules.badges(500, 2_500, 100).upcoming)
    }

    @Test
    fun `this month against the last - with no percent from nothing`() {
        fun month(total: Int) = WebsiteMonthlyCount("2026-01", movies = total)
        assertNull(WebsiteStatsRules.monthOverMonth(listOf(month(3))))
        assertEquals(MonthComparison(2, 50), WebsiteStatsRules.monthOverMonth(listOf(month(4), month(6))))
        assertEquals(MonthComparison(5, null), WebsiteStatsRules.monthOverMonth(listOf(month(0), month(5))))
    }

    @Test
    fun `months - years and ratings read as the website writes them`() {
        assertEquals(2, WebsiteStatsRules.monthIndexOf("2026-03"))
        assertNull(WebsiteStatsRules.monthIndexOf("2026-13"))
        assertNull(WebsiteStatsRules.monthIndexOf("March"))
        assertEquals(2026, WebsiteStatsRules.yearOf("2026-03"))
        assertEquals("8", WebsiteStatsRules.formatTenPointRating(8.0))
        assertEquals("7.3", WebsiteStatsRules.formatTenPointRating(7.26))
        assertEquals("4.5", WebsiteStatsRules.formatStars(9.0))
        assertEquals(listOf(2026, 2025, 2024, 2023, 2022, 2021), WebsiteStatsRules.yearOptions(2026))
    }

    @Test
    fun `the stats bodies decode with missing fields defaulted`() {
        val json = Json { ignoreUnknownKeys = true }
        val detailed = json.decodeFromString(
            WebsiteDetailedStats.serializer(),
            """{"monthly":[{"month":"2026-11","movies":2,"episodes":5}],"currentStreak":3,"topRated":[{"imdbId":"tt1","rating":8.4}],"extra":1}"""
        )
        assertEquals(7, detailed.monthly.single().total)
        assertEquals(3, detailed.currentStreak)
        assertEquals("movie", detailed.topRated.single().type)
        val review = json.decodeFromString(WebsiteYearInReview.serializer(), """{"year":2025,"totalRuntimeMinutes":125,"busiestMonth":4}""")
        assertEquals(4, review.busiestMonth)
        assertEquals(0, review.totalMovies)
    }
}
