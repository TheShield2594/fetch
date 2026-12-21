package com.fetch.tv.kit

import com.fetch.tv.data.history.CaughtUpShow
import com.fetch.tv.data.history.FinishedTitle
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import kotlin.test.Test
import kotlin.test.assertEquals

class LibraryTest {

    private fun item(id: String, type: String = "movie", name: String = id, year: Int = 0, addedAt: Long = 0, watched: Boolean = false) =
        LibraryItemSummary(id, type, name, null, year, addedAt, watched)

    private val items = listOf(
        item("tt1", name = "beta", year = 2001, addedAt = 30),
        item("tt2", type = "series", name = "Alpha", year = 2010, addedAt = 10, watched = true),
        item("tt3", name = "gamma", addedAt = 20),
        item("tt4", type = "series", name = "Delta", year = 1999)
    )

    @Test
    fun `the list's own order is kept by default - and types and watched filter it`() {
        assertEquals(listOf("tt1", "tt2", "tt3", "tt4"), arrangeLibrary(items, "all", LibrarySorts.DEFAULT, "all").map { it.id })
        assertEquals(listOf("tt1", "tt3"), arrangeLibrary(items, "movie", LibrarySorts.DEFAULT, "all").map { it.id })
        assertEquals(listOf("tt2", "tt4"), arrangeLibrary(items, "series", LibrarySorts.DEFAULT, "all").map { it.id })
        assertEquals(listOf("tt2"), arrangeLibrary(items, "all", LibrarySorts.DEFAULT, "watched").map { it.id })
        assertEquals(listOf("tt1", "tt3", "tt4"), arrangeLibrary(items, "all", LibrarySorts.DEFAULT, "unwatched").map { it.id })
    }

    @Test
    fun `sorts put titles without a date or year last whichever way round`() {
        assertEquals(listOf("tt1", "tt3", "tt2", "tt4"), arrangeLibrary(items, "all", LibrarySorts.ADDED_DESC, "all").map { it.id })
        assertEquals(listOf("tt2", "tt3", "tt1", "tt4"), arrangeLibrary(items, "all", LibrarySorts.ADDED_ASC, "all").map { it.id })
        assertEquals(listOf("tt2", "tt1", "tt4", "tt3"), arrangeLibrary(items, "all", LibrarySorts.RELEASED_DESC, "all").map { it.id })
        assertEquals(listOf("tt4", "tt1", "tt2", "tt3"), arrangeLibrary(items, "all", LibrarySorts.RELEASED_ASC, "all").map { it.id })
        assertEquals(listOf("tt2", "tt1", "tt4", "tt3"), arrangeLibrary(items, "all", LibrarySorts.TITLE_ASC, "all").map { it.id })
        assertEquals(listOf("tt3", "tt4", "tt1", "tt2"), arrangeLibrary(items, "all", LibrarySorts.TITLE_DESC, "all").map { it.id })
    }

    @Test
    fun `the watch history lists each title once - newest first - without hidden ones`() {
        val progress = ProgressFile(
            entries = listOf(
                ProgressEntry("tt5", "series", "Show", videoId = "tt5:1:2", positionMs = 1, durationMs = 10, lastWatched = 50),
                ProgressEntry("tt6", "movie", "Hidden", videoId = "tt6", positionMs = 1, durationMs = 10, lastWatched = 70, hidden = true)
            ),
            watched = listOf("tt7"),
            finished = listOf(FinishedTitle("tt7", "movie", "Movie", at = 60), FinishedTitle("tt5", "series", "Show", at = 40)),
            caughtUp = listOf(CaughtUpShow("tt5", "series", "Show", lastVideoId = "tt5:1:2", at = 40))
        )
        val history = watchHistory(progress) { null }
        assertEquals(listOf("tt7", "tt5"), history.map { it.id })
        assertEquals(listOf(true, true), history.map { it.watched })
    }

    @Test
    fun `in progress lists what was started and not finished - once per title at its latest play`() {
        val progress = ProgressFile(
            entries = listOf(
                ProgressEntry("tt5", "series", "Show", videoId = "tt5:1:2", season = 1, episode = 2, positionMs = 30, durationMs = 120, lastWatched = 50),
                ProgressEntry("tt5", "series", "Show", videoId = "tt5:1:1", season = 1, episode = 1, positionMs = 90, durationMs = 100, lastWatched = 20),
                ProgressEntry("tt6", "movie", "Hidden", videoId = "tt6", positionMs = 1, durationMs = 10, lastWatched = 70, hidden = true),
                ProgressEntry("tt8", "series", "Next", videoId = "tt8:2:1", positionMs = 0, durationMs = 0, lastWatched = 80, upNext = true),
                ProgressEntry("tt9", "movie", "Trakt", videoId = "tt9", positionMs = 0, durationMs = 0, lastWatched = 60, remotePercent = 40f)
            )
        )
        val items = inProgressItems(progress) { "poster-$it" }
        assertEquals(listOf("tt9", "tt5"), items.map { it.id })
        assertEquals(listOf(0.4, 0.25), items.map { it.progress })
        assertEquals(1 to 2, items[1].season to items[1].episode)
        assertEquals("poster-tt9", items[0].poster)
    }
}
