package com.fetch.tv.data.local

import com.fetch.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingRemovalsTest {
    private val removedAt = 1_000_000_000L

    private fun progress(id: String = "tt1", lastWatched: Long, percent: Float = 40f) = WatchProgress(
        contentId = id, contentType = "movie", name = "Film", poster = null, backdrop = null, logo = null,
        videoId = id, season = null, episode = null, episodeTitle = null,
        position = 0, duration = 0, lastWatched = lastWatched, progressPercent = percent
    )

    private val removals = ContinueWatchingRemovals.fromStored(setOf(ContinueWatchingRemovals.encode("tt1", removedAt)))

    @Test
    fun `a removed resume point stays hidden when a service reports it again`() {
        assertTrue(removals.hides(progress(lastWatched = removedAt - 60_000)))
        assertTrue(removals.hides(progress(lastWatched = removedAt)))
    }

    @Test
    fun `watching it again brings it back`() {
        assertFalse(removals.hides(progress(lastWatched = removedAt + 1)))
    }

    @Test
    fun `other titles and finished ones are left alone`() {
        assertFalse(removals.hides(progress(id = "tt2", lastWatched = removedAt - 60_000)))
        assertFalse(removals.hides(progress(lastWatched = removedAt - 60_000, percent = 100f)))
    }

    @Test
    fun `adding replaces the title's older removal and drops expired ones`() {
        val stored = setOf(
            ContinueWatchingRemovals.encode("tt1", removedAt - 5),
            ContinueWatchingRemovals.encode("tt9", removedAt - ContinueWatchingRemovals.KEEP_MS - 1),
            ContinueWatchingRemovals.encode("tt3", removedAt - 10)
        )
        val updated = ContinueWatchingRemovals.fromStored(ContinueWatchingRemovals.added(stored, " tt1 ", removedAt))
        assertEquals(mapOf("tt1" to removedAt, "tt3" to removedAt - 10), updated.removedAtMsByContentId)
    }

    @Test
    fun `ids with the separator in them still decode`() {
        assertEquals("a|b" to 5L, ContinueWatchingRemovals.decode(ContinueWatchingRemovals.encode("a|b", 5L)))
    }
}
