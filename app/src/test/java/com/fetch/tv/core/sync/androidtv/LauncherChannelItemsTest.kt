package com.fetch.tv.core.sync.androidtv

import com.fetch.tv.data.local.CachedInProgressItem
import com.fetch.tv.data.local.CachedNextUpItem
import com.fetch.tv.data.local.NextUpDismissals
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherChannelItemsTest {
    private val settings = AndroidTvChannelSyncService.ChannelSettingsSnapshot(
        daysCap = 30,
        dismissedNextUp = NextUpDismissals.EMPTY,
        useEpisodeThumbnails = false
    )

    @Test
    fun `no cutoff keeps old items`() {
        val result = buildLauncherChannelItems(
            inProgress = listOf(inProgress("old-movie", lastWatched = 1L)),
            nextUp = listOf(nextUp("old-show", lastWatched = 1L, sortTimestamp = 1L)),
            settings = settings,
            cutoffMs = null
        )

        assertEquals(setOf("old-movie", "old-show"), result.map { it.contentId }.toSet())
    }

    @Test
    fun `cutoff drops items older than the window`() {
        val result = buildLauncherChannelItems(
            inProgress = listOf(inProgress("old-movie", lastWatched = 1L), inProgress("new-movie", lastWatched = 500L)),
            nextUp = listOf(nextUp("old-show", lastWatched = 1L, sortTimestamp = 1L)),
            settings = settings,
            cutoffMs = 100L
        )

        assertEquals(listOf("new-movie"), result.map { it.contentId })
    }

    @Test
    fun `release alert of an older show is kept like on Home`() {
        val result = buildLauncherChannelItems(
            inProgress = emptyList(),
            nextUp = listOf(
                nextUp("alert", lastWatched = 1L, sortTimestamp = 1L, isReleaseAlert = true)
            ),
            settings = settings,
            cutoffMs = 100L
        )

        assertEquals(listOf("alert"), result.map { it.contentId })
    }

    @Test
    fun `next up is judged by its sort timestamp`() {
        // A release alert whose release is inside the window although the show was last
        // watched long ago; and a regular next-up whose sort timestamp is outside.
        val result = buildLauncherChannelItems(
            inProgress = emptyList(),
            nextUp = listOf(
                nextUp("released", lastWatched = 1L, sortTimestamp = 500L),
                nextUp("stale", lastWatched = 500L, sortTimestamp = 1L)
            ),
            settings = settings,
            cutoffMs = 100L
        )

        assertEquals(listOf("released"), result.map { it.contentId })
    }

    private fun inProgress(contentId: String, lastWatched: Long) = CachedInProgressItem(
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
        position = 50L,
        duration = 100L,
        lastWatched = lastWatched,
        progressPercent = 50f
    )

    private fun nextUp(
        contentId: String,
        lastWatched: Long,
        sortTimestamp: Long,
        isReleaseAlert: Boolean = false
    ) = CachedNextUpItem(
        contentId = contentId,
        contentType = "series",
        name = contentId,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "$contentId:1:2",
        season = 1,
        episode = 2,
        episodeTitle = null,
        thumbnail = null,
        lastWatched = lastWatched,
        sortTimestamp = sortTimestamp,
        isReleaseAlert = isReleaseAlert
    )
}
