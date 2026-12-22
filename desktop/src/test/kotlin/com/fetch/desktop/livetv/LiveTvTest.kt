package com.fetch.desktop.livetv

import com.fetch.desktop.data.JsonFile
import com.fetch.desktop.data.LayoutPrefs
import com.fetch.desktop.data.LayoutSync
import com.fetch.desktop.ui.guideSpan
import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.core.livetv.LiveStreamMemory
import com.fetch.tv.data.mediaserver.client.ServerAccount
import com.fetch.tv.data.mediaserver.client.ServerKind
import com.fetch.tv.data.mediaserver.client.ServerLiveChannel
import com.fetch.tv.data.mediaserver.client.ServerLiveProgram
import com.fetch.tv.data.mediaserver.client.ServerRecording
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveGuideWindow
import com.fetch.tv.domain.livetv.LiveProgramme
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonResource
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Stream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val HOUR = 3_600_000L

class LiveTvTest {
    @get:Rule val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L

    // --- Playing a channel ---

    private fun stream(url: String) = Stream(
        name = url, title = null, description = null, url = "https://$url.example/live.m3u8", ytId = null, infoHash = null, fileIdx = null,
        externalUrl = null, behaviorHints = null, addonName = "a", addonLogo = null
    )

    /** Tunes with streams that play as [plays] says, once per try, then never start; returns the tries in order. */
    private fun tried(
        plays: Map<String, List<LiveTuner.Played>>,
        picked: String? = null,
        remembered: String? = null,
        sources: Flow<List<Stream>>,
        memory: LiveStreamMemory = LiveStreamMemory(),
        forgotten: MutableList<String?> = mutableListOf()
    ): List<Pair<String, Long>> {
        val tries = mutableListOf<Pair<String, Long>>()
        runTest {
            val left = plays.mapValues { it.value.toMutableList() }
            LiveTuner(
                memory,
                play = { stream, timeout ->
                    tries += stream.name!! to timeout
                    left[stream.name]?.removeFirstOrNull() ?: LiveTuner.Played(started = false, playedMs = 0)
                },
                urlOf = { it.url },
                onRememberedFailed = { forgotten += it.name }
            ).run(picked?.let(::stream), remembered?.let(::stream), sources)
        }
        return tries
    }

    private val ok = LiveTuner.Played(started = true, playedMs = 5_000)
    private val dropped = LiveTuner.Played(started = false, playedMs = 0)

    @Test
    fun `the last stream is tried first, briefly, then each source once`() {
        val forgotten = mutableListOf<String?>()
        val tries = tried(emptyMap(), remembered = "b", sources = flowOf(listOf(stream("a"), stream("b")), listOf(stream("c"))), forgotten = forgotten)
        assertEquals(listOf("b" to LiveStreamMemory.START_TIMEOUT_MS, "a" to LiveTuner.SOURCE_TIMEOUT_MS, "c" to LiveTuner.SOURCE_TIMEOUT_MS), tries)
        assertEquals(listOf<String?>("b"), forgotten)
    }

    @Test
    fun `a stream that drops is picked up three times, then the next source plays`() {
        val tries = tried(mapOf("a" to listOf(ok, dropped, dropped, dropped)), sources = flowOf(listOf(stream("a"), stream("b"))))
        assertEquals(listOf("a", "a", "a", "a", "b"), tries.map { it.first })
    }

    @Test
    fun `a stream that ran a good while gets its tries back`() {
        val steady = LiveTuner.Played(started = true, playedMs = 10 * 60_000)
        val tries = tried(mapOf("a" to listOf(ok, ok, steady, dropped, dropped, dropped)), sources = flowOf(listOf(stream("a"))))
        // Two short plays, the long one, then its three tries and the last wait's end.
        assertEquals(6, tries.size)
    }

    @Test
    fun `a source picked by hand comes first and isn't tried twice`() {
        val tries = tried(emptyMap(), picked = "c", remembered = "c", sources = flowOf(listOf(stream("a"), stream("c"))))
        assertEquals(listOf("c", "a"), tries.map { it.first })
    }

    @Test
    fun `a remembered stream that played isn't forgotten, and sources that fail don't stop it`() {
        val forgotten = mutableListOf<String?>()
        val tries = tried(
            mapOf("b" to listOf(ok)), remembered = "b", sources = flow { emit(listOf(stream("a"))) }, forgotten = forgotten
        )
        assertEquals(listOf("b", "b", "b", "b", "a"), tries.map { it.first })
        assertTrue(forgotten.isEmpty())
    }

    // --- Channels and the guide ---

    private val addon = Addon(
        id = "iptv", name = "IPTV", version = "1", description = null, logo = null, baseUrl = "https://iptv.example",
        catalogs = listOf(
            CatalogDescriptor(
                ContentType.UNKNOWN, rawType = "tv", id = "live", name = "Live",
                extra = listOf(CatalogExtra("skip"), CatalogExtra("genre", options = listOf("Sports", "Empty")))
            ),
            CatalogDescriptor(ContentType.MOVIE, id = "films", name = "Films")
        ),
        types = listOf(ContentType.UNKNOWN), rawTypes = listOf("tv"),
        resources = listOf(AddonResource("meta", listOf("tv"), null))
    )

    private val account = ServerAccount(
        id = "s1", kind = ServerKind.JELLYFIN, name = "Home", address = "http://server", serverId = "x", userId = "u", userName = "Me", token = "t"
    )

    private class FakeServers(override val liveAccounts: List<ServerAccount>, val channels: List<ServerLiveChannel>, val start: Long) : LiveTvServers {
        var guideReads = 0
        override fun label(account: ServerAccount) = account.name
        override suspend fun liveChannels(account: ServerAccount) = channels
        override suspend fun livePrograms(account: ServerAccount, itemIds: List<String>, fromMs: Long, toMs: Long): List<ServerLiveProgram> {
            guideReads++
            return itemIds.map { ServerLiveProgram(channelItemId = it, title = "News on $it", startMs = start, endMs = start + HOUR) }
        }
        override suspend fun liveRecordings(account: ServerAccount, limit: Int) = listOf(ServerRecording("r1", "The match"))
    }

    private fun meta(id: String, name: String) = """{"id":"$id","type":"tv","name":"$name"}"""

    private val http = AddonTransport { url ->
        val body = when {
            "/meta/" in url -> {
                val at = java.time.Instant.ofEpochMilli(now - HOUR)
                val next = java.time.Instant.ofEpochMilli(now + HOUR)
                """{"meta":{"id":"tv:1","type":"tv","name":"One","videos":[
                    {"id":"a","title":"Lakers vs Celtics","released":"$at"},{"id":"b","title":"Late show","released":"$next"}]}}"""
            }
            "genre=Empty" in url -> """{"metas":[]}"""
            "skip=" in url -> """{"metas":[]}"""
            "genre=Sports" in url -> """{"metas":[${meta("tv:2", "Sports 2")}]}"""
            else -> """{"metas":[${meta("tv:1", "One")},${meta("tv:2", "Sports 2")}]}"""
        }
        AddonHttpResponse(200, body)
    }

    private fun repository(
        servers: LiveTvServers = FakeServers(listOf(account), listOf(ServerLiveChannel("c1", "BBC", "101"), ServerLiveChannel("c2", "ITV", "103")), now),
        xmltv: Map<String, String> = emptyMap(),
        guide: String = ""
    ) = LiveTvRepository(
        CoroutineScope(Dispatchers.Default), AddonClient(http), servers, addons = { listOf(addon) }, xmltvUrls = { xmltv },
        openGuide = { guide.byteInputStream() }, now = { now }
    )

    @Test
    fun `only live catalogs are sources, and a server once it has channels`() = runBlocking {
        val repository = repository()
        assertEquals(listOf("addon:https://iptv.example:tv:live"), repository.sources().map { it.key })
        repository.probeServers()
        assertEquals(listOf("addon:https://iptv.example:tv:live", "server:s1"), repository.sources().map { it.key })
        val none = repository(FakeServers(listOf(account), emptyList(), now))
        none.probeServers()
        assertEquals(1, none.sources().size)
    }

    @Test
    fun `a genre with nothing in it lists every channel`() = runBlocking {
        val repository = repository()
        val source = repository.addonSources().single()
        assertEquals(listOf("tv:2"), repository.channels(source, "Sports").channels.map { it.videoId })
        val widened = repository.channels(source, "Empty")
        assertTrue(widened.genreWidened)
        assertEquals(2, widened.channels.size)
        assertTrue(repository.isLiveChannel("tv", "tv:1"))
        assertFalse(repository.isLiveChannel("movie", "tt1"))
    }

    @Test
    fun `an addon's guide is its channels' metas, and its XMLTV file comes first`() = runBlocking {
        val channel = repository().channels(repository().addonSources().single(), null).channels.first()
        assertEquals(listOf("Lakers vs Celtics", "Late show"), repository().programmes(channel).map { it.title })
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC)
        fun at(ms: Long) = stamp.format(java.time.Instant.ofEpochMilli(ms)) + " +0000"
        val file = """<tv><channel id="one"><display-name>One</display-name></channel>
            <programme start="${at(now)}" stop="${at(now + HOUR)}" channel="one"><title>From the file</title></programme></tv>"""
        val fromFile = repository(xmltv = mapOf(addon.baseUrl to "https://guide.example/x.xml"), guide = file)
        assertEquals(listOf("From the file"), fromFile.programmes(channel).map { it.title })
    }

    @Test
    fun `a server's guide is read once for all its channels`() = runBlocking {
        val servers = FakeServers(listOf(account), listOf(ServerLiveChannel("c1", "BBC", "101"), ServerLiveChannel("c2", "ITV", "103")), now)
        val repository = repository(servers)
        repository.probeServers()
        val channels = repository.channels(repository.sources().last(), null).channels
        repository.preload(channels)
        assertEquals(listOf("News on c1", "News on c2"), channels.flatMap { repository.programmes(it) }.map { it.title })
        assertEquals(1, servers.guideReads)
        assertEquals(listOf("The match"), repository.recordings().map { it.recording.name })
    }

    // --- The page's rules ---

    private var prefs = LiveTvPrefs()
    private var allowed = true

    private fun state(repository: LiveTvRepository = repository()) = LiveTvState(
        CoroutineScope(Dispatchers.Unconfined), repository, JsonFile(tmp.root.resolve("live-tv.json"), LiveTvDevice.serializer()) { LiveTvDevice() },
        prefs = { prefs }, editPrefs = { prefs = it(prefs) }, allowed = { allowed }, now = { now }
    )

    private fun channel(id: String, name: String = id, number: String? = null) = LiveChannel("s", id, "tv", name, number = number)

    @Test
    fun `Live TV is offered once, never to a profile with limits, and shows only when turned on`() {
        val state = state()
        state.refreshSources()
        assertEquals("IPTV", state.offerFor)
        assertFalse(state.shown)
        allowed = false
        assertNull(state.offerFor)
        allowed = true
        state.answerOffer(turnOn = false)
        assertNull(state.offerFor)
        assertNull("asked again after a restart", state().apply { refreshSources() }.offerFor)
        assertNull("not turning it on isn't turning it off everywhere", prefs.enabled)
        prefs = prefs.copy(enabled = true)
        assertTrue(state.shown)
        allowed = false
        assertFalse(state.shown)
        state.refreshSources()
        assertTrue(state.sources.isEmpty())
    }

    @Test
    fun `a reminder shows when its programme starts, until it's answered or Live TV is off`() {
        prefs = LiveTvPrefs(enabled = true)
        val state = state()
        val on = LiveProgramme("s|a", "Final", now - 60_000, now + HOUR)
        val later = LiveProgramme("s|a", "Highlights", now + HOUR, now + 2 * HOUR)
        state.toggleReminder(channel("a"), on)
        state.toggleReminder(channel("a"), later)
        assertEquals("Final", state.dueReminder?.title)
        allowed = false
        state.checkReminders()
        assertNull(state.dueReminder)
        allowed = true
        state.checkReminders()
        state.reminderDone(state.dueReminder!!)
        assertNull(state.dueReminder)
        assertTrue(state.hasReminder(channel("a"), later))
        assertFalse(state.hasReminder(channel("a"), on))
        state.toggleReminder(channel("a"), later)
        assertFalse(state.hasReminder(channel("a"), later))
    }

    @Test
    fun `the lineup steps through what was listed and remembers the channel before`() {
        val state = state()
        val list = listOf(channel("a"), channel("b"), channel("c"))
        state.tuned(list[0], list)
        state.tuned(list[1], null)
        assertEquals("s|c", state.lineup?.step(1)?.key)
        assertEquals("s|a", state.lineup?.previous?.key)
        assertEquals("b", state.device.lastChannel?.channel?.videoId)
        state.tuned(list[2], list)
        assertEquals("s|b", state.lineup?.previous?.key)
        state.stopped()
        assertNull(state.lineup)
    }

    @Test
    fun `the guide's search finds names, numbers and programmes not over yet`() {
        val channels = listOf(channel("a", "BBC One", "101"), channel("b", "ITV", "103"))
        val programmes = mapOf(
            "s|a" to listOf(LiveProgramme("s|a", "Old film", now - 2 * HOUR, now - HOUR)),
            "s|b" to listOf(LiveProgramme("s|b", "Film night", now + HOUR, now + 2 * HOUR))
        )
        fun found(query: String) = LiveTvState.search(channels, programmes, LiveTvState.numbersOf(channels), query, now).map { it.videoId }
        assertEquals(listOf("a", "b"), found(" "))
        assertEquals(listOf("a"), found("bbc"))
        assertEquals(listOf("b"), found("103"))
        assertEquals(listOf("b"), found("film"))
        assertTrue(found("zzz").isEmpty())
    }

    @Test
    fun `Live now narrows to a league only while it has games`() {
        fun game(id: String, title: String, start: Long) = LiveSports.Candidate(channel(id), LiveProgramme("s|$id", title, start, start + 3 * HOUR, categories = listOf("Sports")))
        val nba = game("a", "NBA: Lakers vs Celtics", now - HOUR)
        val nhl = game("b", "NHL: Bruins vs Rangers", now - HOUR)
        val all = LiveNowGames.pick(listOf(nba, nhl), now, LiveTvPrefs())
        assertEquals(2, all.onNow.size)
        assertEquals(2, all.leagues.size)
        val narrowed = LiveNowGames.pick(listOf(nba, nhl), now, LiveTvPrefs(league = "NHL"))
        assertEquals(listOf("s|b"), narrowed.onNow.map { it.channel.key })
        // The league saved has nothing on: every game shows, rather than none.
        assertEquals(1, LiveNowGames.pick(listOf(nba), now, LiveTvPrefs(league = "NHL")).onNow.size)
    }

    @Test
    fun `a programme sits in the guide's window by its times`() {
        val from = LiveGuideWindow.startFor(now)
        fun at(start: Long, end: Long) = guideSpan(LiveProgramme("k", "t", start, end), from)
        assertNull(at(from - HOUR, from))
        assertEquals(0f..0.5f, at(from - HOUR, from + LiveGuideWindow.WIDTH_MS / 2))
        assertNull(at(from + LiveGuideWindow.WIDTH_MS, from + 2 * LiveGuideWindow.WIDTH_MS))
    }

    // --- Sync with the TV ---

    @Test
    fun `Live TV's settings sync as the TV keeps them, and what was never set isn't sent`() {
        assertTrue(LayoutSync.encode(LayoutPrefs()).keys.none { it.startsWith("live_tv_settings/") })
        val set = LiveTvPrefs(
            enabled = true, startOnLastChannel = false, favourites = setOf("s|b", "s|a"), teams = "Bears, Arsenal", league = "NBA",
            xmltvUrls = mapOf("https://iptv.example" to "https://guide.example/x.xml")
        )
        val sent = LayoutSync.encode(LayoutPrefs(liveTv = set))
        assertEquals("""{"type":"string_set","value":["s|a","s|b"]}""", sent["live_tv_settings/live_tv_favourites"].toString())
        assertEquals(6, sent.keys.count { it.startsWith("live_tv_settings/") })
        assertEquals(set, LayoutSync.apply(sent, LayoutPrefs()).liveTv)
        // An account without them changes nothing here.
        assertEquals(set, LayoutSync.apply(emptyMap(), LayoutPrefs(liveTv = set)).liveTv)
    }

    @Test
    fun `a guide address is an http link, and an empty one removes the guide`() {
        assertTrue(LiveTvPrefs.isValidGuideUrl("https://guide.example/x.xml.gz"))
        assertFalse(LiveTvPrefs.isValidGuideUrl("guide.example/x.xml"))
        val with = LiveTvPrefs().withGuide("b", " https://guide.example/x.xml ")
        assertEquals("https://guide.example/x.xml", with.xmltvUrls?.get("b"))
        assertTrue(with.withGuide("b", "").xmltvUrls.orEmpty().isEmpty())
    }
}
