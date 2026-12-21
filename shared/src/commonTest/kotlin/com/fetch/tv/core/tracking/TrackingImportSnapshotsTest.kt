package com.fetch.tv.core.tracking

import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.tracking.RemotePlayback
import com.fetch.tv.data.tracking.RemoteWatched
import com.fetch.tv.data.tracking.TrackedItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrackingImportSnapshotsTest {

    private fun entry(id: String, at: Long, position: Long = 600_000, duration: Long = 3_000_000, source: String? = null) =
        ProgressEntry(id, "movie", "Film $id", videoId = id, positionMs = position, durationMs = duration, lastWatched = at, source = source)

    @Test
    fun aTrackersHistoryImportsIntoThisDevicesProgressAddingOnly() {
        val remote = TrackingImportSnapshots.fromRemote(
            playback = listOf(RemotePlayback(TrackedItem("tt1", TrackedItem.TYPE_MOVIE, title = "One"), 40f, 500, null, null)),
            watched = RemoteWatched(movies = setOf("tt2"), episodes = mapOf("tt9" to setOf(1 to 1, 1 to 2)), watchedAt = mapOf("tt2" to 300L)),
            source = "trakt"
        )
        val here = ProgressFile(entries = listOf(entry("tt1", at = 100)), watched = listOf("tt9:1:1"))
        val plan = planTrackingImport(remote, TrackingImportSnapshots.fromProgress(here))
        // tt9 1x1 is already marked here.
        assertEquals(setOf("tt2", "tt9"), plan.watched.map { it.contentId }.toSet())
        assertEquals(1, plan.watchedSkipped)

        val (after, marked, resumed) = TrackingImportSnapshots.intoProgress(here, plan.watched, plan.progress)
        assertEquals(2, marked)
        assertEquals(1, resumed)
        assertEquals(listOf("tt9:1:1", "tt2", "tt9:1:2"), after.watched)
        // Trakt's newer point replaces this device's older one, as a percentage.
        assertEquals(40f, after.entries.single().remotePercent)
        assertEquals(500, after.entries.single().lastWatched)
    }

    @Test
    fun thisDevicesProgressReadsItsOwnMarksAndPointsOnly() {
        val here = ProgressFile(
            entries = listOf(entry("tt1", at = 100), entry("tt3", at = 200, source = "trakt"), entry("tt4", at = 50, position = 2_990_000)),
            watched = listOf("tt2", "tt9:2:3", "kitsu:1:1"),
            finished = listOf(FinishedTitle("tt2", "movie", "Two", 42))
        )
        val snapshot = TrackingImportSnapshots.fromProgress(here)
        assertEquals(listOf("tt1"), snapshot.inProgress.map { it.contentId })
        assertEquals(listOf("tt2" to null, "tt9" to 2), snapshot.watched.map { it.contentId to it.season })
        assertEquals(42, snapshot.watched.first().watchedAt)
        assertTrue(TrackingImportSnapshots.trackedItem(snapshot.watched.last())!!.isEpisode)
    }
}
