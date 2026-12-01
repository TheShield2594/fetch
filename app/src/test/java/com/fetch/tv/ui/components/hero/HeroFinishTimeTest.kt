package com.fetch.tv.ui.components.hero

import com.fetch.tv.data.local.KidsRules
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.ui.components.continueWatchingRemainingMs
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "38m left · done by 10:32 PM" on the Home hero (#971). */
class HeroFinishTimeTest {

    private val zone = ZoneOffset.UTC
    private val nineFiftyFour = LocalDateTime.of(2026, 12, 1, 21, 54).toInstant(zone).toEpochMilli()
    private val bedtime = KidsRules(bedtimeStartMinute = 20 * 60, bedtimeEndMinute = 7 * 60)
    private val minutes38 = 38 * 60_000L

    private fun finish(remainingMs: Long?, is24Hour: Boolean = false, rules: KidsRules? = null, nowMs: Long = nineFiftyFour) =
        heroFinishText(remainingMs, nowMs, zone, Locale.US, is24Hour, rules, "done by %1\$s", "ends after bedtime")

    @Test
    fun `says when the title ends in the device's clock format`() {
        assertEquals("done by 10:32 PM", finish(minutes38)?.replace(' ', ' '))
        assertEquals("done by 22:32", finish(minutes38, is24Hour = true))
    }

    @Test
    fun `says nothing when the time left is unknown`() {
        assertNull(finish(null))
        assertNull(finish(0L))
    }

    @Test
    fun `a kids profile is told when the title ends after bedtime`() {
        val sevenThirty = LocalDateTime.of(2026, 12, 1, 19, 30).toInstant(zone).toEpochMilli()
        assertEquals("ends after bedtime", finish(minutes38, rules = bedtime, nowMs = sevenThirty))
        // Ends at 19:50, before bedtime at 20:00.
        assertEquals("done by 7:50 PM", finish(20 * 60_000L, rules = bedtime, nowMs = sevenThirty)?.replace(' ', ' '))
    }

    @Test
    fun `bedtime is checked across midnight and only with a window set`() {
        assertTrue(endsAfterBedtime(bedtime, nowMinute = 23 * 60, remainingMs = 10 * 60_000L))
        assertFalse(endsAfterBedtime(bedtime, nowMinute = 8 * 60, remainingMs = 60 * 60_000L))
        assertFalse(endsAfterBedtime(KidsRules(bedtimeStartMinute = 20 * 60), nowMinute = 19 * 60 + 50, remainingMs = minutes38))
    }

    @Test
    fun `time left comes from the position, or the percent when only that is known`() {
        val base = WatchProgress(
            contentId = "tt1", contentType = "movie", name = "Film", poster = null, backdrop = null, logo = null,
            videoId = "tt1", season = null, episode = null, episodeTitle = null,
            position = 60 * 60_000L, duration = 98 * 60_000L, lastWatched = 0L
        )
        assertEquals(minutes38, continueWatchingRemainingMs(base))
        assertEquals(49 * 60_000L, continueWatchingRemainingMs(base.copy(position = 0L, progressPercent = 50f)))
        assertNull(continueWatchingRemainingMs(base.copy(duration = 0L)))
    }
}
