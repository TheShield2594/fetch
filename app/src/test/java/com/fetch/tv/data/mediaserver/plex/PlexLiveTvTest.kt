package com.fetch.tv.data.mediaserver.plex

import com.fetch.tv.data.mediaserver.ServerConnection
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.client.PlexDvr
import com.fetch.tv.data.mediaserver.client.PlexEpgChannel
import com.fetch.tv.data.mediaserver.client.PlexGrabItem
import com.fetch.tv.data.mediaserver.client.PlexGrabMedia
import com.fetch.tv.data.mediaserver.client.PlexGrabPart
import com.fetch.tv.data.mediaserver.client.PlexLiveChannelId
import com.fetch.tv.data.mediaserver.client.PlexLiveTv
import com.fetch.tv.data.mediaserver.client.PlexLiveTvContainer
import com.fetch.tv.data.mediaserver.client.PlexMediaGrab
import com.fetch.tv.data.mediaserver.client.PlexMediaSubscription
import com.fetch.tv.data.mediaserver.client.ServerLiveSchedule
import com.fetch.tv.data.mediaserver.ServerLibrary
import com.fetch.tv.data.mediaserver.ServerMediaKind
import com.fetch.tv.data.mediaserver.ServerPlayMethod
import com.fetch.tv.data.mediaserver.ServerPlaybackEvent
import com.fetch.tv.data.mediaserver.ServerPlaybackEventType
import com.fetch.tv.data.mediaserver.ServerPlaybackRequest
import com.fetch.tv.data.mediaserver.ServerPlaybackTarget
import com.fetch.tv.data.mediaserver.ServerPlayerCapabilities
import com.fetch.tv.data.mediaserver.ServerSession
import com.fetch.tv.data.mediaserver.mediabrowser.testIdentity
import com.fetch.tv.domain.model.ContentType
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Plex Live TV and DVR (#683), against responses recorded in the shapes Plex sends. */
class PlexLiveTvTest {
    private class Reply(val status: Int, val body: String)

    /** Answers each request by its path; anything else is a 404, as on a server without the route. */
    private class FakePlex(private val routes: Map<String, Reply>) {
        val requests = mutableListOf<Request>()
        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                synchronized(requests) { requests += request }
                val reply = routes[request.url.encodedPath] ?: Reply(404, "")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(reply.status)
                    .message("x")
                    .body(reply.body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("plex/livetv/$name")) { "Missing fixture $name" }.readText()

    private fun ok(name: String) = Reply(200, fixture(name))

    private val epgPath = "/tv.plex.providers.epg.cloud:12"

    private fun liveServer(extra: Map<String, Reply> = emptyMap()) = FakePlex(
        mapOf(
            "/livetv/dvrs" to ok("dvrs.json"),
            "/livetv/epg/channels" to ok("channels.json"),
            "$epgPath/grid" to ok("grid.json"),
            "/media/subscriptions" to ok("subscriptions.json"),
            "/livetv/dvrs/12/channels/002/tune" to ok("tune.json")
        ) + extra
    )

    @Test
    fun channelsComeFromTheDvrLineupLeavingOutOnesTheDvrTurnedOff() = runTest {
        val server = liveServer()
        val channels = PlexProvider(server.client, testIdentity).liveTvChannels(session())

        assertEquals(listOf("livetv:12:002", "livetv:12:004"), channels.map { it.itemId })
        assertEquals("KCBS CBS 2", channels[0].name)
        assertEquals("2.1", channels[0].number)
        // An absolute logo is used as it is; a server path goes through the photo transcoder.
        assertEquals("https://provider-static.plex.tv/epg/images/ott_channels/logos/kcbs.png", channels[0].logo)
        assertEquals("KNBC", channels[1].name)
        assertTrue(channels[1].logo!!.contains("/photo/:/transcode"))
        val lineupRequest = server.requests.first { it.url.encodedPath == "/livetv/epg/channels" }
        assertEquals("lineup://tv.plex.providers.epg.cloud/OTA-US-94103?Antenna", lineupRequest.url.queryParameter("lineup"))
        assertEquals("token-1", lineupRequest.header("X-Plex-Token"))
    }

    @Test
    fun channelsFallBackToTheGuideProvidersLineupRoute() = runTest {
        val server = FakePlex(
            mapOf(
                "/livetv/dvrs" to ok("dvrs.json"),
                "$epgPath/lineups/dvr/channels" to ok("channels.json")
            )
        )
        val channels = PlexProvider(server.client, testIdentity).liveTvChannels(session())
        assertEquals(2, channels.size)
    }

    @Test
    fun aServerWithoutADvrHasNoChannelsGuideOrRecordings() = runTest {
        val empty = FakePlex(mapOf("/livetv/dvrs" to Reply(200, """{"MediaContainer":{"size":0}}""")))
        val provider = PlexProvider(empty.client, testIdentity)
        assertTrue(provider.liveTvChannels(session()).isEmpty())
        assertTrue(provider.liveTvPrograms(session(), listOf("livetv:12:002"), 0L, Long.MAX_VALUE / 2).isEmpty())

        // No Live TV routes at all (404), or a shared user without Live TV access (403).
        assertTrue(PlexProvider(FakePlex(emptyMap()).client, testIdentity).liveTvChannels(session()).isEmpty())
        assertTrue(PlexProvider(FakePlex(emptyMap()).client, testIdentity).liveTvRecordings(session(), 10).isEmpty())
        val forbidden = FakePlex(mapOf("/livetv/dvrs" to Reply(403, "")))
        assertTrue(PlexProvider(forbidden.client, testIdentity).liveTvChannels(session()).isEmpty())
    }

    @Test
    fun anUnreachableServerIsStillAnError() = runTest {
        val down = FakePlex(mapOf("/livetv/dvrs" to Reply(503, "")))
        try {
            PlexProvider(down.client, testIdentity).liveTvChannels(session())
            fail("Expected a failure")
        } catch (error: ServerException) {
            assertEquals(ServerFailure.UNREACHABLE, error.failure)
        }
    }

    @Test
    fun theGuideComesFromTheEpgGridByBeginAndEndTime() = runTest {
        val server = liveServer()
        val from = 1_764_720_000_000L
        val to = from + 3 * 60 * 60 * 1000L
        val programs = PlexProvider(server.client, testIdentity)
            .liveTvPrograms(session(), listOf("livetv:12:002", "livetv:12:004", "not-a-channel"), from, to)

        val grid = server.requests.single { it.url.encodedPath == "$epgPath/grid" }
        assertEquals("1,4", grid.url.queryParameter("type"))
        assertEquals((to / 1000).toString(), grid.url.queryParameter("beginsAt<"))
        assertEquals((from / 1000).toString(), grid.url.queryParameter("endsAt>"))

        // Channel 009 wasn't asked for; the airing after the window and the broken ones are left out.
        assertEquals(2, programs.size)
        val news = programs[0]
        // Live Now finds games by these (#1675); blank and missing tags are left out.
        assertEquals(listOf("News", "Sports"), news.genres)
        assertEquals(emptyList<String>(), programs[1].genres)
        assertEquals("livetv:12:002", news.channelItemId)
        assertEquals("Evening News", news.title)
        assertEquals("The Long Night", news.episodeTitle)
        assertEquals("Headlines from around the bay.", news.overview)
        assertEquals(1_764_720_000_000L, news.startMs)
        assertEquals(1_764_721_800_000L, news.endMs)
        val movie = programs[1]
        assertEquals("livetv:12:004", movie.channelItemId)
        assertEquals("The Matrix", movie.title)
        assertNull(movie.episodeTitle)
    }

    @Test
    fun recordingsAreTheDvrsCompletedGrabsNewestFirst() = runTest {
        val server = liveServer()
        val recordings = PlexProvider(server.client, testIdentity).liveTvRecordings(session(), 10)

        assertEquals(
            listOf(ServerItemRef("c1", "5200").encode(), ServerItemRef("c1", "5101").encode()),
            recordings.map { it.preview.id }
        )
        assertEquals("The Matrix", recordings[0].preview.name)
        assertEquals(ContentType.MOVIE, recordings[0].preview.type)
        assertEquals("Evening News: December 1", recordings[1].preview.name)
        assertEquals("1", server.requests.single { it.url.encodedPath == "/media/subscriptions" }.url.queryParameter("includeGrabs"))
        assertEquals(1, PlexProvider(server.client, testIdentity).liveTvRecordings(session(), 1).size)
    }

    @Test
    fun aChannelIsTunedBeforeItsStreamExists() = runTest {
        val server = liveServer()
        val provider = PlexProvider(server.client, testIdentity)
        val candidate = provider.candidates(session(), "livetv:12:002").single()
        assertEquals(ServerItemRef("c1", "livetv:12:002"), candidate.target.item)
        // Listing the candidate tunes nothing; only playing does.
        assertTrue(server.requests.isEmpty())

        val playback = provider.preparePlayback(
            session(),
            ServerPlaybackRequest(candidate.target, ServerPlayerCapabilities())
        )
        val tune = server.requests.single()
        assertEquals("POST", tune.method)
        assertEquals("/livetv/dvrs/12/channels/002/tune", tune.url.encodedPath)
        assertEquals("token-1", tune.header("X-Plex-Token"))

        val url = playback.url.toHttpUrl()
        assertEquals("/video/:/transcode/universal/start.m3u8", url.encodedPath)
        assertEquals("/livetv/sessions/0b9a3f2e-1c4d-4f8a-b2e6-7d5c4a3b2a10", url.queryParameter("path"))
        assertEquals(playback.playSessionId, url.queryParameter("session"))
        assertEquals(ServerPlayMethod.DIRECT_STREAM, playback.playMethod)

        // Stopping frees the transcode, and no resume point is written for a channel.
        provider.report(session(), playback, ServerPlaybackEvent(ServerPlaybackEventType.STOP, positionMs = 60_000L, isPaused = false))
        val afterStop = server.requests.drop(1).map { it.url.encodedPath }
        assertEquals(listOf("/video/:/transcode/universal/stop"), afterStop)
        assertTrue(provider.chapters(session(), "livetv:12:002").isEmpty())
    }

    @Test
    fun aTuneThatStartsNoSessionFailsAsNotFound() = runTest {
        val server = liveServer(mapOf("/livetv/dvrs/12/channels/002/tune" to Reply(200, """{"MediaContainer":{"size":0}}""")))
        try {
            PlexProvider(server.client, testIdentity).preparePlayback(
                session(),
                ServerPlaybackRequest(ServerPlaybackTarget(ServerItemRef("c1", "livetv:12:002"), null), ServerPlayerCapabilities())
            )
            fail("Expected a failure")
        } catch (error: ServerException) {
            assertEquals(ServerFailure.NOT_FOUND, error.failure)
        }
    }

    @Test
    fun tunedSessionPathReadsAPartKeyWhenThereIsNoUuid() {
        val container = PlexLiveTvContainer(
            subscriptions = listOf(
                PlexMediaSubscription(
                    grabs = listOf(
                        PlexMediaGrab(
                            video = PlexGrabItem(media = listOf(PlexGrabMedia(parts = listOf(PlexGrabPart("/livetv/sessions/abc/dev/index.m3u8")))))
                        )
                    )
                )
            )
        )
        assertEquals("/livetv/sessions/abc", PlexLiveTv.tunedSessionPath(container))
        assertNull(PlexLiveTv.tunedSessionPath(PlexLiveTvContainer()))
    }

    @Test
    fun channelIdsRoundTripAndLibraryKeysAreNotChannels() {
        val id = PlexLiveChannelId("12", "002")
        assertEquals("livetv:12:002", id.encode())
        assertEquals(id, PlexLiveChannelId.parse(id.encode()))
        assertEquals(PlexLiveChannelId("12", "5.1:a"), PlexLiveChannelId.parse("livetv:12:5.1:a"))
        assertNull(PlexLiveChannelId.parse("101"))
        assertNull(PlexLiveChannelId.parse("livetv:12"))
        assertFalse(PlexLiveChannelId.isChannel("101"))
        // Server item refs escape the colons, so a channel id survives the trip through the guide.
        assertEquals("livetv:12:002", ServerItemRef.parse(ServerItemRef("c1", "livetv:12:002").encode())?.itemId)
    }

    @Test
    fun aDvrWithoutChannelMappingsKeepsTheWholeLineup() {
        val channels = PlexLiveTv.channels(
            PlexDvr(key = "3"),
            listOf(PlexEpgChannel(identifier = "1", title = "One"), PlexEpgChannel(key = "k2", callSign = "TWO"), PlexEpgChannel()),
            image = { it }
        )
        assertEquals(listOf("livetv:3:1", "livetv:3:k2"), channels.map { it.itemId })
        assertEquals("TWO", channels[1].name)
    }

    private fun session() = ServerSession(
        ServerConnection(
            id = "c1",
            providerId = "plex",
            name = "Living Room",
            address = "https://10-0-0-5.abc.plex.direct:32400",
            remoteServerId = "server-1",
            remoteUserId = "7",
            userName = "sam",
            credentialRef = "k1",
            libraries = listOf(
                ServerLibrary("1", "Movies", ServerMediaKind.MOVIE),
                ServerLibrary("2", "TV Shows", ServerMediaKind.SERIES)
            )
        ),
        token = "token-1"
    )

    private val template = """{"MediaContainer":{"SubscriptionTemplate":[{"MediaSubscription":[
        {"type":2,"title":"All Episodes","targetLibrarySectionID":3,"parameters":"hints%5Btitle%5D=Evening%20News&params%5BlibraryType%5D=2"},
        {"type":4,"title":"This Episode","selected":true,"targetLibrarySectionID":3,"parameters":"hints%5Btitle%5D=Long%20Night%20%26%20Day"}
    ]}]}}"""

    @Test
    fun aProgrammeOrItsSeriesIsRecordedFromTheServersTemplate() = runTest {
        val server = liveServer(
            mapOf("/media/subscriptions/template" to Reply(200, template), "/media/subscriptions/14" to Reply(200, ""))
        )
        val provider = PlexProvider(server.client, testIdentity)

        provider.recordLiveTv(session(), "plex://episode/6155a1", series = false)
        assertEquals("plex://episode/6155a1", server.requests.first().url.queryParameter("guid"))
        val once = server.requests.last()
        assertEquals("POST /media/subscriptions", "${once.method} ${once.url.encodedPath}")
        assertEquals("4", once.url.queryParameter("type"))
        assertEquals("3", once.url.queryParameter("targetLibrarySectionID"))
        assertEquals("Long Night & Day", once.url.queryParameter("hints[title]"))

        provider.recordLiveTv(session(), "plex://episode/6155a1", series = true)
        val series = server.requests.last()
        assertEquals("2", series.url.queryParameter("type"))
        assertEquals("Evening News", series.url.queryParameter("hints[title]"))

        provider.cancelLiveTvRecording(session(), "14", series = true)
        val cancel = server.requests.first { it.method == "DELETE" }
        assertEquals("/media/subscriptions/14", cancel.url.encodedPath)
    }

    @Test
    fun whatIsSetToRecordIsReadFromTheSubscriptionsLeavingOutWatchingLive() = runTest {
        val subscriptions = """{"MediaContainer":{"MediaSubscription":[
            {"key":"/media/subscriptions/9","type":4,"MediaGrabOperation":[{"status":"inprogress","Metadata":{"guid":"plex://episode/a"}}]},
            {"key":"/media/subscriptions/14","type":2,"targetLibrarySectionID":3,"MediaGrabOperation":[
                {"status":"complete","Metadata":{"guid":"plex://episode/old"}},{"status":"scheduled","Metadata":{"guid":"plex://episode/a"}}]},
            {"key":"/media/subscriptions/15","type":4,"targetLibrarySectionID":3,"MediaGrabOperation":[{"status":"scheduled","Metadata":{"guid":"plex://episode/b"}}]}
        ]}}"""
        val provider = PlexProvider(liveServer(mapOf("/media/subscriptions" to Reply(200, subscriptions))).client, testIdentity)
        assertEquals(ServerLiveSchedule(seriesId = "14"), provider.liveTvSchedule(session(), "plex://episode/a"))
        assertEquals(ServerLiveSchedule(recordingId = "15"), provider.liveTvSchedule(session(), "plex://episode/b"))
        assertEquals(ServerLiveSchedule(), provider.liveTvSchedule(session(), "plex://episode/old"))

        // An account the owner gave no Live TV: nothing to offer.
        val refused = PlexProvider(FakePlex(mapOf("/media/subscriptions" to Reply(403, ""))).client, testIdentity)
        assertEquals(null, refused.liveTvSchedule(session(), "plex://episode/a"))
    }
}
