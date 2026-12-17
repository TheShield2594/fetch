package com.fetch.tv.core.player

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class EpisodeQueueTest {
    private fun item(video: String, content: String = "tt1", origin: EpisodeQueueOrigin = EpisodeQueueOrigin.MANUAL) =
        EpisodeQueueItem(contentId = content, contentType = "series", videoId = video, name = "Show", season = 1, episode = video.last().digitToInt(), origin = origin)

    @Test
    fun `adding keeps one entry per video - and adding by hand keeps an autoplay pick but stops it being replaced`() {
        var q = EpisodeQueue.added(emptyList(), item("tt1:1:1"))
        q = EpisodeQueue.added(q, item("tt1:1:1"))
        assertEquals(1, q.size)
        val seeded = EpisodeQueue.seeded(emptyList(), item("tt1:1:2"))
        assertEquals(EpisodeQueueOrigin.AUTOPLAY, seeded.single().origin)
        assertEquals(EpisodeQueueOrigin.MANUAL, EpisodeQueue.added(seeded, item("tt1:1:2")).single().origin)
    }

    @Test
    fun `autoplay's seed goes first and replaces its older pick for the show`() {
        val q = listOf(item("tt9:1:1", content = "tt9"), item("tt1:1:2", origin = EpisodeQueueOrigin.AUTOPLAY))
        val next = EpisodeQueue.seeded(q, item("tt1:1:3"))
        assertEquals(listOf("tt1:1:3", "tt9:1:1"), next.map { it.videoId })
    }

    @Test
    fun `moving - removing and undo`() {
        val q = listOf(item("a1"), item("b2"), item("c3"))
        assertEquals(listOf("b2", "a1", "c3"), EpisodeQueue.moved(q, "b2", up = true).map { it.videoId })
        assertEquals(q, EpisodeQueue.moved(q, "a1", up = true))
        val removed = EpisodeQueue.removed(q, "b2")
        assertEquals(q, EpisodeQueue.restored(removed, q[1], 1))
        assertEquals(listOf("a1", "c3"), EpisodeQueue.upcoming(q, "b2").map { it.videoId })
    }

    @Test
    fun `reads and writes the TV's JSON`() {
        val tv = """[{"contentId":"tt1","contentType":"series","videoId":"tt1:1:2","name":"Show","season":1,"episode":2,"poster":"p","origin":"AUTOPLAY","addedAtMs":5},
            {"contentId":"","videoId":"x"},{"contentId":"tt2","contentType":"movie","videoId":"tt2","name":"Film","origin":"WHAT"},
            {"contentId":"tt2","contentType":"movie","videoId":"tt2","name":"Again"}]"""
        val items = EpisodeQueue.decode(tv)
        assertEquals(listOf("tt1:1:2", "tt2"), items.map { it.videoId })
        assertEquals(EpisodeQueueOrigin.AUTOPLAY, items[0].origin)
        assertEquals(EpisodeQueueOrigin.MANUAL, items[1].origin)
        assertEquals(items, EpisodeQueue.decode(EpisodeQueue.encode(items)))
        val encoded = EpisodeQueue.encode(items)
        assertTrue(!encoded.contains("null"), "absent fields aren't written as null")
        assertTrue(EpisodeQueue.decode("not json").isEmpty())
        assertEquals("S1 E2", items[0].subtitle)
    }
}

class EpisodeQueueSettingsTest {
    @Test
    fun `the queue reads from and writes to the synced settings as the Android TV stores it`() {
        val item = EpisodeQueueItem(contentId = "tt1", contentType = "series", videoId = "tt1:2:5", name = "Show", season = 2, episode = 5, episodeTitle = "Five")
        val settings = EpisodeQueue.with(kotlinx.serialization.json.JsonObject(emptyMap()), listOf(item))
        assertEquals(listOf(item), EpisodeQueue.from(settings))
        assertEquals("S2 E5 · Five", EpisodeQueue.from(settings).single().subtitle)
        assertEquals(emptyList(), EpisodeQueue.from(kotlinx.serialization.json.JsonObject(emptyMap())))
    }
}
