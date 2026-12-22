package com.fetch.desktop.home

import com.fetch.desktop.data.LibraryEntry
import com.fetch.tv.data.hidden.HiddenTitle
import com.fetch.tv.data.hidden.HiddenTitles
import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import kotlinx.datetime.LocalDate
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class PersonalRowsTest {
    private fun saved(id: String, at: Long, type: String = "movie") = LibraryEntry(id = id, type = type, name = id, addedAt = at)

    @Test
    fun `the watchlist row is newest first, capped after the profile's limits`() {
        val entries = (1..60).map { saved("tt$it", it.toLong()) }
        val row = watchlistRow(entries + saved("tt60", 1), { it.id != "tt60" }, kidsHome = false, approvedTitlesOnly = false)
        assertEquals(40, row.size)
        assertEquals("tt59", row.first().id)
        assertEquals(emptyList<Any>(), watchlistRow(entries, { true }, kidsHome = true, approvedTitlesOnly = false))
        assertEquals(40, watchlistRow(entries, { true }, kidsHome = true, approvedTitlesOnly = true).size)
    }

    @Test
    fun `new episodes are followed shows' next ones from the last week`() {
        val today = LocalDate(2026, 3, 10)
        fun next(id: String, aired: String?, upNext: Boolean = true) = ProgressEntry(
            contentId = id, contentType = "series", name = id, videoId = "$id:1:2", season = 1, episode = 2,
            positionMs = 0, durationMs = 0, lastWatched = 0, upNext = upNext, airDate = aired
        )
        val entries = listOf(
            next("old", "2026-03-01"), next("yesterday", "2026-03-09"), next("today", "2026-03-10"), next("soon", "2026-03-11"),
            next("started", "2026-03-09", upNext = false), next("shuffled", "2026-03-09"), next("undated", null)
        )
        assertEquals(listOf("today", "yesterday"), newEpisodeEntries(entries, today) { it == "shuffled" }.map { it.contentId })
    }

    @Test
    fun `a hidden title goes by any of its ids and its kind, a watched one only when asked`() {
        val none = kotlinx.serialization.json.JsonObject(emptyMap())
        val hidden = HiddenTitles.hide(none, HiddenTitle(listOf("tmdb:1", "tt1"), "movie", "One", hiddenAt = 1))
        val progress = ProgressFile(
            watched = listOf("tt5"),
            caughtUp = listOf(CaughtUpShow(contentId = "tt6", contentType = "series", name = "Six", lastVideoId = "tt6:1:1", at = 1))
        )
        val movie = saved("tt1", 0).toPreview()
        val watched = saved("tt5", 0).toPreview()
        val finished = saved("tt6", 0, "series").toPreview()
        val plain = TitleVisibility(HiddenTitles.read(hidden), progress)
        assertTrue(plain.isNotInterested(movie))
        assertFalse(plain.isNotInterested(saved("tmdb:1", 0, "series").toPreview()))
        assertTrue(plain.onHome(watched) && plain.onHome(finished))
        val hiding = TitleVisibility(HiddenTitles.read(HiddenTitles.withHideWatched(hidden, true)), progress)
        assertFalse(hiding.onHome(watched) || hiding.onHome(finished))
        assertTrue(hiding.onHome(saved("tt7", 0).toPreview()))
        assertFalse(TitleVisibility(HiddenTitles.read(none), progress).filtersHome)
    }
}
