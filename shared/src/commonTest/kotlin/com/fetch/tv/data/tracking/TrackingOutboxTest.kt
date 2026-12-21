package com.fetch.tv.data.tracking

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrackingOutboxTest {
    private fun play(id: String, provider: String = "anilist", episode: Int = 1, at: Long = 1_000L) =
        OutboxEntry(id, provider, OutboxKind.PLAY, "kitsu:1", "series", season = 1, episode = episode, atMs = at)

    private fun forget(id: String, provider: String = "trakt") =
        OutboxEntry(id, provider, OutboxKind.FORGET, "tt1", "series", imdbId = "tt1", atMs = 1_000L)

    @Test
    fun aSecondFailureOfTheSameWriteReplacesTheFirst() {
        var entries = TrackingOutbox.keep(emptyList(), play("a"))
        entries = TrackingOutbox.keep(entries, play("b"))
        assertEquals(listOf("b"), entries.map { it.id })
        // Another episode, another service or a removal of the title are writes of their own.
        entries = TrackingOutbox.keep(entries, play("c", episode = 2))
        entries = TrackingOutbox.keep(entries, play("d", provider = "mal"))
        entries = TrackingOutbox.keep(entries, forget("e", provider = "anilist").copy(contentId = "kitsu:1"))
        assertEquals(listOf("b", "c", "d", "e"), entries.map { it.id })
    }

    @Test
    fun theOutboxKeepsTheNewestWhenFull() {
        var entries = emptyList<OutboxEntry>()
        repeat(TrackingOutbox.MAX_ENTRIES + 5) { entries = TrackingOutbox.keep(entries, play("p$it", episode = it)) }
        assertEquals(TrackingOutbox.MAX_ENTRIES, entries.size)
        assertEquals("p5", entries.first().id)
    }

    @Test
    fun failuresWithinAnHourCountOnce() {
        val start = 10_000_000L
        var entries = listOf(play("a"))
        entries = TrackingOutbox.after(entries, entries[0], OutboxOutcome.FAILED, start)
        assertEquals(1, entries[0].attempts)
        entries = TrackingOutbox.after(entries, entries[0], OutboxOutcome.FAILED, start + TrackingOutbox.RETRY_INTERVAL_MS)
        assertEquals(1, entries[0].attempts)
        entries = TrackingOutbox.after(entries, entries[0], OutboxOutcome.FAILED, start + TrackingOutbox.ATTEMPT_SPACING_MS)
        assertEquals(2, entries[0].attempts)
        // A signed-out service: it waits, and nothing counts.
        entries = TrackingOutbox.after(entries, entries[0], OutboxOutcome.WAITING, start + 10 * TrackingOutbox.ATTEMPT_SPACING_MS)
        assertEquals(2, entries[0].attempts)
    }

    @Test
    fun sentOrDroppedLeaves() {
        val entries = listOf(play("a"), forget("b"))
        assertEquals(listOf("b"), TrackingOutbox.after(entries, entries[0], OutboxOutcome.SENT, 0L).map { it.id })
        assertEquals(listOf("a"), TrackingOutbox.after(entries, entries[1], OutboxOutcome.DROPPED, 0L).map { it.id })
    }

    @Test
    fun onlyAgeAndAttemptsGiveUp() {
        val kept = play("a").copy(keptAtMs = 0L, atMs = 0L)
        assertFalse(TrackingOutbox.expired(kept, TrackingOutbox.MAX_AGE_MS))
        assertTrue(TrackingOutbox.expired(kept, TrackingOutbox.MAX_AGE_MS + 1))
        assertTrue(TrackingOutbox.expired(kept.copy(attempts = TrackingOutbox.MAX_ATTEMPTS), 1L))
        // The age counts from when it was kept, not when it was watched.
        val old = play("b", at = 0L).copy(keptAtMs = TrackingOutbox.MAX_AGE_MS)
        assertFalse(TrackingOutbox.expired(old, TrackingOutbox.MAX_AGE_MS + 1))
    }

    @Test
    fun theOutboxSurvivesARestart() {
        val entries = listOf(play("a").copy(attempts = 3, account = "sean"), forget("b"))
        assertEquals(entries, TrackingOutbox.decode(TrackingOutbox.encode(entries)))
        assertEquals(emptyList(), TrackingOutbox.decode(null))
        assertEquals(emptyList(), TrackingOutbox.decode("not json"))
    }
}
