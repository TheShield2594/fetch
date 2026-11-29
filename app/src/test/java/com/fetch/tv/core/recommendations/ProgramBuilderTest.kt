package com.fetch.tv.core.recommendations

import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import com.fetch.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgramBuilderTest {

    @Test
    fun `watch next content id match does not delete prefix collisions`() {
        assertTrue(watchNextIdMatchesContentId("wn_tt1", "tt1"))
        assertTrue(watchNextIdMatchesContentId("wn_tt1_s2e3", "tt1"))

        assertFalse(watchNextIdMatchesContentId("wn_tt10", "tt1"))
        assertFalse(watchNextIdMatchesContentId("wn_tt10_s2e3", "tt1"))
        assertFalse(watchNextIdMatchesContentId("wn_tt1extra", "tt1"))
        assertFalse(watchNextIdMatchesContentId("wn_tt1_series", "tt1"))
        assertFalse(watchNextIdMatchesContentId(null, "tt1"))
    }

    @Test
    fun `an unstarted next episode is published as Next`() {
        assertTrue(isNextUpEpisode(progress(contentType = "series", season = 1, episode = 4, position = 0L)))
    }

    @Test
    fun `started episodes and films stay Continue`() {
        assertFalse(isNextUpEpisode(progress(contentType = "series", season = 1, episode = 4, position = 60_000L)))
        assertFalse(
            isNextUpEpisode(progress(contentType = "series", season = 1, episode = 4, position = 0L, percent = 12f))
        )
        assertFalse(isNextUpEpisode(progress(contentType = "movie", season = null, episode = null, position = 0L)))
    }

    @Test
    fun `an unstarted release alert is published as New`() {
        val unstarted = progress(contentType = "series", season = 2, episode = 1, position = 0L)
        assertEquals(WatchNextPrograms.WATCH_NEXT_TYPE_NEW, watchNextTypeFor(unstarted, isNewEpisode = true))
        assertEquals(WatchNextPrograms.WATCH_NEXT_TYPE_NEXT, watchNextTypeFor(unstarted, isNewEpisode = false))
    }

    @Test
    fun `a started release alert stays Continue`() {
        val started = progress(contentType = "series", season = 2, episode = 1, position = 60_000L)
        assertEquals(WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE, watchNextTypeFor(started, isNewEpisode = true))
    }

    @Test
    fun `the top-level id matches the builder id format`() {
        assertEquals("wn_tt1_s2e3", watchNextId("tt1", 2, 3))
        assertEquals("wn_tt1", watchNextId("tt1", null, null))
        assertEquals("wn_tt1", watchNextId("tt1", 2, null))
    }

    @Test
    fun `the content id is read back out of a watch next id`() {
        assertEquals("tt1", watchNextContentIdOf(watchNextId("tt1", 2, 3)))
        assertEquals("tt1", watchNextContentIdOf(watchNextId("tt1", null, null)))
        assertEquals("tmdb_99_x", watchNextContentIdOf(watchNextId("tmdb_99_x", 1, 10)))
        assertEquals("tt1_series", watchNextContentIdOf("wn_tt1_series"))
        assertEquals(null, watchNextContentIdOf("other_tt1"))
        assertEquals(null, watchNextContentIdOf("wn_"))
    }

    @Test
    fun `only rows the user removed from the launcher are dismissed`() {
        val rows = listOf(
            WatchNextRow(rowId = 1, internalId = "wn_tt1_s1e2", browsable = false),
            WatchNextRow(rowId = 2, internalId = "wn_tt2", browsable = true),
            WatchNextRow(rowId = 3, internalId = "wn_tt3", browsable = false)
        )
        assertEquals(setOf("tt1", "tt3"), removedWatchNextContentIds(rows))
    }

    private fun progress(
        contentType: String,
        season: Int?,
        episode: Int?,
        position: Long,
        percent: Float? = null
    ) = WatchProgress(
        contentId = "tt1",
        contentType = contentType,
        name = "Title",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "tt1:1:4",
        season = season,
        episode = episode,
        episodeTitle = null,
        position = position,
        duration = 0L,
        lastWatched = 1L,
        progressPercent = percent
    )
}
