package com.fetch.tv.core.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveStreamMemoryTest {
    @Test
    fun onlyLastingWebAddressesAreRemembered() {
        assertTrue(LiveStreamMemory.canRemember("https://user:pw@tv.example:8080/live/1.ts"))
        assertFalse(LiveStreamMemory.canRemember("rtsp://tv.example/1"))
        assertFalse(LiveStreamMemory.canRemember("http://127.0.0.1:11470/x"))
        assertFalse(LiveStreamMemory.canRemember("https://r1.googlevideo.com/x"))
    }

    @Test
    fun aHostThatKeepsFailingIsNotTriedFirstUntilOnePlays() {
        val memory = LiveStreamMemory()
        val url = "https://tv.example/1"
        memory.failed(url)
        assertTrue(memory.worthTrying(url))
        memory.failed("https://tv.example/2")
        assertFalse(memory.worthTrying(url))
        assertTrue(memory.worthTrying("https://other.example/1"))
        memory.played(url)
        assertTrue(memory.worthTrying(url))
    }

    @Test
    fun remindersToggleComeDueAndEnd() {
        val channel = LiveTvChannel("s", "v", "tv", "News")
        val show = LiveTvReminder.of(channel, LiveTvProgram(channel.key, "Six", 1_000, 2_000))
        val set = LiveTvReminder.toggled(emptyList(), show, nowMs = 0)
        assertEquals(listOf(show), set)
        assertNull(LiveTvReminder.due(set, 999))
        assertEquals(show, LiveTvReminder.due(set, 1_000))
        assertNull(LiveTvReminder.due(set, 2_000))
        assertEquals(1_000, LiveTvReminder.nextChangeMs(set, 0))
        assertEquals(emptyList(), LiveTvReminder.toggled(set, show, nowMs = 0))
        assertEquals(set, LiveTvReminder.decode(LiveTvReminder.encode(set)))
    }
}
