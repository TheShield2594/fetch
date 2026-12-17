package com.fetch.tv.kit

import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.mediaserver.client.ServerResume
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerResumeTest {

    private fun resume(season: Int?, episode: Int?, at: Long) = ServerResume(
        imdbId = "tt1", type = if (season == null) "movie" else "series", name = "One", season = season, episode = episode,
        episodeTitle = null, positionMs = 60_000, durationMs = 600_000, lastPlayedEpochMs = at, poster = null, backdrop = null
    )

    @Test
    fun `a server's episode resumes by its IMDb episode id - as on the desktop`() {
        val entry = resume(2, 5, 100).toProgressEntry("jellyfin")
        assertEquals("tt1:2:5", entry.videoId)
        assertEquals("jellyfin", entry.source)
        assertEquals("tt1", resume(null, null, 100).toProgressEntry("plex").videoId)
    }

    @Test
    fun `a newer server resume point wins and an older one doesn't`() {
        val local = ProgressEntry("tt1", "movie", "One", videoId = "tt1", positionMs = 5_000, durationMs = 600_000, lastWatched = 200)
        val file = ProgressFile(entries = listOf(local))
        val older = WatchHistory.mergeRemote(file, listOf(resume(null, null, 100).toProgressEntry("plex")), emptySet())
        assertEquals(5_000, older.entries.single().positionMs)
        val newer = WatchHistory.mergeRemote(file, listOf(resume(null, null, 300).toProgressEntry("plex")), emptySet())
        assertEquals(60_000, newer.entries.single().positionMs)
    }
}
