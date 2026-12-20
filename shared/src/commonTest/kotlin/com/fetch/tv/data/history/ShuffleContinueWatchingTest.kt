package com.fetch.tv.data.history

import com.fetch.tv.domain.model.ContinueWatchingSortMode
import com.fetch.tv.domain.model.Video
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** Continue Watching for shows that shuffle, as the Android TV's Home has it (#1639). */
class ShuffleContinueWatchingTest {

    private fun caught(id: String, last: String, at: Long, type: String = "series") =
        CaughtUpShow(id, type, "Show $id", poster = "p-$id", lastVideoId = last, at = at)

    private fun video(id: String, season: Int, episode: Int, released: String? = "2020-01-01") =
        Video(id, "Episode $episode", released, "still-$id", season = season, episode = episode, overview = null)

    @Test
    fun aCaughtUpShowThatShufflesStaysInContinueWatching() {
        val file = ProgressFile(
            entries = listOf(ProgressEntry("tt9", "movie", "Film", videoId = "tt9", positionMs = 500, durationMs = 1000, lastWatched = 100)),
            caughtUp = listOf(caught("tt1", "tt1:3:10", at = 200), caught("tt2", "tt2:1:5", at = 300))
        )

        val cards = ShuffleContinueWatching.caughtUpCards(file, shuffling = setOf("tt1"), cutoffMs = 0) { 0L }

        val card = cards.single()
        assertEquals("tt1", card.contentId)
        assertTrue(card.upNext)
        assertEquals(3, card.season)
        assertEquals(10, card.episode)
        assertEquals(200L, card.lastWatched)
        assertEquals("p-tt1", card.poster)
        // Only what shows: newest first among the rest, and the file itself is left as it was.
        val shown = ShuffleContinueWatching.withCards(file, cards)
        assertEquals(listOf("tt1", "tt9"), WatchHistory.continueWatching(shown).map { it.contentId })
        assertEquals(listOf("tt9"), WatchHistory.continueWatching(file).map { it.contentId })
    }

    @Test
    fun noCardOutsideTheWindowAfterARemovalOrBesideAnEntry() {
        val file = ProgressFile(
            entries = listOf(ProgressEntry("tt3", "series", "Three", videoId = "tt3:1:1", positionMs = 0, durationMs = 0, lastWatched = 50, hidden = true)),
            caughtUp = listOf(
                caught("tt1", "tt1:1:2", at = 100),
                caught("tt2", "tt2:1:2", at = 300),
                caught("tt3", "tt3:1:1", at = 300),
                caught("tt4", "tt4:0:1", at = 300),
                caught("kitsu:7", "kitsu:7:3", at = 300)
            )
        )
        val shuffling = setOf("tt1", "tt2", "tt3", "tt4", "kitsu:7")

        // tt1 is older than the window; tt3 has an entry (removed from Continue Watching); tt4's
        // last is a special; kitsu:7:3 names no season.
        assertEquals(listOf("tt2"), ShuffleContinueWatching.caughtUpCards(file, shuffling, cutoffMs = 200) { 0L }.map { it.contentId })
        // Removed at 300: gone until it is watched again.
        assertTrue(ShuffleContinueWatching.caughtUpCards(file, shuffling, cutoffMs = 200) { if (it == "tt2") 300L else 0L }.isEmpty())
        val watchedAgain = file.copy(caughtUp = file.caughtUp.map { if (it.contentId == "tt2") it.copy(at = 400) else it })
        assertEquals(listOf("tt2"), ShuffleContinueWatching.caughtUpCards(watchedAgain, shuffling, cutoffMs = 200) { if (it == "tt2") 300L else 0L }.map { it.contentId })
        // A show that doesn't shuffle leaves when it's caught up, as before.
        assertTrue(ShuffleContinueWatching.caughtUpCards(file, emptySet(), cutoffMs = 0) { 0L }.isEmpty())
    }

    @Test
    fun homesPickTakesTheNextUpCardsPlaceAndHasAired() {
        val upcoming = ProgressEntry(
            "tt1", "series", "One", videoId = "tt1:2:1", season = 2, episode = 1, episodeTitle = "New",
            positionMs = 0, durationMs = 0, lastWatched = 10, upNext = true, airDate = "2099-01-01"
        )
        val today = LocalDate(2026, 12, 20)
        assertTrue(WatchHistory.isUpcoming(upcoming, today))

        val picked = ShuffleContinueWatching.withPick(upcoming, video("tt1:1:4", 1, 4))

        assertEquals("tt1:1:4", picked.videoId)
        assertEquals(1, picked.season)
        assertEquals(4, picked.episode)
        assertEquals("Episode 4", picked.episodeTitle)
        assertEquals("still-tt1:1:4", picked.episodeThumbnail)
        assertNull(picked.airDate)
        assertFalse(WatchHistory.isUpcoming(picked, today))
        // So it shows in Continue Watching even with unaired Next Up turned off or split out.
        val rows = WatchHistory.continueWatchingRows(ProgressFile(entries = listOf(picked)), today, showUnaired = false, ContinueWatchingSortMode.SPLIT_UPCOMING)
        assertEquals(listOf("tt1:1:4"), rows.first.map { it.videoId })
    }

    @Test
    fun watchedEpisodesAreReadBySeasonAndEpisode() {
        val videos = listOf(video("tt1:1:1", 1, 1), video("tt1:1:2", 1, 2), Video("tt1:x", "Extra", null, null, season = null, episode = null, overview = null))
        assertEquals(setOf(1 to 2), ShuffleContinueWatching.watchedEpisodes(videos, setOf("tt1:1:2", "tt1:x")))
    }

    @Test
    fun seasonAndEpisodeComeAfterTheTitlesId() {
        assertEquals(2 to 3, ShuffleContinueWatching.seasonEpisodeOf("tt1:2:3"))
        assertEquals(2 to 3, ShuffleContinueWatching.seasonEpisodeOf("tmdb:42:2:3"))
        assertNull(ShuffleContinueWatching.seasonEpisodeOf("kitsu:7:3"))
        assertNull(ShuffleContinueWatching.seasonEpisodeOf("tt1"))
    }

    @Test
    fun aRemovedShuffleCardStaysGoneWhenANewEpisodeMakesARealNextUp() {
        // Caught up at 100, card removed at 200; a new episode is then listed, so the history
        // makes a real Next Up with the caught-up time.
        val next = ProgressEntry("tt1", "series", "One", videoId = "tt1:2:1", season = 2, episode = 1, positionMs = 0, durationMs = 0, lastWatched = 100, upNext = true)
        val other = ProgressEntry("tt5", "series", "Five", videoId = "tt5:1:2", season = 1, episode = 2, positionMs = 0, durationMs = 0, lastWatched = 150, upNext = true)
        val file = ProgressFile(entries = listOf(next, other))
        val removedAt = { id: String -> if (id == "tt1") 200L else 0L }

        val shown = ShuffleContinueWatching.withoutRemoved(file, setOf("tt1", "tt5"), removedAt)
        assertEquals(listOf("tt5"), shown.entries.map { it.contentId })
        // A show that doesn't shuffle keeps its own rules.
        assertEquals(file, ShuffleContinueWatching.withoutRemoved(file, setOf("tt5"), removedAt))
        // Watched again after the removal: it shows again.
        val watchedAgain = file.copy(entries = listOf(next.copy(lastWatched = 300), other))
        assertEquals(listOf("tt1", "tt5"), ShuffleContinueWatching.withoutRemoved(watchedAgain, setOf("tt1", "tt5"), removedAt).entries.map { it.contentId })
    }
}
