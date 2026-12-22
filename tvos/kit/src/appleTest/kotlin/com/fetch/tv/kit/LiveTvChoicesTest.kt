package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The offer, reminders, the last channel, guide search and what earlier builds kept. */
class LiveTvChoicesTest {
    private val hour = 3_600_000L
    private var nowMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z

    private fun install(scope: TestScope, files: MemoryFiles = MemoryFiles()): FetchKit {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, """{"id":"org.example.iptv","version":"1.0.0","name":"IPTV",
                        "resources":["catalog","meta","stream"],"types":["tv"],"catalogs":[{"type":"tv","id":"channels","name":"Channels"}]}""")
                    url.endsWith("/catalog/tv/channels.json") -> AddonHttpResponse(200,
                        """{"metas":[{"id":"ch1","type":"tv","name":"One News"},{"id":"ch2","type":"tv","name":"Two Sport"}]}""")
                    url.contains("/meta/tv/ch1.json") -> AddonHttpResponse(200, """{"meta":{"id":"ch1","type":"tv","name":"One News","videos":[
                          {"id":"p1","title":"Evening news","released":"2023-11-14T22:00:00Z","runtime":"60 min"},
                          {"id":"p2","title":"Late show","released":"2023-11-15T03:10:00Z","runtime":"60 min"}]}}""")
                    else -> AddonHttpResponse(200, """{"metas":[]}""")
                }
            }),
            scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV", now = { nowMs }
        )
        kit.install("https://iptv.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun channels(scope: TestScope, kit: FetchKit): List<LiveChannelSummary> {
        var list: LiveChannelList? = null
        kit.liveTvChannels(kit.liveTvSources().single().key, null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        return list!!.channels
    }

    @Test
    fun `Live TV is offered until it is answered or turned on or off`() {
        val files = MemoryFiles()
        val kit = install(TestScope(), files)
        assertEquals("IPTV", kit.liveTvOffer())
        assertTrue(kit.answerLiveTvOffer(false))
        assertNull(kit.liveTvOffer())
        assertFalse(kit.liveTvEnabled())
        assertNull(install(TestScope(), files).liveTvOffer())

        val other = install(TestScope())
        other.setLiveTvEnabled(false)
        assertNull(other.liveTvOffer())
    }

    @Test
    fun `a reminder shows while its programme is on - and opens its channel after a restart`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = install(scope, files)
        kit.setLiveTvEnabled(true)
        val channel = channels(scope, kit).first()
        val later = LiveProgrammeSummary("Late show", nowMs + hour, nowMs + 2 * hour, null, null)
        assertTrue(kit.toggleLiveTvReminder(channel.key, later))
        assertTrue(kit.hasLiveTvReminder(channel.key, later.startMs))
        assertNull(kit.dueLiveTvReminder())

        nowMs += hour
        val again = install(TestScope(), files)
        val due = assertNotNull(again.dueLiveTvReminder())
        assertEquals("Late show", due.title)
        val opened = assertNotNull(again.answerLiveTvReminder(due.key, true))
        assertNotNull(again.liveChannelPage(opened.key))
        assertNull(again.dueLiveTvReminder())
    }

    @Test
    fun `Live TV starts on the last channel once asked to`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = install(scope, files)
        kit.liveChannelStarted(channels(scope, kit).last().key)
        assertNull(kit.liveChannelToStartOn())
        kit.setLiveTvStartsOnLastChannel(true)
        assertEquals("ch2", install(TestScope(), files).liveChannelToStartOn()?.videoId)
    }

    @Test
    fun `the guide is searched by name and by a programme later on`() {
        val scope = TestScope()
        val kit = install(scope)
        val all = channels(scope, kit)
        kit.liveTvProgrammes(all.first().key) { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        fun find(query: String): LiveGuideFound {
            var found: LiveGuideFound? = null
            kit.searchLiveGuide(all, query, nowMs - nowMs % (hour / 2), 2 * hour) { result, error -> assertNull(error); found = result }
            scope.testScheduler.advanceUntilIdle()
            return found!!
        }
        kit.guideDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(scope.testScheduler)
        assertEquals(listOf("ch2"), find("sport").channels.map { it.videoId })
        assertNull(find("sport").windowStart)
        val late = find("late show")
        assertEquals(listOf("ch1"), late.channels.map { it.videoId })
        assertEquals(1_700_017_200_000L, late.windowStart?.ms) // 03:00
        assertTrue(find("nothing like it").channels.isEmpty())
    }

    @Test
    fun `what an earlier build kept is still there`() {
        val files = MemoryFiles()
        files.write("live-tv.json", """{"enabled":true,"favourites":["s|1"],"genres":{"s":"News"},"xmltvUrls":{"https://iptv.example":"https://g.example/a.xml"}}""")
        val kit = install(TestScope(), files)
        assertTrue(kit.liveTvEnabled())
        assertEquals(listOf("s|1"), kit.liveTvFavourites())
        assertEquals("News", kit.liveTvGenre("s"))
        assertEquals("https://g.example/a.xml", kit.liveTvGuideAddons().single().guideUrl)
        assertTrue(kit.toggleLiveTvFavourite("s|1"))
        assertTrue(kit.liveTvFavourites().isEmpty())
        assertTrue(kit.liveTvEnabled())
    }
}
