package com.fetch.tv.data.mediaserver.client

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Plex Live TV on the shared client, against the Android TV's recorded Plex answers. */
class PlexLiveTvClientTest {

    private fun account() = ServerAccount(
        id = "acc-p", kind = ServerKind.PLEX, name = "Plexy", address = "https://10-0-0-5.abc.plex.direct:32400",
        serverId = "mach-1", userId = "42", userName = "bob", token = "srv-tok", libraries = emptyList()
    )

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("plex/livetv/$name")) { "Missing fixture $name" }.readText()

    private val epgPath = "/tv.plex.providers.epg.cloud:12"

    private fun liveServer(extra: Map<String, Pair<Int, String>> = emptyMap()): FakeServerHttp {
        val routes = mapOf(
            "/livetv/dvrs" to (200 to fixture("dvrs.json")),
            "/livetv/epg/channels" to (200 to fixture("channels.json")),
            "$epgPath/grid" to (200 to fixture("grid.json")),
            "/livetv/dvrs/12/channels/002/tune" to (200 to fixture("tune.json")),
            "/video/:/transcode/universal/stop" to (200 to ""),
            "/media/subscriptions" to (200 to fixture("subscriptions.json"))
        ) + extra
        return FakeServerHttp { req -> routes[req.url.encodedPath] ?: (404 to "") }
    }

    @Test
    fun `channels come from the DVR lineup leaving out ones the DVR turned off`() = runBlocking {
        val server = liveServer()
        val channels = PlexServerClient(server.transport, testClient("dev-1")).liveChannels(account())
        assertEquals(listOf("livetv:12:002", "livetv:12:004"), channels.map { it.itemId })
        assertEquals("KCBS CBS 2", channels[0].name)
        assertEquals("2.1", channels[0].number)
        assertEquals("https://provider-static.plex.tv/epg/images/ott_channels/logos/kcbs.png", channels[0].logo)
        assertTrue(channels[1].logo!!.contains("/photo/:/transcode"))
        val lineup = server.sentTo("/livetv/epg/channels").single()
        assertEquals("lineup://tv.plex.providers.epg.cloud/OTA-US-94103?Antenna", lineup.query("lineup"))
        assertEquals("srv-tok", lineup.header("X-Plex-Token"))
    }

    @Test
    fun `channels fall back to the guide provider's lineup route`() = runBlocking {
        val routes = mapOf(
            "/livetv/dvrs" to (200 to fixture("dvrs.json")),
            "$epgPath/lineups/dvr/channels" to (200 to fixture("channels.json"))
        )
        val server = FakeServerHttp { req -> routes[req.url.encodedPath] ?: (404 to "") }
        assertEquals(2, PlexServerClient(server.transport, testClient("dev-1")).liveChannels(account()).size)
    }

    @Test
    fun `a server without Live TV has no channels and no guide`() = runBlocking {
        val none = FakeServerHttp { req -> if (req.url.encodedPath == "/livetv/dvrs") 200 to """{"MediaContainer":{"size":0}}""" else 404 to "" }
        val client = PlexServerClient(none.transport, testClient("dev-1"))
        assertTrue(client.liveChannels(account()).isEmpty())
        assertTrue(client.livePrograms(account(), listOf("livetv:12:002"), 0L, Long.MAX_VALUE / 2).isEmpty())
        assertTrue(PlexServerClient(FakeServerHttp { 404 to "" }.transport, testClient("dev-1")).liveChannels(account()).isEmpty())
        assertTrue(PlexServerClient(FakeServerHttp { 403 to "" }.transport, testClient("dev-1")).liveChannels(account()).isEmpty())
    }

    @Test
    fun `an unreachable server is still an error`() = runBlocking {
        try {
            PlexServerClient(FakeServerHttp { 503 to "" }.transport, testClient("dev-1")).liveChannels(account())
            fail("expected a failure")
        } catch (e: ServerException) {
            assertEquals(503, e.status)
        }
    }

    @Test
    fun `the guide comes from the EPG grid by begin and end time`() = runBlocking {
        val server = liveServer()
        val from = 1_764_720_000_000L
        val to = from + 3 * 60 * 60 * 1000L
        val programs = PlexServerClient(server.transport, testClient("dev-1"))
            .livePrograms(account(), listOf("livetv:12:002", "livetv:12:004", "not-a-channel"), from, to)
        val grid = server.sentTo("$epgPath/grid").single()
        assertEquals("1,4", grid.query("type"))
        assertEquals((to / 1000).toString(), grid.query("beginsAt<"))
        assertEquals((from / 1000).toString(), grid.query("endsAt>"))
        assertEquals(2, programs.size)
        val news = programs[0]
        // Live Now finds games by these (#1675); blank and missing tags are left out.
        assertEquals(listOf("News", "Sports"), news.genres)
        assertEquals(emptyList<String>(), programs[1].genres)
        assertEquals("livetv:12:002", news.channelItemId)
        assertEquals("Evening News", news.title)
        assertEquals("The Long Night", news.episodeTitle)
        // The show's wide art, through the server's transcoder (#1676).
        assertTrue("evening-news-art" in news.image.orEmpty())
        assertNull(programs[1].image)
        assertEquals(1_764_720_000_000L, news.startMs)
        assertEquals(1_764_721_800_000L, news.endMs)
        assertEquals("livetv:12:004", programs[1].channelItemId)
    }

    @Test
    fun `playing a channel tunes it and the stop ends its transcode`() = runBlocking {
        val server = liveServer()
        val client = PlexServerClient(server.transport, testClient("dev-1"))
        val stream = client.streamsForItem(account(), "livetv:12:002").single()
        val tune = server.sentTo("/livetv/dvrs/12/channels/002/tune").single()
        assertEquals("POST", tune.request.method)
        assertEquals("srv-tok", tune.header("X-Plex-Token"))
        val url = stream.url.toHttpUrl()
        assertEquals("/video/:/transcode/universal/start.m3u8", url.encodedPath)
        assertEquals("/livetv/sessions/0b9a3f2e-1c4d-4f8a-b2e6-7d5c4a3b2a10", url.queryParameter("path"))
        assertEquals(stream.playSessionId, url.queryParameter("session"))
        assertEquals("srv-tok", url.queryParameter("X-Plex-Token"))
        assertEquals("/livetv/sessions/0b9a3f2e-1c4d-4f8a-b2e6-7d5c4a3b2a10", stream.liveStreamId)

        // A position report while playing sends nothing; the stop ends the transcode and reports no timeline.
        assertTrue(client.reportPosition(account(), stream, 60_000L, stopped = false))
        assertTrue(client.reportPosition(account(), stream, 60_000L, stopped = true))
        val stop = server.sentTo("/video/:/transcode/universal/stop").single()
        assertEquals(stream.playSessionId, stop.query("session"))
        assertTrue(server.sentTo("/:/timeline").isEmpty())
    }

    @Test
    fun `a tune with no free tuner plays nothing`() = runBlocking {
        val server = liveServer(mapOf("/livetv/dvrs/12/channels/002/tune" to (200 to """{"MediaContainer":{"size":0}}""")))
        assertTrue(PlexServerClient(server.transport, testClient("dev-1")).streamsForItem(account(), "livetv:12:002").isEmpty())
        // A malformed channel id is never sent to the server.
        assertTrue(PlexServerClient(server.transport, testClient("dev-1")).streamsForItem(account(), "livetv:12").isEmpty())
        assertTrue(server.sentTo("/library/metadata/livetv:12").isEmpty())
    }

    @Test
    fun `the tuned session is read from a part key when there's no uuid`() {
        val container = PlexLiveTvContainer(
            subscriptions = listOf(
                PlexMediaSubscription(
                    grabs = listOf(
                        PlexMediaGrab(video = PlexGrabItem(media = listOf(PlexGrabMedia(parts = listOf(PlexGrabPart("/livetv/sessions/abc/dev/index.m3u8"))))))
                    )
                )
            )
        )
        assertEquals("/livetv/sessions/abc", PlexLiveTv.tunedSessionPath(container))
        assertNull(PlexLiveTv.tunedSessionPath(PlexLiveTvContainer()))
    }

    @Test
    fun `recordings are the DVR's completed grabs newest first`() = runBlocking {
        val server = liveServer()
        val client = PlexServerClient(server.transport, testClient("dev-1"))
        val recordings = client.liveRecordings(account(), 10)
        assertEquals(listOf("5200", "5101"), recordings.map { it.itemId })
        assertEquals("The Matrix", recordings[0].name)
        assertEquals("Evening News: December 1", recordings[1].name)
        assertEquals("1", server.sentTo("/media/subscriptions").single().query("includeGrabs"))
        assertEquals(1, client.liveRecordings(account(), 1).size)
        // A server without Live TV has none.
        assertTrue(PlexServerClient(FakeServerHttp { 404 to "" }.transport, testClient("dev-1")).liveRecordings(account(), 10).isEmpty())
    }
}
