package com.fetch.tv.core.player

import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerPlaybackTarget
import com.fetch.tv.domain.model.ProxyHeaders
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.domain.model.StreamBehaviorHints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StreamLinkMemoryTest {
    private val hour = 3_600_000L

    private fun stream(url: String?, group: String? = null, filename: String? = null) = Stream(
        name = "Addon 1080p",
        title = "Show.S01E02.1080p.WEB",
        description = null,
        url = url,
        ytId = null,
        infoHash = "abc",
        fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(notWebReady = null, bingeGroup = group, countryWhitelist = null, proxyHeaders = null, filename = filename),
        addonName = "Addon",
        addonLogo = null
    )

    @Test
    fun `a link that played is offered again until it is older than the cache hours`() {
        val memory = StreamLinkMemory("me").withLink("tt1:1:2", stream("https://cdn.example/a.mkv", "g"), nowMs = 10 * hour)
        val link = assertNotNull(memory.validLink("tt1:1:2", maxAgeHours = 24, nowMs = 33 * hour))
        assertEquals("https://cdn.example/a.mkv", link.url)
        assertEquals("g", link.toStream().behaviorHints?.bingeGroup)
        assertEquals("Addon", link.toStream().addonName)
        assertNull(memory.validLink("tt1:1:2", maxAgeHours = 24, nowMs = 35 * hour))
        assertNull(memory.validLink("tt1:1:3", maxAgeHours = 24, nowMs = 11 * hour))
    }

    @Test
    fun `a link keeps the id of the addon that gave it - and a replay keeps it too`() {
        val memory = StreamLinkMemory("me").withLink("m", stream("https://cdn.example/a.mkv"), nowMs = 0, addonId = "org.example.addon")
        val saved = StreamLinkMemory.decode(memory.encode(), "me")
        assertEquals("org.example.addon", saved.validLink("m", maxAgeHours = 24, nowMs = hour)?.addonId)
        // A link saved before the id was kept reads with none (and so isn't offered).
        val old = """{"owner":"me","links":{"m":{"url":"https://cdn.example/a.mkv","addonName":"Addon","savedAtMs":0}}}"""
        assertNull(StreamLinkMemory.decode(old, "me").validLink("m", maxAgeHours = 24, nowMs = hour)?.addonId)
    }

    @Test
    fun `a replayed link keeps the addon's audio correction and request headers`() {
        val played = stream("https://cdn.example/a.mkv").copy(
            behaviorHints = StreamBehaviorHints(
                notWebReady = null, bingeGroup = null, countryWhitelist = null,
                proxyHeaders = ProxyHeaders(request = mapOf("Referer" to "https://addon.example/"), response = null),
                audioDelayMs = 500
            )
        )
        val saved = StreamLinkMemory("me").withLink("m", played, nowMs = 0).encode()
        // Read back from the file, as the next session does.
        val hints = assertNotNull(StreamLinkMemory.decode(saved, "me").validLink("m", maxAgeHours = 24, nowMs = hour)).toStream().behaviorHints
        assertEquals(500, hints?.audioDelayMs)
        assertEquals(mapOf("Referer" to "https://addon.example/"), hints?.proxyHeaders?.request)
        // A link saved before these were kept reads with none.
        val old = """{"owner":"me","links":{"m":{"url":"https://cdn.example/a.mkv","savedAtMs":0}}}"""
        val oldHints = assertNotNull(StreamLinkMemory.decode(old, "me").validLink("m", maxAgeHours = 24, nowMs = hour)).toStream().behaviorHints
        assertNull(oldHints?.audioDelayMs)
        assertNull(oldHints?.proxyHeaders)
    }

    @Test
    fun `a replayed link keeps the age it had`() {
        val first = StreamLinkMemory("me").withLink("m", stream("https://cdn.example/a.mkv"), nowMs = 0)
        val replayed = first.withLink("m", stream("https://cdn.example/a.mkv"), nowMs = 20 * hour, reusedSavedAtMs = 0)
        assertEquals(0L, replayed.links.getValue("m").savedAtMs)
    }

    @Test
    fun `media server files and links without a web address are not kept`() {
        val server = stream("https://jellyfin.local/v.mkv").copy(serverTarget = ServerPlaybackTarget(ServerItemRef("home", "42"), mediaSourceId = null))
        assertEquals(emptyMap(), StreamLinkMemory("me").withLink("m", server, 0).links)
        assertEquals(emptyMap(), StreamLinkMemory("me").withLink("m", stream("magnet:?xt=urn:btih:abc"), 0).links)
    }

    @Test
    fun `a failed link is forgotten only while it is still the one kept`() {
        val memory = StreamLinkMemory("me").withLink("m", stream("https://cdn.example/new.mkv"), 0)
        assertEquals(memory, memory.withoutLink("m", "https://cdn.example/old.mkv"))
        assertEquals(emptyMap(), memory.withoutLink("m", "https://cdn.example/new.mkv").links)
    }

    @Test
    fun `only the newest links are kept`() {
        var memory = StreamLinkMemory("me")
        for (i in 0..StreamLinkMemory.MAX_LINKS) memory = memory.withLink("v$i", stream("https://cdn.example/$i.mkv"), i.toLong())
        assertEquals(StreamLinkMemory.MAX_LINKS, memory.links.size)
        assertNull(memory.links["v0"])
    }

    @Test
    fun `a show's binge group is replaced by the last episode's - or forgotten when it has none`() {
        val memory = StreamLinkMemory("me").withBingeGroup("tt1", stream("https://a", "torrentio|1080p", "Show.S01E02.mkv"))
        assertEquals(RememberedBingeGroup("torrentio|1080p", "Show.S01E02.mkv", "abc"), memory.bingeGroups["tt1"])
        assertEquals(emptyMap(), memory.withBingeGroup("tt1", stream("https://b")).bingeGroups)
    }

    @Test
    fun `what is read back belongs to the profile it was saved for`() {
        val memory = StreamLinkMemory("website:p1").withLink("m", stream("https://cdn.example/a.mkv"), 0)
        assertEquals(memory, StreamLinkMemory.decode(memory.encode(), "website:p1"))
        assertEquals(StreamLinkMemory("website:p2"), StreamLinkMemory.decode(memory.encode(), "website:p2"))
        assertEquals(StreamLinkMemory("device"), StreamLinkMemory.decode("not json", "device"))
        assertEquals(StreamLinkMemory("device"), StreamLinkMemory.decode(null, "device"))
    }
}
