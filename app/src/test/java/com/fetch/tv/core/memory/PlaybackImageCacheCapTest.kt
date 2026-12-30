package com.fetch.tv.core.memory

import coil3.ColorImage
import coil3.memory.MemoryCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackImageCacheCapTest {

    private val cache = MemoryCache.Builder()
        .maxSizeBytes(100L)
        .weakReferencesEnabled(false)
        .build()
    private val cap = PlaybackImageCacheCap(cappedBytes = 30L) { cache }

    private fun put(name: String) {
        cache[MemoryCache.Key(name)] = MemoryCache.Value(ColorImage(size = 10L))
    }

    @Test
    fun openingAPlayerDropsTheOldestArtworkAndKeepsTheNewest() {
        repeat(10) { put("poster$it") }
        assertEquals(100L, cache.size)

        cap.acquire("player")

        assertEquals(30L, cache.size)
        assertNotNull(cache[MemoryCache.Key("poster9")])
    }

    @Test
    fun theCacheCannotGrowBackDuringPlayback() {
        cap.acquire("player")
        repeat(10) { put("thumbnail$it") }
        assertEquals(30L, cache.size)
    }

    @Test
    fun closingThePlayerRestoresTheFullSize() {
        cap.acquire("player")
        cap.release("player")
        assertEquals(100L, cache.maxSize)
    }

    @Test
    fun theCapHoldsUntilTheLastOverlappingPlayerCloses() {
        cap.acquire("episode1")
        cap.acquire("episode2")
        cap.release("episode1")
        assertEquals(30L, cache.maxSize)
        cap.release("episode2")
        assertEquals(100L, cache.maxSize)
    }

    @Test
    fun aRepeatedOrUnknownReleaseChangesNothing() {
        cap.acquire("player")
        cap.release("stranger")
        assertEquals(30L, cache.maxSize)
        cap.release("player")
        cap.release("player")
        assertEquals(100L, cache.maxSize)
    }

    @Test
    fun aCacheAlreadyBelowTheCapIsLeftAlone() {
        val roomy = PlaybackImageCacheCap(cappedBytes = 500L) { cache }
        roomy.acquire("player")
        assertEquals(100L, cache.maxSize)
        roomy.release("player")
        assertEquals(100L, cache.maxSize)
    }

    @Test
    fun onlyDevicesUpToThreeGigabytesAreCapped() {
        val gb = 1024L * 1024L * 1024L
        assertTrue(PlaybackImageCacheCap.appliesTo(gb))
        assertTrue(PlaybackImageCacheCap.appliesTo(3 * gb))
        assertFalse(PlaybackImageCacheCap.appliesTo(4 * gb))
    }
}
