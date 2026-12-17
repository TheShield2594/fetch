package com.fetch.tv.core.parental

import com.fetch.tv.data.website.api.WebsiteProfile
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KidsRulesTest {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Test
    fun `bedtime runs past midnight and equal ends mean none`() {
        val night = KidsRules(bedtimeStartMinute = 20 * 60, bedtimeEndMinute = 7 * 60)
        assertTrue(night.isBedtime(21 * 60))
        assertTrue(night.isBedtime(6 * 60 + 59))
        assertFalse(night.isBedtime(7 * 60))
        assertFalse(night.isBedtime(19 * 60 + 59))
        val nap = KidsRules(bedtimeStartMinute = 13 * 60, bedtimeEndMinute = 14 * 60)
        assertTrue(nap.isBedtime(13 * 60 + 30))
        assertFalse(nap.isBedtime(14 * 60))
        assertFalse(KidsRules(bedtimeStartMinute = 600, bedtimeEndMinute = 600).isBedtime(600))
        assertFalse(KidsRules(bedtimeStartMinute = 600).isBedtime(700))
    }

    @Test
    fun `screen time counts the daily allowance with extra minutes`() {
        val rules = KidsRules(dailyMinutes = 60)
        val fresh = KidsScreenTimeDay("2026-12-17")
        assertEquals(KidsScreenTimeStatus.Allowed(3_600_000), kidsScreenTimeStatus(rules, fresh, 600, 0))
        val used = fresh.copy(watchedMs = 3_600_000)
        assertEquals(KidsScreenTimeStatus.DailyLimitReached, kidsScreenTimeStatus(rules, used, 600, 0))
        assertEquals(KidsScreenTimeStatus.Allowed(600_000), kidsScreenTimeStatus(rules, used.copy(extraMinutes = 10), 600, 0))
        assertEquals(KidsScreenTimeStatus.Allowed(null), kidsScreenTimeStatus(rules, used.copy(unlockedForDay = true), 600, 0))
        assertEquals(KidsScreenTimeStatus.Allowed(null), kidsScreenTimeStatus(null, used, 600, 0))
    }

    @Test
    fun `bedtime blocks until a parent lifts it`() {
        val rules = KidsRules(bedtimeStartMinute = 20 * 60, bedtimeEndMinute = 7 * 60)
        val day = KidsScreenTimeDay("2026-12-17")
        assertIs<KidsScreenTimeStatus.Bedtime>(kidsScreenTimeStatus(rules, day, 21 * 60, 1_000))
        val lifted = day.copy(bedtimeLiftedUntilMs = 2_000)
        assertEquals(KidsScreenTimeStatus.Allowed(null), kidsScreenTimeStatus(rules, lifted, 21 * 60, 1_000))
        assertIs<KidsScreenTimeStatus.Bedtime>(kidsScreenTimeStatus(rules, lifted, 21 * 60, 2_000))
    }

    @Test
    fun `a new day starts fresh but a clock set back keeps the later day`() {
        val day = KidsScreenTimeDay("2026-12-17", watchedMs = 5)
        assertEquals(KidsScreenTimeDay("2026-12-18"), day.forDate("2026-12-18"))
        assertEquals(day, day.forDate("2026-12-17"))
        assertEquals(day, day.forDate("2026-12-16"))
    }

    @Test
    fun `approved titles match by any id and by an episode's show`() {
        val rules = KidsRules(approvedTitles = listOf(ApprovedTitle(ids = listOf("tt123", "kitsu:5"), type = "series", name = "Bluey")))
        assertTrue(rules.isApproved(listOf("tt123:2:4")))
        assertTrue(rules.isApproved(listOf("tmdb:9", "kitsu:5")))
        assertFalse(rules.isApproved(listOf("tt999")))
        assertFalse(rules.isApproved(emptyList()))
    }

    @Test
    fun `the website's profile carries its kids rules`() {
        val profile = json.decodeFromString(
            WebsiteProfile.serializer(),
            """{"slot":2,"id":"p2","name":"Kid","parental":{"isKidsProfile":true,"maxRating":"PARENTAL_GUIDANCE","allowUnrated":false,
               "kidsRules":{"autoplayEpisodeCap":null,"approvedTitlesOnly":true,"dailyMinutes":90,"bedtimeStartMinute":1200,
               "bedtimeEndMinute":420,"hardStop":true,"youTubeKids":false,"updatedAt":"2026-12-17T00:00:00.000Z",
               "approvedTitles":[{"ids":["tt1"],"type":"movie","name":"Up","poster":null,"background":null}]}}}"""
        )
        val rules = profile.parental.kidsRules!!
        assertNull(rules.autoplayEpisodeCap)
        assertTrue(rules.approvedTitlesOnly)
        assertEquals(90, rules.dailyMinutes)
        assertTrue(rules.hardStop)
        assertEquals("Up", rules.approvedTitles.single().name)
        val none = json.decodeFromString(WebsiteProfile.serializer(), """{"slot":1,"id":"p1","name":"Me","parental":{"kidsRules":null}}""")
        assertNull(none.parental.kidsRules)
    }
}
