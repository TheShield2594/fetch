package com.fetch.tv.data.calendar

import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalCalendarTest {

    private val today = LocalDate(2026, 12, 21)

    private fun entry(id: String, type: String, at: Long, season: Int? = null, name: String = "Show $id") =
        ProgressEntry(id, type, name, poster = null, videoId = id, season = season, episode = season?.let { 1 }, positionMs = 1, durationMs = 10, lastWatched = at)

    @Test
    fun startedSeriesAreTheShowsWatchedMostRecentlyOnceEach() {
        val progress = ProgressFile(
            entries = listOf(entry("tt1", "series", 10, season = 1), entry("tt2", "movie", 50), entry("kitsu:3", "series", 60, season = 1)),
            finished = listOf(FinishedTitle("tt1", "series", "The One", 30), FinishedTitle("tt4", "series", "Four", 20)),
            caughtUp = listOf(CaughtUpShow("tt5", "series", "Five", "p5", lastVideoId = "tt5:1:3", at = 40))
        )
        val series = LocalCalendar.startedSeries(progress)
        // The film and the kitsu show (no id TMDB can be asked by) are left out.
        assertEquals(listOf("tt5", "tt1", "tt4"), series.map { it.id })
        assertEquals("The One", series[1].name)
        assertEquals(1, LocalCalendar.startedSeries(progress, limit = 1).size)
    }

    @Test
    fun theWeeksEpisodeAndTheNextOneShowAsTheWebsitesDo() {
        val show = TmdbCalendarShow(
            id = 9, status = "Returning Series", posterPath = "/p.jpg", backdropPath = "/b.jpg",
            lastEpisodeToAir = TmdbCalendarEpisode(2, 3, "Three", airDate = "2026-12-18", stillPath = "/s3.jpg"),
            nextEpisodeToAir = TmdbCalendarEpisode(2, 4, "Four", airDate = "2026-12-25", stillPath = "/s4.jpg", episodeType = "finale")
        )
        val series = StartedSeries("tt9", "Nine", null, 1)
        val watched = LocalCalendar.watchedEpisodeKeys(ProgressFile(watched = listOf("tt9:2:3")))
        val entries = LocalCalendar.entries(series, show, today, days = 30, watchedKeys = watched, hideStills = true)
        assertEquals(listOf(3, 4), entries.map { it.episode })
        assertTrue(entries[0].watched)
        // A watched episode's still shows; an unwatched one's is hidden under the spoiler setting.
        assertEquals("https://image.tmdb.org/t/p/w780/s3.jpg", entries[0].still)
        assertNull(entries[1].still)
        assertEquals("season", entries[1].finale)
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", entries[1].poster)

        // Too far ahead, aired too long ago, or an ended show: nothing.
        assertTrue(LocalCalendar.entries(series, show, today, days = 2, watchedKeys = emptySet(), hideStills = false).none { it.episode == 4 })
        val old = show.copy(lastEpisodeToAir = show.lastEpisodeToAir!!.copy(airDate = "2026-12-01"), status = "Ended")
        assertTrue(LocalCalendar.entries(series, old, today, days = 30, watchedKeys = emptySet(), hideStills = false).isEmpty())
    }
}
