package com.fetch.tv.core.tracking

import com.fetch.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingWindowTest {
    @Test
    fun `next up inside the window is kept`() {
        assertTrue(isNextUpWithinContinueWatchingWindow(sortTimestamp = 200L, isReleaseAlert = false, cutoffEpochMs = 100L))
        assertTrue(isNextUpWithinContinueWatchingWindow(sortTimestamp = 100L, isReleaseAlert = false, cutoffEpochMs = 100L))
    }

    @Test
    fun `next up older than the window is dropped`() {
        assertFalse(isNextUpWithinContinueWatchingWindow(sortTimestamp = 99L, isReleaseAlert = false, cutoffEpochMs = 100L))
    }

    @Test
    fun `release alert is kept whatever the window`() {
        assertTrue(isNextUpWithinContinueWatchingWindow(sortTimestamp = 1L, isReleaseAlert = true, cutoffEpochMs = 100L))
    }

    @Test
    fun `no cutoff keeps everything`() {
        assertTrue(isNextUpWithinContinueWatchingWindow(sortTimestamp = 1L, isReleaseAlert = false, cutoffEpochMs = null))
    }

    @Test
    fun `completed history rows do not push an older paused item out`() {
        val paused = progress("paused", lastWatched = 10L, completed = false)
        val history = (1..5).map { index -> progress("history$index", lastWatched = 100L + index, completed = true) }

        val result = selectRecentContinueWatchingProgress(
            items = history + paused,
            cutoffEpochMs = null,
            maxOtherItems = 3,
            isInProgress = { !it.isCompleted() }
        )

        assertTrue(result.contains(paused))
        assertEquals(listOf("history5", "history4", "history3", "paused"), result.map { it.contentId })
    }

    @Test
    fun `paused items outside the window are dropped`() {
        val paused = progress("paused", lastWatched = 10L, completed = false)
        val recent = progress("recent", lastWatched = 200L, completed = false)

        val result = selectRecentContinueWatchingProgress(
            items = listOf(paused, recent),
            cutoffEpochMs = 100L,
            maxOtherItems = 300,
            isInProgress = { !it.isCompleted() }
        )

        assertEquals(listOf("recent"), result.map { it.contentId })
    }

    @Test
    fun `in progress items have their own bound`() {
        val paused = (1..4).map { index -> progress("paused$index", lastWatched = index.toLong(), completed = false) }

        val result = selectRecentContinueWatchingProgress(
            items = paused,
            cutoffEpochMs = null,
            maxOtherItems = 300,
            maxInProgressItems = 2,
            isInProgress = { !it.isCompleted() }
        )

        assertEquals(listOf("paused4", "paused3"), result.map { it.contentId })
    }

    private fun progress(contentId: String, lastWatched: Long, completed: Boolean) = WatchProgress(
        contentId = contentId,
        contentType = "movie",
        name = contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = contentId,
        season = null,
        episode = null,
        episodeTitle = null,
        position = if (completed) 100L else 50L,
        duration = 100L,
        lastWatched = lastWatched
    )
}
