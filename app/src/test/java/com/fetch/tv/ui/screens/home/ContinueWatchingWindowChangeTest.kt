package com.fetch.tv.ui.screens.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueWatchingWindowChangeTest {
    @Test
    fun `first pipeline run is not a window change`() {
        assertFalse(continueWatchingDaysCapChanged(previous = null, current = 30))
    }

    @Test
    fun `same days cap is not a window change`() {
        assertFalse(continueWatchingDaysCapChanged(previous = 30, current = 30))
    }

    @Test
    fun `narrowed or widened days cap is a window change`() {
        assertTrue(continueWatchingDaysCapChanged(previous = 90, current = 30))
        assertTrue(continueWatchingDaysCapChanged(previous = 30, current = 90))
    }

    @Test
    fun `retained next up older than a narrowed window is dropped`() {
        assertFalse(nextUp(sortTimestamp = 50L, isReleaseAlert = false).isWithinContinueWatchingWindow(cutoffMs = 100L))
    }

    @Test
    fun `retained release alert survives a narrowed window`() {
        assertTrue(nextUp(sortTimestamp = 50L, isReleaseAlert = true).isWithinContinueWatchingWindow(cutoffMs = 100L))
    }

    @Test
    fun `retained next up inside the window or without one is kept`() {
        assertTrue(nextUp(sortTimestamp = 150L, isReleaseAlert = false).isWithinContinueWatchingWindow(cutoffMs = 100L))
        assertTrue(nextUp(sortTimestamp = 1L, isReleaseAlert = false).isWithinContinueWatchingWindow(cutoffMs = null))
    }

    @Test
    fun `a window change reconsiders a freshly validated show with a cached next up`() {
        assertFalse(
            olderSeedSkippedAsFresh(
                reconsiderResolvedOlderSeeds = true,
                hasPositiveCachedResolution = { true },
                isValidationFresh = { true }
            )
        )
    }

    @Test
    fun `a window change keeps skipping a freshly validated show with no next up`() {
        assertTrue(
            olderSeedSkippedAsFresh(
                reconsiderResolvedOlderSeeds = true,
                hasPositiveCachedResolution = { false },
                isValidationFresh = { true }
            )
        )
    }

    @Test
    fun `without a window change a freshly validated show is skipped`() {
        assertTrue(
            olderSeedSkippedAsFresh(
                reconsiderResolvedOlderSeeds = false,
                hasPositiveCachedResolution = { true },
                isValidationFresh = { true }
            )
        )
        assertFalse(
            olderSeedSkippedAsFresh(
                reconsiderResolvedOlderSeeds = true,
                hasPositiveCachedResolution = { false },
                isValidationFresh = { false }
            )
        )
    }

    private fun nextUp(sortTimestamp: Long, isReleaseAlert: Boolean) = NextUpInfo(
        contentId = "series",
        contentType = "series",
        name = "series",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "series:1:2",
        season = 1,
        episode = 2,
        episodeTitle = null,
        thumbnail = null,
        lastWatched = sortTimestamp,
        sortTimestamp = sortTimestamp,
        isReleaseAlert = isReleaseAlert
    )
}
