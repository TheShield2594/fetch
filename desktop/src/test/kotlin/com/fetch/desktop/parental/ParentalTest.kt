package com.fetch.desktop.parental

import com.fetch.desktop.data.ProfileLimits
import com.fetch.tv.core.parental.ApprovedTitle
import com.fetch.tv.core.parental.CertificationLevel
import com.fetch.tv.core.parental.KidsRules
import com.fetch.tv.core.parental.ProfilePinHasher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ParentalTest {

    private val teens = ProfileLimits(maxRating = CertificationLevel.TEENS.name)

    @Test
    fun `a rating limit allows up to its level and follows the unrated choice`() {
        assertTrue(Parental.allows(teens, "PG-13"))
        assertTrue(Parental.allows(teens, "TV-PG"))
        assertFalse(Parental.allows(teens, "R"))
        assertFalse(Parental.allows(teens, "TV-MA"))
        assertTrue("unrated allowed by default", Parental.allows(teens, null))
        assertFalse(Parental.allows(teens.copy(allowUnrated = false), null))
        assertTrue("no limit allows anything", Parental.allows(ProfileLimits(), "NC-17"))
    }

    @Test
    fun `bedtime runs from its start until seven`() {
        val limits = ProfileLimits(bedtimeStartMinute = 21 * 60)
        assertFalse(Parental.isBedtime(limits, LocalDateTime.of(2026, 11, 2, 20, 59)))
        assertTrue(Parental.isBedtime(limits, LocalDateTime.of(2026, 11, 2, 21, 0)))
        assertTrue(Parental.isBedtime(limits, LocalDateTime.of(2026, 11, 3, 6, 59)))
        assertFalse(Parental.isBedtime(limits, LocalDateTime.of(2026, 11, 3, 7, 0)))
    }

    @Test
    fun `daily screen time blocks once used up, and extra time or no limit lifts it`() {
        val limits = ProfileLimits(dailyMinutes = 60)
        val noon = LocalDateTime.of(2026, 11, 2, 12, 0)
        val day = ScreenTimeDay("2026-11-02", watchedMs = 59 * 60_000L)
        assertNull(Parental.block(limits, day, noon))
        assertEquals(1, Parental.minutesLeft(limits, day))
        val used = day.copy(watchedMs = 60 * 60_000L)
        assertEquals(ScreenTimeBlock.DAILY, Parental.block(limits, used, noon))
        assertNull(Parental.block(limits, used.copy(extraMinutes = 15), noon))
        assertNull(Parental.block(limits, used.copy(unlimited = true), noon))
    }

    @Test
    fun `the website's kids rules apply on top of the limits here, the stricter winning`() {
        val rules = KidsRules(dailyMinutes = 30, bedtimeStartMinute = 19 * 60, bedtimeEndMinute = 8 * 60)
        val noon = LocalDateTime.of(2026, 11, 2, 12, 0)
        val used = ScreenTimeDay("2026-11-02", watchedMs = 30 * 60_000L)
        assertEquals(ScreenTimeBlock.DAILY, Parental.block(ProfileLimits(), used, noon, rules))
        assertEquals(ScreenTimeBlock.DAILY, Parental.block(ProfileLimits(dailyMinutes = 60), used, noon, rules))
        assertEquals(ScreenTimeBlock.DAILY, Parental.block(ProfileLimits(dailyMinutes = 15), used, noon, rules.copy(dailyMinutes = 60)))
        val fresh = ScreenTimeDay("2026-11-02")
        assertNull(Parental.block(ProfileLimits(), fresh, noon, rules))
        assertEquals(ScreenTimeBlock.BEDTIME, Parental.block(ProfileLimits(), fresh, noon.withHour(7), rules))
        assertNull("without the rules, morning ends at 7:00", Parental.block(ProfileLimits(bedtimeStartMinute = 19 * 60), fresh, noon.withHour(7)))
    }

    @Test
    fun `time a parent adds at bedtime holds bedtime off for that long`() {
        val limits = ProfileLimits(bedtimeStartMinute = 20 * 60)
        val nine = LocalDateTime.of(2026, 11, 2, 21, 0)
        val nowMs = nine.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val day = Parental.withMoreTime(ScreenTimeDay("2026-11-02"), 15, nowMs)
        assertNull(Parental.block(limits, day, nine.plusMinutes(14)))
        assertEquals(ScreenTimeBlock.BEDTIME, Parental.block(limits, day, nine.plusMinutes(15)))
        assertNull(Parental.block(limits, Parental.withMoreTime(day, null, nowMs), nine.plusHours(2)))
    }

    @Test
    fun `approved titles only shows those a parent approved and nothing else`() {
        val rules = KidsRules(approvedTitlesOnly = true, approvedTitles = listOf(ApprovedTitle(listOf("tmdb:9", "tt9"), "movie", "Nine")))
        fun shows(id: String, type: String = "movie", lists: ProfileTitleLists = ProfileTitleLists.Empty, r: KidsRules? = rules) =
            Parental.mayShow(ProfileLimits(), lists, r, id, null, type) { false }
        assertTrue(shows("tt9"))
        assertFalse("the same id of the other kind", shows("tmdb:9", "series"))
        assertFalse(shows("tt1"))
        assertTrue(shows("tt1", lists = ProfileTitleLists(allowed = listOf(ParentalTitle(listOf("tt1"), "movie", "One")))))
        assertFalse("hidden wins", shows("tt9", lists = ProfileTitleLists(hidden = listOf(ParentalTitle(listOf("tt9"), "movie", "Nine")))))
        assertTrue(shows("tt1", r = rules.copy(approvedTitlesOnly = false)))
        // Outside that mode an approved title still beats the rating limit.
        assertTrue(Parental.mayShow(teens, ProfileTitleLists.Empty, rules.copy(approvedTitlesOnly = false), "tt9", null, "movie") { false })
        assertFalse(Parental.mayShow(teens, ProfileTitleLists.Empty, rules.copy(approvedTitlesOnly = false), "tt1", null, "movie") { false })
    }

    @Test
    fun `a kids Home leads with the approved movies and shows, newest first`() {
        val rules = KidsRules(
            approvedTitlesOnly = true,
            approvedTitles = listOf(ApprovedTitle(listOf("tt1"), "movie", "A"), ApprovedTitle(listOf("tt2"), "movie", "B"), ApprovedTitle(listOf("tt3"), "series", "C"))
        )
        val (movies, shows) = approvedTitleRows(rules, ProfileTitleLists.Empty)
        assertEquals(listOf("B", "A"), movies.map { it.name })
        assertEquals(listOf("C"), shows.map { it.name })
        assertTrue(approvedTitleRows(rules.copy(approvedTitlesOnly = false), ProfileTitleLists.Empty).first.isEmpty())
    }

    @Test
    fun `yesterday's time resets at midnight`() {
        val yesterday = ScreenTimeDay("2026-11-01", watchedMs = 999_999, extraMinutes = 30)
        assertEquals(ScreenTimeDay("2026-11-02"), Parental.today(yesterday, LocalDate.of(2026, 11, 2)))
    }

    @Test
    fun `PIN checks lock out after repeated wrong tries`() {
        var now = 0L
        val gate = PinGate { now }
        val hash = ProfilePinHasher.hash("2468")
        repeat(4) { assertTrue(gate.check(2, hash, "0000") is PinGate.Result.Wrong) }
        val locked = gate.check(2, hash, "0000")
        assertTrue(locked is PinGate.Result.Locked)
        assertTrue("even the right PIN waits", gate.check(2, hash, "2468") is PinGate.Result.Locked)
        now += 31_000
        assertEquals(PinGate.Result.Ok, gate.check(2, hash, "2468"))
    }
}
