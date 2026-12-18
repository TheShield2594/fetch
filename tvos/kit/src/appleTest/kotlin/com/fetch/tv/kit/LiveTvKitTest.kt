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

/** Live TV from addon channels, as the Android TV's Live TV tab: sources, channels, guide and choices. */
class LiveTvKitTest {

    private val manifest = """{"id":"org.example.iptv","version":"1.0.0","name":"IPTV","resources":["catalog","meta","stream"],"types":["tv","movie"],
        "catalogs":[
          {"type":"tv","id":"channels","name":"Channels","extra":[{"name":"genre","options":["News","Sport"]},{"name":"skip"}]},
          {"type":"movie","id":"films","name":"Films"}
        ]}"""

    private val nowMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z

    private fun install(scope: TestScope, asked: MutableList<String>, files: MemoryFiles = MemoryFiles()): FetchKit {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                asked += url
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    url.endsWith("/catalog/tv/channels.json") -> AddonHttpResponse(200,
                        """{"metas":[{"id":"ch1","type":"tv","name":"One News","logo":"https://img.example/1.png"},{"id":"ch2","type":"tv","name":"Two Sport"}]}""")
                    url.endsWith("/catalog/tv/channels/genre=Sport.json") -> AddonHttpResponse(200,
                        """{"metas":[{"id":"ch2","type":"tv","name":"Two Sport"}]}""")
                    url.contains("/meta/tv/ch1.json") -> AddonHttpResponse(200,
                        """{"meta":{"id":"ch1","type":"tv","name":"One News","videos":[
                          {"id":"p0","title":"Morning","released":"2023-11-14T20:00:00Z","runtime":"60 min"},
                          {"id":"p1","title":"Evening news","released":"2023-11-14T22:00:00Z","runtime":"60 min"},
                          {"id":"p2","title":"Late show","released":"2023-11-14T23:00:00Z"}
                        ]}}""")
                    else -> AddonHttpResponse(200, """{"metas":[]}""")
                }
            }),
            scope, files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV",
            now = { nowMs }
        )
        kit.install("https://iptv.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun channels(scope: TestScope, kit: FetchKit, key: String, genre: String?): LiveChannelList {
        var list: LiveChannelList? = null
        kit.liveTvChannels(key, genre) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        return list!!
    }

    @Test
    fun `only live catalogs are sources - with their genres`() {
        val scope = TestScope()
        val kit = install(scope, mutableListOf())
        val source = kit.liveTvSources().single()
        assertEquals(listOf("News", "Sport"), source.genres)
        assertFalse(source.genreRequired)
    }

    @Test
    fun `channels page on - and a genre with none lists them all`() {
        val scope = TestScope()
        val asked = mutableListOf<String>()
        val kit = install(scope, asked)
        val key = kit.liveTvSources().single().key

        val all = channels(scope, kit, key, null)
        assertEquals(listOf("ch1", "ch2"), all.channels.map { it.videoId })
        assertFalse(all.genreWidened)
        assertTrue(asked.any { it.endsWith("/catalog/tv/channels/skip=2.json") })
        assertEquals("https://img.example/1.png", all.channels.first().logo)

        assertEquals(listOf("ch2"), channels(scope, kit, key, "Sport").channels.map { it.videoId })

        val widened = channels(scope, kit, key, "News")
        assertTrue(widened.genreWidened)
        assertEquals(2, widened.channels.size)
    }

    @Test
    fun `a listed channel is live - and its page comes from the catalog`() {
        val scope = TestScope()
        val kit = install(scope, mutableListOf())
        assertFalse(kit.isLiveChannel("ch1"))
        val channel = channels(scope, kit, kit.liveTvSources().single().key, null).channels.first()
        assertTrue(kit.isLiveChannel("ch1"))
        assertFalse(kit.isLiveChannel("tt1"))
        val page = assertNotNull(kit.liveChannelPage(channel.key))
        assertEquals("ch1", page.id)
        assertEquals("tv", page.type)
        assertEquals("One News", page.name)
        assertNull(kit.liveChannelPage("addon:gone|ch9"))
    }

    @Test
    fun `the guide is read from the channel's meta - from what is on now`() {
        val scope = TestScope()
        val asked = mutableListOf<String>()
        val kit = install(scope, asked)
        val channel = channels(scope, kit, kit.liveTvSources().single().key, null).channels.first()

        var guide: List<LiveProgrammeSummary>? = null
        kit.liveTvProgrammes(channel.key) { result, error -> assertNull(error); guide = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("Evening news", "Late show"), guide!!.map { it.title })
        assertEquals(nowMs - 13 * 60_000L - 20_000L + 60 * 60_000L, guide!!.first().endMs)

        // Read once for the half hour.
        val metaReads = asked.count { it.contains("/meta/") }
        kit.liveTvProgrammes(channel.key) { result, error -> assertNull(error); guide = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(metaReads, asked.count { it.contains("/meta/") })

        var unknown: List<LiveProgrammeSummary>? = null
        kit.liveTvProgrammes("addon:gone|ch9") { result, error -> assertNull(error); unknown = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(unknown!!.isEmpty())
    }

    @Test
    fun `the tab - favourites and genres are kept for the profile`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = install(scope, mutableListOf(), files)
        val key = kit.liveTvSources().single().key
        assertFalse(kit.liveTvEnabled())

        assertTrue(kit.setLiveTvEnabled(true))
        assertTrue(kit.toggleLiveTvFavourite("$key|ch2"))
        assertTrue(kit.setLiveTvGenre(key, "Sport"))

        val again = install(TestScope(), mutableListOf(), files)
        assertTrue(again.liveTvEnabled())
        assertEquals(listOf("$key|ch2"), again.liveTvFavourites())
        assertEquals("Sport", again.liveTvGenre(key))

        assertTrue(again.toggleLiveTvFavourite("$key|ch2"))
        assertTrue(again.liveTvFavourites().isEmpty())
        assertTrue(again.setLiveTvGenre(key, null))
        assertNull(again.liveTvGenre(key))
    }
}
