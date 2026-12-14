package com.fetch.tv.data.website

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An unmark made on this TV that hasn't reached the website stays on screen through the
 * website's reads until it lands, instead of the next poll marking the title again (#1523).
 */
class FetchWebsitePendingUnwatchesTest {

    private val now = 1_700_000_000_000L
    private val episode = FetchWebsiteTarget("tt0000001", 1, 2)
    private val movie = FetchWebsiteTarget("tt0000009", null, null)

    private fun at(ms: Long) = Instant.ofEpochMilli(ms).toString()

    private fun read(slot: Int = 2, episodeAt: Long? = now - 86_400_000L, movieAt: Long? = now - 86_400_000L) =
        FetchWebsiteTrackingSnapshot(
            slot = slot,
            websiteProfileId = "p",
            watchState = WebsiteWatchState(
                movies = listOfNotNull(movieAt?.let { WebsiteWatchedMovie("tt0000009", at(it)) }),
                episodes = listOfNotNull(episodeAt?.let { WebsiteWatchedEpisode("tt0000001", 1, 2, at(it)) })
            )
        )

    @Test
    fun `a title the website still has watched stays unmarked on this slot`() {
        val pending = PendingWebsiteUnwatches()
        pending.add(slot = 2, target = episode, removedAtMs = now, nowMs = now)
        pending.add(slot = 2, target = movie, removedAtMs = now, nowMs = now)

        val shown = pending.applyTo(read(), now + 60_000)

        assertTrue(shown.watchState.episodes.isEmpty())
        assertTrue(shown.watchState.movies.isEmpty())
        // Again on the next read: it is kept until the website has it.
        assertTrue(pending.applyTo(read(), now + 120_000).watchState.episodes.isEmpty())
    }

    @Test
    fun `another slot's read is left alone`() {
        val pending = PendingWebsiteUnwatches()
        pending.add(slot = 3, target = episode, removedAtMs = now, nowMs = now)

        assertEquals(1, pending.applyTo(read(slot = 2), now).watchState.episodes.size)
    }

    @Test
    fun `it ends once the website has it unmarked`() {
        val pending = PendingWebsiteUnwatches()
        pending.add(slot = 2, target = episode, removedAtMs = now, nowMs = now)

        pending.applyTo(read(episodeAt = null), now + 60_000)

        // A later mark made on the website shows again.
        assertEquals(1, pending.applyTo(read(episodeAt = now + 120_000), now + 180_000).watchState.episodes.size)
    }

    @Test
    fun `a watch made after the unmark wins`() {
        val pending = PendingWebsiteUnwatches()
        pending.add(slot = 2, target = episode, removedAtMs = now, nowMs = now)
        val markedAgain = now + PendingWebsiteWatches.DEFAULT_CLOCK_SKEW_MS + 60_000

        assertEquals(1, pending.applyTo(read(episodeAt = markedAgain), markedAgain).watchState.episodes.size)
    }

    @Test
    fun `it expires unless held again`() {
        val pending = PendingWebsiteUnwatches(ttlMs = 1_000)
        pending.add(slot = 2, target = episode, removedAtMs = now, nowMs = now)

        assertEquals(1, pending.applyTo(read(), now + 1_000).watchState.episodes.size)
    }
}
