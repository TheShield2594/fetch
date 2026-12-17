package com.fetch.tv.data.website.api

import kotlin.math.roundToInt

/** What a stats badge counts. */
enum class StatsBadgeKind { MOVIES, EPISODES, STREAK }

/** A badge: [threshold] of [kind]; [value] is how far along the profile is. */
data class StatsBadge(val kind: StatsBadgeKind, val threshold: Int, val value: Int)

/** The badges earned and the next of each kind, as the Android TV's `milestoneSummary`. */
data class StatsBadges(val earned: List<StatsBadge>, val upcoming: List<StatsBadge>)

/** This month against last; [percent] is null when last month had nothing to compare with. */
data class MonthComparison(val diff: Int, val percent: Int?)

/** The Android TV's `StatsPresentation.kt`: what the stats screen works out from the website's figures. */
object WebsiteStatsRules {
    /** The same badges the website's stats page awards, so a profile has the same ones on both. */
    val BADGES: Map<StatsBadgeKind, List<Int>> = linkedMapOf(
        StatsBadgeKind.MOVIES to listOf(10, 50, 100, 250, 500),
        StatsBadgeKind.EPISODES to listOf(100, 500, 1_000, 2_500),
        StatsBadgeKind.STREAK to listOf(3, 7, 30, 100)
    )

    fun badges(totalMovies: Int, totalEpisodes: Int, longestStreak: Int): StatsBadges {
        val values = mapOf(
            StatsBadgeKind.MOVIES to totalMovies,
            StatsBadgeKind.EPISODES to totalEpisodes,
            StatsBadgeKind.STREAK to longestStreak
        )
        val earned = mutableListOf<StatsBadge>()
        val upcoming = mutableListOf<StatsBadge>()
        BADGES.forEach { (kind, thresholds) ->
            val value = values.getValue(kind)
            thresholds.filter { value >= it }.mapTo(earned) { StatsBadge(kind, it, value) }
            thresholds.firstOrNull { value < it }?.let { upcoming += StatsBadge(kind, it, value) }
        }
        return StatsBadges(earned, upcoming)
    }

    fun monthOverMonth(monthly: List<WebsiteMonthlyCount>): MonthComparison? {
        if (monthly.size < 2) return null
        val current = monthly[monthly.size - 1].total
        val previous = monthly[monthly.size - 2].total
        val diff = current - previous
        val percent = if (previous > 0) (diff * 100.0 / previous).roundToInt() else null
        return MonthComparison(diff, percent)
    }

    /** The years the year in review offers: this one first, then the five before it, as on the website. */
    fun yearOptions(currentYear: Int, count: Int = 6): List<Int> = List(count) { currentYear - it }

    /** `2026-03` → 2 (0-based month), or null for anything else. */
    fun monthIndexOf(month: String): Int? {
        val parts = month.split("-")
        if (parts.size != 2) return null
        val value = parts[1].toIntOrNull() ?: return null
        return (value - 1).takeIf { it in 0..11 }
    }

    /** `2026-03` → 2026, or null. */
    fun yearOf(month: String): Int? = month.split("-").firstOrNull()?.toIntOrNull()

    /** A rating out of ten as the website prints it: one decimal, no trailing `.0`. */
    fun formatTenPointRating(rating: Double): String {
        val tenths = (rating * 10).roundToInt()
        return if (tenths % 10 == 0) (tenths / 10).toString() else "${tenths / 10}.${tenths % 10}"
    }

    /** A stored 1-10 rating as stars out of five, `9` → `4.5`. */
    fun formatStars(rating: Double): String = formatTenPointRating(rating / 2)
}
