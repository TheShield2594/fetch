package com.fetch.desktop.data

import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.history.remainingLabel
import com.fetch.desktop.TrackingService
import com.fetch.desktop.TrackingState.Companion.nextUp
import com.fetch.desktop.TrackingState.Companion.toProgressEntry
import com.fetch.desktop.TrackingState.Companion.videoIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteProgressTest {

    private val remoteEpisode = RemotePlayback(
        item = TrackedItem("tt100", TrackedItem.TYPE_SERIES, season = 2, episode = 5),
        progressPercent = 42f,
        pausedAtEpochMs = 2_000,
        showTitle = "Show",
        episodeTitle = "Five"
    ).toProgressEntry(TrackingService.TRAKT)!!

    @Test
    fun `a Trakt episode becomes a Cinemeta video id and resumes by percentage`() {
        assertEquals("tt100:2:5", remoteEpisode.videoId)
        val file = WatchHistory.mergeRemote(ProgressFile(), listOf(remoteEpisode), emptySet())
        assertEquals("42.0%", WatchHistory.resumeStart(file, "tt100:2:5"))
        assertEquals("42% watched", remainingLabel(file.entries.single()))
        assertEquals(listOf("tt100"), WatchHistory.continueWatching(file).map { it.contentId })
    }

    @Test
    fun `newer local progress wins over an older remote one, and the reverse`() {
        val local = ProgressEntry(
            contentId = "tt100", contentType = "series", name = "Show", videoId = "tt100:2:6",
            positionMs = 600_000, durationMs = 3_000_000, lastWatched = 5_000
        )
        val kept = WatchHistory.mergeRemote(ProgressFile(entries = listOf(local)), listOf(remoteEpisode), emptySet())
        assertEquals("tt100:2:6", kept.entries.single().videoId)
        assertEquals("600", WatchHistory.resumeStart(kept, "tt100:2:6"))

        val replaced = WatchHistory.mergeRemote(ProgressFile(entries = listOf(local.copy(lastWatched = 1_000))), listOf(remoteEpisode), emptySet())
        assertEquals("tt100:2:5", replaced.entries.single().videoId)
    }

    @Test
    fun `remote watched history joins the local list`() {
        val ids = RemoteWatched(movies = setOf("tt9"), episodes = mapOf("tt100" to setOf(1 to 1))).videoIds()
        val file = WatchHistory.mergeRemote(ProgressFile(watched = listOf("tt5")), emptyList(), ids)
        assertTrue(file.watched.containsAll(listOf("tt5", "tt9", "tt100:1:1")))
    }

    @Test
    fun `a finished remote percentage doesn't resume`() {
        val done = remoteEpisode.copy(remotePercent = 95f)
        assertNull(WatchHistory.resumeStart(ProgressFile(entries = listOf(done)), done.videoId))
    }

    private fun remoteMovie(at: Long) = ProgressEntry(
        contentId = "tt7", contentType = "movie", name = "Film", videoId = "tt7",
        positionMs = 0, durationMs = 0, lastWatched = at, remotePercent = 40f, source = "trakt"
    )

    @Test
    fun `a movie finished here doesn't come back from an older remote resume point`() {
        val file = ProgressFile(watched = listOf("tt7"), finished = listOf(FinishedTitle("tt7", "movie", "Film", 5_000)))
        assertTrue(WatchHistory.mergeRemote(file, listOf(remoteMovie(4_000)), emptySet()).entries.isEmpty())
        // Started again there since: it's back.
        assertEquals(1, WatchHistory.mergeRemote(file, listOf(remoteMovie(6_000)), emptySet()).entries.size)
    }

    @Test
    fun `a sync drops the source's resume points that are gone there or watched since`() {
        val local = remoteMovie(1).copy(contentId = "tt1", videoId = "tt1", source = null)
        val gone = remoteMovie(1).copy(contentId = "tt2", videoId = "tt2")
        val watched = remoteEpisode.copy(contentId = "tt3", videoId = "tt3:1:3", lastWatched = 1_000)
        val rewatch = remoteEpisode.copy(contentId = "tt4", videoId = "tt4:1:1", lastWatched = 9_000)
        val hidden = gone.copy(contentId = "tt5", videoId = "tt5", hidden = true)
        val other = gone.copy(contentId = "tt6", videoId = "tt6", source = "simkl")
        val file = ProgressFile(entries = listOf(local, gone, watched, rewatch, hidden, other))
        val pruned = WatchHistory.pruneRemote(
            file, "trakt",
            remoteVideoIds = setOf("tt3:1:3", "tt4:1:1"),
            watched = setOf("tt3:1:3", "tt4:1:1", "tt1"),
            watchedAt = mapOf("tt3:1:3" to 2_000L, "tt4:1:1" to 5_000L)
        )
        assertEquals(listOf("tt1", "tt4", "tt5", "tt6"), pruned.entries.map { it.contentId })
    }

    @Test
    fun `another source's resume points go when it stops filling Continue Watching`() {
        val file = ProgressFile(
            entries = listOf(
                remoteMovie(1).copy(contentId = "a", source = null),
                remoteMovie(1).copy(contentId = "b", source = "trakt"),
                remoteMovie(1).copy(contentId = "c", source = "simkl"),
                remoteMovie(1).copy(contentId = "d", source = "jellyfin"),
                remoteMovie(1).copy(contentId = "e", source = "simkl", hidden = true)
            )
        )
        assertEquals(listOf("a", "c", "d", "e"), WatchHistory.dropRemoteSources(file, "simkl").entries.map { it.contentId })
        assertEquals(listOf("a", "d", "e"), WatchHistory.dropRemoteSources(file, null).entries.map { it.contentId })
    }

    private val history = RemoteWatched(
        movies = emptySet(),
        episodes = mapOf("tt100" to setOf(0 to 1, 1 to 1, 1 to 2, 2 to 1), "tt200" to setOf(1 to 1)),
        watchedAt = mapOf("tt100:0:1" to 9_000L, "tt100:1:1" to 1_000L, "tt100:1:2" to 3_000L, "tt100:2:1" to 2_000L, "tt200:1:1" to 500L),
        showTitles = mapOf("tt100" to "Show")
    )

    @Test
    fun `watched history seeds one Next Up per show, latest or furthest`() {
        val latest = history.nextUp(preferFurthest = false)
        assertEquals(listOf("tt100:1:2", "tt200:1:1"), latest.map { it.lastVideoId })
        assertEquals("Show", latest.first().name)
        assertEquals(3_000L, latest.first().at)
        assertEquals("tt100:2:1", history.nextUp(preferFurthest = true).first { it.contentId == "tt100" }.lastVideoId)
    }

    @Test
    fun `Next Up seeds move a show on unless it was removed since or is newer here`() {
        val seeds = history.nextUp(preferFurthest = false)
        val inProgress = remoteEpisode.copy(contentId = "tt100", videoId = "tt100:1:2", lastWatched = 2_000, source = null)
        val hidden = remoteEpisode.copy(contentId = "tt200", videoId = "tt200:1:1", lastWatched = 600, hidden = true)
        val merged = WatchHistory.mergeNextUp(ProgressFile(entries = listOf(inProgress, hidden)), seeds)
        assertEquals(listOf("tt100"), merged.caughtUp.map { it.contentId })
        assertEquals(listOf("tt200"), merged.entries.map { it.contentId })
        assertEquals(setOf("tt100"), WatchHistory.changedCaughtUp(ProgressFile(), merged))
        // The same seeds again change nothing.
        assertEquals(merged, WatchHistory.mergeNextUp(merged, seeds))
        assertTrue(WatchHistory.changedCaughtUp(merged, WatchHistory.mergeNextUp(merged, seeds)).isEmpty())
    }
}
