package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveTvServersTest {

    /** A Jellyfin server at http://den:8096 with Live TV, or without when [channels] is empty. */
    private class Jellyfin(
        private val channels: String,
        private val programmes: String =
            // On now for a day, so it is current whatever the test clock says.
            """{"Id":"p1","Name":"News","ChannelId":"c1","StartDate":"2000-01-01T00:00:00Z","EndDate":"2100-01-01T00:00:00Z"}"""
    ) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix("http://den:8096").substringBefore('?')
            return when (path) {
                "/System/Info/Public" -> HttpResponse(200, """{"ServerName":"Den","Version":"10.9.11","ProductName":"Jellyfin Server","Id":"srv-1"}""")
                "/Users/AuthenticateByName" -> HttpResponse(200, """{"User":{"Id":"u1","Name":"bob"},"AccessToken":"tok-1","ServerId":"srv-1"}""")
                "/UserViews" -> HttpResponse(200, """{"Items":[]}""")
                "/LiveTv/Channels" -> HttpResponse(200, """{"Items":[$channels]}""")
                "/LiveTv/Programs" -> HttpResponse(200, """{"Items":[$programmes]}""")
                "/LiveTv/Recordings" -> HttpResponse(200, """{"Items":[{"Id":"r1","Name":"Evening News","Overview":"Headlines"}]}""")
                "/Items/c1" -> HttpResponse(200, """{"Id":"c1","Name":"BBC One","Type":"TvChannel"}""")
                "/Items/c1/PlaybackInfo" -> HttpResponse(200, """{"PlaySessionId":"ps-1","MediaSources":[{"Id":"live","LiveStreamId":"ls-9","SupportsDirectStream":true}]}""")
                else -> HttpResponse(204, "")
            }
        }

        fun sentTo(path: String) = sent.filter { it.url.removePrefix("http://den:8096").substringBefore('?') == path }
    }

    private fun kit(scope: TestScope, server: Jellyfin) = FetchKit(
        AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
        scope, MemoryFiles(), MemorySecrets(), server, "Living room"
    )

    private fun signIn(scope: TestScope, kit: FetchKit): MediaServerSummary {
        var server: MediaServerSummary? = null
        kit.signInToMediaServer("jellyfin", "den:8096", "bob", "pw") { result, error -> assertNull(error); server = result }
        scope.testScheduler.advanceUntilIdle()
        return server!!
    }

    private fun probe(scope: TestScope, kit: FetchKit): Boolean? {
        var changed: Boolean? = null
        kit.probeLiveTvServers { result, error -> assertNull(error); changed = result }
        scope.testScheduler.advanceUntilIdle()
        return changed
    }

    @Test
    fun `a server with channels is a source - its channels play from it and the stop closes the stream`() {
        val scope = TestScope()
        val server = Jellyfin("""{"Id":"c1","Name":"BBC One","Type":"TvChannel","ChannelNumber":"101"}""")
        val kit = kit(scope, server)
        val account = signIn(scope, kit)
        // Not listed until the server was asked.
        assertTrue(kit.liveTvSources().isEmpty())
        assertEquals(true, probe(scope, kit))
        assertEquals(false, probe(scope, kit))
        val source = kit.liveTvSources().single()
        assertEquals("server:${account.id}", source.key)
        assertEquals("Jellyfin · Den", source.label)
        assertTrue(source.genres.isEmpty())

        var list: LiveChannelList? = null
        kit.liveTvChannels(source.key, null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        val channel = list!!.channels.single()
        assertEquals("BBC One", channel.name)
        assertEquals("101", channel.number)
        assertEquals("tv", channel.type)
        assertTrue(channel.videoId.startsWith("srv1:"))
        assertTrue(kit.isLiveChannel("tv", channel.videoId))

        var programmes: List<LiveProgrammeSummary>? = null
        kit.liveTvProgrammes(channel.key) { result, error -> assertNull(error); programmes = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("News"), programmes!!.map { it.title })

        assertTrue(kit.toggleLiveTvFavourite(channel.key))
        var favourites: LiveChannelList? = null
        kit.liveTvFavouriteChannels(source.key) { result, error -> assertNull(error); favourites = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf(channel.key), favourites!!.channels.map { it.key })

        val answers = mutableListOf<AddonStreams>()
        kit.streams("tv", channel.videoId, onAnswer = { answers += it }, onDone = {})
        scope.testScheduler.advanceUntilIdle()
        val url = answers.single().streams.single().url!!
        assertTrue(url.startsWith("http://den:8096/Videos/c1/stream?") && "liveStreamId=ls-9" in url, url)

        kit.reportToMediaServer(url, 600_000L, 0L)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(server.sentTo("/Sessions/Playing/Stopped").single().body!!.contains("\"LiveStreamId\":\"ls-9\""))
        assertTrue(server.sentTo("/UserPlayedItems/c1").isEmpty())
        // Closed once: leaving the sources afterwards doesn't close it again.
        kit.releaseLiveSources(null)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, server.sentTo("/Sessions/Playing/Stopped").size)

        // Sources listed again and left without playing: the stream opened for them is let go,
        // but not the one playing.
        val again = mutableListOf<AddonStreams>()
        kit.streams("tv", channel.videoId, onAnswer = { again += it }, onDone = {})
        scope.testScheduler.advanceUntilIdle()
        val listed = again.single().streams.single().url!!
        kit.releaseLiveSources(listed)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, server.sentTo("/Sessions/Playing/Stopped").size)
        kit.releaseLiveSources(null)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(2, server.sentTo("/Sessions/Playing/Stopped").size)
    }

    @Test
    fun `guide rows asking at once share one read of the server's guide`() {
        val scope = TestScope()
        val server = Jellyfin(
            """{"Id":"c1","Name":"BBC One","Type":"TvChannel"},{"Id":"c2","Name":"BBC Two","Type":"TvChannel"}"""
        )
        val kit = kit(scope, server)
        val account = signIn(scope, kit)
        probe(scope, kit)
        var list: LiveChannelList? = null
        kit.liveTvChannels("server:${account.id}", null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        val (one, two) = list!!.channels

        val guides = mutableMapOf<String, List<String>>()
        kit.liveTvProgrammes(one.key) { result, error -> assertNull(error); guides[one.key] = result!!.map { it.title } }
        kit.liveTvProgrammes(two.key) { result, error -> assertNull(error); guides[two.key] = result!!.map { it.title } }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("News"), guides[one.key])
        assertEquals(emptyList(), guides[two.key])
        assertEquals(1, server.sentTo("/LiveTv/Programs").size)

        // Both were read then, so asking again within the half hour asks the server nothing.
        kit.liveTvProgrammes(two.key) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, server.sentTo("/LiveTv/Programs").size)
    }

    @Test
    fun `a server without channels isn't a source`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin(""))
        signIn(scope, kit)
        assertEquals(false, probe(scope, kit))
        assertTrue(kit.liveTvSources().isEmpty())
    }

    @Test
    fun `a server's recordings list once it has Live TV and open as its item`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin("""{"Id":"c1","Name":"BBC One","Type":"TvChannel"}"""))
        val account = signIn(scope, kit)
        fun recordings(): List<LiveRecordingSummary> {
            var found: List<LiveRecordingSummary>? = null
            kit.liveTvRecordings { result, error -> assertNull(error); found = result }
            scope.testScheduler.advanceUntilIdle()
            return found!!
        }
        // Not asked before the server is known to have Live TV.
        assertTrue(recordings().isEmpty())
        probe(scope, kit)
        val recording = recordings().single()
        assertEquals("Evening News", recording.name)
        assertEquals("Jellyfin · Den", recording.sourceLabel)
        val page = kit.liveRecordingPage(recording.id)!!
        assertEquals("movie", page.type)
        assertEquals(recording.id, page.id)
        assertTrue(recording.id.contains(account.id))
        // Kept for playback, so its resume point is saved.
        assertTrue(kit.hasPlaybackTarget(recording.id, recording.id))
        assertNull(kit.liveRecordingPage("srv1:other:r9"))

        // Its server turned off: the listed recording no longer opens.
        assertNull(kit.setMediaServerEnabled(account.id, false))
        assertNull(kit.liveRecordingPage(recording.id))
        assertNull(kit.setMediaServerEnabled(account.id, true))
        assertNotNull(kit.liveRecordingPage(recording.id))
    }

    private fun programme(channel: String, name: String, extra: String = "") =
        """{"Id":"p-$channel","Name":"$name","ChannelId":"$channel","StartDate":"2000-01-01T00:00:00Z","EndDate":"2100-01-01T00:00:00Z"$extra}"""

    private fun liveNow(scope: TestScope, kit: FetchKit): List<LiveSportsSummary> {
        var found: List<LiveSportsSummary>? = null
        kit.liveNow { result, error -> assertNull(error); found = result?.games }
        scope.testScheduler.advanceUntilIdle()
        return found!!
    }

    @Test
    fun `a programme's episode is part of its title`() {
        val scope = TestScope()
        val kit = kit(scope, Jellyfin("""{"Id":"c1","Name":"BBC One","Type":"TvChannel"}""", programme("c1", "Doctor Who", ""","EpisodeTitle":"Blink"""")))
        val account = signIn(scope, kit)
        probe(scope, kit)
        var list: LiveChannelList? = null
        kit.liveTvChannels("server:${account.id}", null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        var programmes: List<LiveProgrammeSummary>? = null
        kit.liveTvProgrammes(list!!.channels.single().key) { result, error -> assertNull(error); programmes = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Doctor Who: Blink"), programmes!!.map { it.title })
    }

    @Test
    fun `live now has the games on a server's channels while Live TV is on`() {
        val scope = TestScope()
        val server = Jellyfin(
            """{"Id":"c1","Name":"BBC One","Type":"TvChannel"},{"Id":"c2","Name":"ESPN","Type":"TvChannel"}""",
            programme("c1", "News") + "," + programme("c2", "NFL Football", ""","IsSports":true,"EpisodeTitle":"Bears at Packers"""")
        )
        val kit = kit(scope, server)
        kit.guideDispatcher = StandardTestDispatcher(scope.testScheduler)
        signIn(scope, kit)
        probe(scope, kit)
        // Off until the profile turns Live TV on, and nothing is asked.
        assertTrue(liveNow(scope, kit).isEmpty())
        assertTrue(server.sentTo("/LiveTv/Programs").isEmpty())

        assertTrue(kit.setLiveTvEnabled(true))
        val game = liveNow(scope, kit).single()
        assertEquals("NFL Football: Bears at Packers", game.title)
        assertEquals("NFL", game.league)
        assertEquals("ESPN", game.channel.name)
        assertEquals("ESPN", kit.liveChannelPage(game.channel.key)?.name)
        // The player steps through the server's channels, not only the row's.
        assertEquals(listOf("BBC One", "ESPN"), kit.liveNowLineup(game.channel.key).map { it.name })
        // Kept for a few minutes.
        liveNow(scope, kit)
        assertEquals(1, server.sentTo("/LiveTv/Programs").size)
    }

    @Test
    fun `channels go by their numbers or by place when none has one`() {
        val kit = kit(TestScope(), Jellyfin(""))
        fun channel(id: String, number: String?) = LiveChannelSummary("s|$id", id, "tv", id, number, null, null)
        val numbered = listOf(channel("a", "101"), channel("b", null), channel("c", "7"))
        assertEquals(mapOf("s|a" to "101", "s|c" to "7"), kit.liveChannelNumbers(numbered))
        assertEquals("c", kit.liveChannelByNumber(numbered, "007")?.videoId)
        assertNull(kit.liveChannelByNumber(numbered, "2"))
        val plain = listOf(channel("a", null), channel("b", null))
        assertEquals(mapOf("s|a" to "1", "s|b" to "2"), kit.liveChannelNumbers(plain))
        assertEquals("b", kit.liveChannelByNumber(plain, "2")?.videoId)
        assertNull(kit.liveChannelByNumber(plain, "3"))
    }
}
