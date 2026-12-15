package com.fetch.tv.data.website

import com.fetch.tv.core.util.epochMillisToIsoInstant
import com.fetch.tv.domain.model.WatchProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An episode finished on the TV moves Next Up on at once, and a read of the website that lands
 * before the stop scrobble has recorded the watch doesn't move it back.
 */
class PendingWebsiteWatchesTest {
    private val now = 1_800_000_000_000L

    private fun watched(episode: Int, atMs: Long) =
        WebsiteWatchedEpisode("tt0100100", 1, episode, epochMillisToIsoInstant(atMs), "Show")

    private fun read(vararg episodes: WebsiteWatchedEpisode, playback: List<WebsitePlayback> = emptyList(), slot: Int = 1) =
        FetchWebsiteTrackingSnapshot(slot, "p1", playback = playback, watchState = WebsiteWatchState(episodes = episodes.toList()), fetchedAtMs = now)

    private fun nextUpEpisode(snapshot: FetchWebsiteTrackingSnapshot): Pair<Int?, Int?>? =
        FetchWebsiteProgressProjection(snapshot).nextUp(preferFurthest = true).singleOrNull()?.let { it.season to it.episode }

    private val episode2 = FetchWebsiteTarget("tt0100100", 1, 2)

    @Test
    fun `a finished episode becomes the Next Up seed before the website records it`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)
        val stale = read(watched(1, now - 86_400_000L))

        assertEquals(1 to 2, nextUpEpisode(pending.applyTo(stale, now)))
        // Not once but on every read until the website has it.
        assertEquals(1 to 2, nextUpEpisode(pending.applyTo(stale, now + 30_000L)))
    }

    @Test
    fun `the finished episode's resume point goes with it`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)
        val paused = WebsitePlayback("pb1", "episode", "tt0100100", 1, 2, 85.0, pausedAt = epochMillisToIsoInstant(now - 60_000L))

        val applied = pending.applyTo(read(watched(1, now - 86_400_000L), playback = listOf(paused)), now)

        assertTrue(applied.playback.isEmpty())
        assertTrue(FetchWebsiteProgressProjection(applied).progress.isEmpty())
    }

    @Test
    fun `one read drops the shown and expired watches and keeps the rest`() {
        // applyTo removes entries while it walks them, so the map must allow that (ConcurrentMap).
        val pending = PendingWebsiteWatches(ttlMs = 10 * 60_000L)
        pending.add(1, episode2, now, "Show", null, now)
        pending.add(1, FetchWebsiteTarget("tt0100100", 1, 3), now - 3_600_000L, "Show", null, now - 3_600_000L)
        pending.add(1, FetchWebsiteTarget("tt0100100", 1, 4), now, "Show", null, now)

        pending.applyTo(read(watched(2, now + 1_000L)), now)

        val episodes = pending.applyTo(read(), now + 1_000L).watchState.episodes.map { it.episode }.sorted()
        assertEquals(listOf(4), episodes)
    }

    @Test
    fun `a read that shows the watch ends the wait`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)
        pending.applyTo(read(watched(1, now - 86_400_000L), watched(2, now + 1_000L)), now)

        // Unmarked on the website afterwards: the TV follows it rather than putting it back.
        val unmarked = read(watched(1, now - 86_400_000L))
        assertEquals(1 to 1, nextUpEpisode(pending.applyTo(unmarked, now + 5_000L)))
    }

    @Test
    fun `an older watch of the same episode doesn't count as this one`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)
        val rewatch = read(watched(2, now - 30L * 86_400_000L))

        val applied = pending.applyTo(rewatch, now)

        val seed = FetchWebsiteProgressProjection(applied).nextUp(preferFurthest = true).single()
        assertEquals(now, seed.lastWatched)
    }

    @Test
    fun `a watch the website never takes stops showing once it expires`() {
        val pending = PendingWebsiteWatches(ttlMs = 60_000L)
        pending.add(1, episode2, now, "Show", null, now)
        val stale = read(watched(1, now - 86_400_000L))

        assertEquals(1 to 1, nextUpEpisode(pending.applyTo(stale, now + 60_000L)))
        assertEquals(1 to 1, nextUpEpisode(pending.applyTo(stale, now + 1_000L)))
    }

    @Test
    fun `a watch taken back is not put back`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)
        pending.clear(1, listOf(episode2))

        assertEquals(1 to 1, nextUpEpisode(pending.applyTo(read(watched(1, now - 86_400_000L)), now)))
    }

    @Test
    fun `another profile's read is left alone - and keeps the watch for its own`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, episode2, now, "Show", null, now)

        val other = pending.applyTo(read(watched(1, now - 86_400_000L), slot = 2), now)
        assertEquals(1 to 1, nextUpEpisode(other))
        assertEquals(1 to 2, nextUpEpisode(pending.applyTo(read(watched(1, now - 86_400_000L)), now)))
    }

    @Test
    fun `a film counts as a pending watch too`() {
        val pending = PendingWebsiteWatches()
        pending.add(1, FetchWebsiteTarget("tt0200200", null, null), now, "Film", null, now)

        val applied = pending.applyTo(read(), now)

        assertTrue(FetchWebsiteProgressProjection(applied).isWatched("tt0200200", null, null))
    }

    @Test
    fun `a finished progress names the website title it will be watched under`() {
        fun progress(contentId: String, type: String, season: Int?, episode: Int?) = WatchProgress(
            contentId = contentId, contentType = type, name = "x", poster = null, backdrop = null, logo = null,
            videoId = contentId, season = season, episode = episode, episodeTitle = null,
            position = 100L, duration = 100L, lastWatched = now
        )
        assertEquals(FetchWebsiteTarget("tt0100100", 1, 2), progress("tt0100100", "series", 1, 2).websiteWatchedTarget())
        assertEquals(FetchWebsiteTarget("tt0200200", null, null), progress("tt0200200", "movie", null, null).websiteWatchedTarget())
        assertNull(progress("tt0100100", "series", null, null).websiteWatchedTarget())
        assertNull(progress("local-file-1", "movie", null, null).websiteWatchedTarget())
    }
}
