package com.fetch.tv.core.home

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadyRulesTest {
    private val hour = 60L * 60L * 1000L
    private val now = 1_000L * hour

    @Test
    fun `a cached pick is ready for a day - an uncached or older one isn't`() {
        assertTrue(ReadyRules.isReady(BestMatchPick(listOf("4K"), isCached = true, savedAtMs = now - 23 * hour), now))
        assertFalse(ReadyRules.isReady(BestMatchPick(listOf("4K"), isCached = true, savedAtMs = now - 25 * hour), now))
        assertFalse(ReadyRules.isReady(BestMatchPick(listOf("4K"), isCached = false, savedAtMs = now), now))
        // Saved "in the future" (a clock set back) doesn't count.
        assertFalse(ReadyRules.isReady(BestMatchPick(isCached = true, savedAtMs = now + hour), now))
    }

    @Test
    fun `an unchanged pick is saved again only after an hour - a changed one at once`() {
        val key = ReadyRules.key("Movie", "tt1")
        assertEquals("movie|tt1", key)
        val current = mapOf(key to BestMatchPick(listOf("4K"), true, now))
        assertNull(ReadyRules.merge(current, key, BestMatchPick(listOf("4K"), true, now + hour / 2)))
        assertNotNull(ReadyRules.merge(current, key, BestMatchPick(listOf("4K"), true, now + hour)))
        assertEquals(false, ReadyRules.merge(current, key, BestMatchPick(listOf("4K"), false, now + 1))?.get(key)?.isCached)
    }

    @Test
    fun `candidates skip titles confirmed or asked about in the last twelve hours - in order - at most six`() {
        val requests = (1..10).map { ReadyRules.Request("movie|$it", "movie", "$it") } + ReadyRules.Request("movie|1", "movie", "1")
        val picks = mapOf("movie|1" to BestMatchPick(isCached = true, savedAtMs = now - hour), "movie|2" to BestMatchPick(savedAtMs = now - 13 * hour))
        val attempts = mapOf("movie|3" to now - 2 * hour, "movie|4" to now - 20 * hour)
        val picked = ReadyRules.candidates(requests, picks, attempts, now)
        assertEquals(listOf("2", "4", "5", "6", "7", "8"), picked.map { it.videoId })
    }

    @Test
    fun `Ready tonight keeps ready movies not already in Continue Watching`() {
        val ready = setOf("movie|a", "movie|b")
        assertEquals(listOf("a"), ReadyRules.readyTonight(listOf("a", "b", "c"), { "movie|$it" }, ready, exceptKeys = setOf("movie|b")))
    }

    @Test
    fun `picks round-trip and unreadable text reads as none`() {
        val picks = mapOf("movie|tt1" to BestMatchPick(listOf("4K", "DV"), true, now))
        assertEquals(picks, ReadyRules.decode(ReadyRules.encode(picks)))
        assertEquals(emptyMap(), ReadyRules.decode("not json"))
        assertEquals(emptyMap(), ReadyRules.decode(null))
    }
}
