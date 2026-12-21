package com.fetch.tv.core.livetv

import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.StreamAutoPlayMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a live channel gets its stream (#1686). */
class LiveChannelStreamsTest {
    @After
    fun tearDown() {
        LiveChannelStreams.clearForTest()
        LiveTvChannels.clearForTest()
    }

    @Test
    fun `a channel is picked for whatever auto-play is set to`() {
        StreamAutoPlayMode.entries.forEach { mode ->
            val settings = PlayerSettings(
                streamAutoPlayMode = mode,
                streamAutoPlayRegex = "2160p",
                streamAutoPlaySelectedAddons = setOf("Other"),
                streamReuseLastLinkEnabled = true
            )
            val live = LiveChannelStreams.settingsFor(settings)
            assertEquals(StreamAutoPlayMode.FIRST_STREAM, live.streamAutoPlayMode)
            assertEquals("", live.streamAutoPlayRegex)
            assertTrue(live.streamAutoPlaySelectedAddons.isEmpty())
            assertFalse(live.streamReuseLastLinkEnabled)
        }
    }

    @Test
    fun `a channel is a tv title without an episode, or one the guide opened`() {
        assertTrue(LiveChannelStreams.isChannel("tv", "ch1", null, null))
        assertFalse(LiveChannelStreams.isChannel("tv", "show", 1, 2))
        assertFalse(LiveChannelStreams.isChannel("movie", "tt1", null, null))
        LiveTvChannels.markLive("ch2")
        assertTrue(LiveChannelStreams.isChannel("channel", "ch2", null, null))
    }

    @Test
    fun `each channel keeps its own stream`() {
        assertEquals(LiveChannelStreams.cacheKey("TV", "a"), LiveChannelStreams.cacheKey("tv", "a"))
        assertNotEquals(LiveChannelStreams.cacheKey("tv", "a"), LiveChannelStreams.cacheKey("tv", "b"))
    }

    @Test
    fun `only addresses that can be opened again are kept`() {
        assertTrue(LiveChannelStreams.canRemember("https://iptv.example/live/1.m3u8"))
        assertTrue(LiveChannelStreams.canRemember("http://192.168.1.5:8080/live/1.ts"))
        assertFalse(LiveChannelStreams.canRemember("https://rr1---sn.googlevideo.com/videoplayback"))
        assertFalse(LiveChannelStreams.canRemember("http://127.0.0.1:11470/x"))
        assertFalse(LiveChannelStreams.canRemember("magnet:?xt=urn:btih:abc"))
    }

    @Test
    fun `a host whose kept streams keep failing is left alone until one plays`() {
        val url = "https://iptv.example/live/1.m3u8?token=a"
        assertTrue(LiveChannelStreams.worthTrying(url))
        LiveChannelStreams.onRememberedFailed(url)
        assertTrue(LiveChannelStreams.worthTrying(url))
        LiveChannelStreams.onRememberedFailed("https://iptv.example/live/2.m3u8")
        assertFalse(LiveChannelStreams.worthTrying(url))
        assertTrue(LiveChannelStreams.worthTrying("https://other.example/1.m3u8"))
        LiveChannelStreams.onRememberedPlayed(url)
        assertTrue(LiveChannelStreams.worthTrying(url))
    }
}
