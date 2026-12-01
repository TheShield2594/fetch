package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The next-episode pick made ahead is only reused for the same episode, inputs and while fresh (#944). */
class NextEpisodePickCacheTest {

    private var now = 0L
    private val cache = NextEpisodePickCache<String>(nowMs = { now }, ttlMs = 60_000L)

    private fun inputs(
        settings: PlayerSettings = PlayerSettings(),
        addons: List<String> = listOf("Torrentio", "Comet"),
        bingeGroup: String? = "torrentio|1080p|WEB",
        nextFilename: String? = "Show.S01E02.1080p.WEB.mkv",
    ) = NextEpisodeSelectionInputs.from(
        settings = settings,
        installedAddonOrder = addons,
        preferredServerNames = emptySet(),
        bingeGroup = bingeGroup,
        nextFilename = nextFilename,
        infoHash = null,
    )!!

    private fun key(videoId: String = "tt1:1:2", inputs: NextEpisodeSelectionInputs = inputs()) =
        NextEpisodePickKey(videoId, inputs)

    @Test
    fun `the same episode and inputs get the pick`() {
        cache.put(key(), "pick")
        assertEquals("pick", cache.peek(key()))
    }

    @Test
    fun `another episode misses and drops the pick`() {
        cache.put(key(videoId = "tt1:1:2"), "pick")
        assertNull(cache.peek(key(videoId = "tt1:1:3")))
        assertNull(cache.peek(key(videoId = "tt1:1:2")))
    }

    @Test
    fun `a changed addon set misses`() {
        cache.put(key(), "pick")
        assertNull(cache.peek(key(inputs = inputs(addons = listOf("Torrentio")))))
    }

    @Test
    fun `changed autoplay settings miss`() {
        cache.put(key(), "pick")
        val changed = PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM)
        assertNull(cache.peek(key(inputs = inputs(settings = changed))))
    }

    @Test
    fun `a changed timeout misses`() {
        cache.put(key(), "pick")
        assertNull(cache.peek(key(inputs = inputs(settings = PlayerSettings(streamAutoPlayTimeoutSeconds = 30)))))
    }

    @Test
    fun `a source switch on the playing episode misses`() {
        cache.put(key(), "pick")
        assertNull(
            cache.peek(
                key(inputs = inputs(bingeGroup = "comet|2160p|REMUX", nextFilename = "Show.S01E02.2160p.REMUX.mkv"))
            )
        )
    }

    @Test
    fun `a stale pick misses`() {
        cache.put(key(), "pick")
        now += 60_000L
        assertEquals("pick", cache.peek(key()))
        now += 1L
        assertNull(cache.peek(key()))
    }

    @Test
    fun `a taken pick is spent`() {
        cache.put(key(), "pick")
        assertEquals("pick", cache.take(key()))
        assertNull(cache.take(key()))
    }

    @Test
    fun `clear hands back the held pick for cancelling`() {
        cache.put(key(), "pick")
        assertEquals("pick", cache.clear())
        assertNull(cache.clear())
        assertNull(cache.peek(key()))
    }

    @Test
    fun `a new pick replaces the old one`() {
        cache.put(key(videoId = "tt1:1:2"), "old")
        cache.put(key(videoId = "tt1:1:3"), "new")
        assertNull(cache.peek(key(videoId = "tt1:1:2")))
        cache.put(key(videoId = "tt1:1:3"), "new")
        assertEquals("new", cache.peek(key(videoId = "tt1:1:3")))
    }

    @Test
    fun `the default lifetime stays under the stream search cache's`() {
        assertEquals(10 * 60 * 1_000L, NextEpisodePickCache.DEFAULT_TTL_MS)
    }
}
