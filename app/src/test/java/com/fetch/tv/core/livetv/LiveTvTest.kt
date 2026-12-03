package com.fetch.tv.core.livetv

import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.ui.screens.livetv.LiveTvGuideWindow
import com.fetch.tv.ui.screens.player.LivePlaybackUiPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live TV sources, the guide window and live marking (#660). */
class LiveTvTest {
    private fun catalog(type: String, id: String, vararg extra: CatalogExtra) =
        CatalogDescriptor(type = ContentType.fromString(type), rawType = type, id = id, name = id, extra = extra.toList())

    private fun addon(id: String, enabled: Boolean = true, vararg catalogs: CatalogDescriptor) = Addon(
        id = id,
        name = id,
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://$id.example",
        catalogs = catalogs.toList(),
        types = emptyList(),
        resources = emptyList(),
        enabled = enabled
    )

    @Test
    fun `only browsable tv catalogs of enabled addons are Live TV sources`() {
        val sources = LiveTvRepository.liveCatalogs(
            listOf(
                addon(
                    "iptv",
                    true,
                    catalog("tv", "channels", CatalogExtra("skip")),
                    catalog("tv", "by-genre", CatalogExtra("genre", isRequired = true)),
                    catalog("tv", "find", CatalogExtra("search", isRequired = true)),
                    catalog("movie", "films")
                ),
                addon("off", false, catalog("tv", "channels")),
                addon("cinemeta", true, catalog("series", "top"), catalog("channel", "youtube"))
            )
        )
        assertEquals(listOf("iptv/channels"), sources.map { "${it.addon.id}/${it.catalog.id}" })
    }

    @Test
    fun `a catalog that needs a genre is a source when it lists the genres to pick from`() {
        val sources = LiveTvRepository.liveCatalogs(
            listOf(addon("iptv", true, catalog("tv", "by-country", CatalogExtra("genre", isRequired = true, options = listOf("UK", "US")))))
        )
        assertEquals(listOf("by-country"), sources.map { it.catalog.id })
        assertEquals(listOf("UK", "US"), sources.single().genreOptions)
        assertTrue(sources.single().genreRequired)
    }

    @Test
    fun `the guide window starts on the half hour and shows what overlaps it`() {
        val halfHour = LiveTvGuideWindow.SLOT_MS
        val start = LiveTvGuideWindow.startFor(10 * halfHour + 123_456L)
        assertEquals(10 * halfHour, start)
        val programs = listOf(
            LiveTvProgram("c", "Before", start - 2 * halfHour, start),
            LiveTvProgram("c", "Later", start + 2 * halfHour, start + 3 * halfHour),
            LiveTvProgram("c", "Now", start - halfHour, start + halfHour),
            LiveTvProgram("c", "After", start + LiveTvGuideWindow.WIDTH_MS, start + LiveTvGuideWindow.WIDTH_MS + halfHour)
        )
        assertEquals(listOf("Now", "Later"), LiveTvGuideWindow.visible(programs, start).map { it.title })
    }

    @Test
    fun `a channel opened from the guide is live whatever its type`() {
        assertFalse(LivePlaybackUiPolicy.isLiveContent("tv", "iptv:bbc1"))
        LiveTvChannels.markLive("iptv:bbc1")
        assertTrue(LivePlaybackUiPolicy.isLiveContent("tv", "iptv:bbc1"))
        assertTrue(LivePlaybackUiPolicy.isLivePlayback(playerReportsLive = false, contentType = "tv", contentId = "iptv:bbc1"))
        // "tv" alone is still Fetch's series synonym, so a TMDB show isn't live.
        assertFalse(LivePlaybackUiPolicy.isLiveContent("tv", "tmdb:1399"))
        assertTrue(LivePlaybackUiPolicy.isLiveContent("channel", null))
    }

    @Test
    fun `a tv channel handed to the player from anywhere is marked live, a tv episode is not`() {
        LiveTvChannels.markIfLiveChannel("tv", "iptv:cnn", "iptv:cnn-hd", season = null, episode = null)
        assertTrue(LivePlaybackUiPolicy.isLiveContent("tv", "iptv:cnn"))
        assertTrue(LiveTvChannels.isLiveChannel("iptv:cnn-hd"))

        // A TMDB show uses "tv" too, but always plays an episode.
        LiveTvChannels.markIfLiveChannel("tv", "tmdb:1400", "tmdb:1400:1:2", season = 1, episode = 2)
        assertFalse(LivePlaybackUiPolicy.isLiveContent("tv", "tmdb:1400"))
        LiveTvChannels.markIfLiveChannel("movie", "tt0111161", "tt0111161", season = null, episode = null)
        assertFalse(LivePlaybackUiPolicy.isLiveContent("movie", "tt0111161"))
    }

    @Test
    fun `the live ids are capped, keeping the most recently used`() {
        LiveTvChannels.clearForTest()
        LiveTvChannels.markLive("iptv:first")
        repeat(LiveTvChannels.MAX_IDS - 1) { LiveTvChannels.markLive("iptv:filler$it") }
        // Looking the first channel up again keeps it; the oldest filler goes instead.
        assertTrue(LiveTvChannels.isLiveChannel("iptv:first"))
        LiveTvChannels.markLive("iptv:new")
        assertTrue(LiveTvChannels.isLiveChannel("iptv:first"))
        assertTrue(LiveTvChannels.isLiveChannel("iptv:new"))
        assertFalse(LiveTvChannels.isLiveChannel("iptv:filler0"))
        LiveTvChannels.clearForTest()
    }
}
