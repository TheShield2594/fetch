package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.coroutines.delay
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
          {"type":"tv","id":"channels","name":"Channels","extra":[{"name":"genre","options":["News","Sport"]}],"extraSupported":["genre","skip"]},
          {"type":"tv","id":"countries","name":"Countries","extra":[{"name":"genre","isRequired":true,"options":["UK","US"]}]},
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
                    url.endsWith("/catalog/tv/countries/genre=UK.json") -> AddonHttpResponse(200,
                        """{"metas":[{"id":"uk1","type":"tv","name":"UK One"}]}""")
                    url.endsWith("/catalog/tv/countries/genre=US.json") -> AddonHttpResponse(200,
                        """{"metas":[{"id":"us1","type":"tv","name":"US One"},{"id":"tt1","type":"tv","name":"Same id"}]}""")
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
        val (byGenre, countries) = kit.liveTvSources()
        assertEquals(listOf("News", "Sport"), byGenre.genres)
        assertFalse(byGenre.genreRequired)
        assertEquals(listOf("UK", "US"), countries.genres)
        assertTrue(countries.genreRequired)
    }

    @Test
    fun `channels page on - and a genre with none lists them all`() {
        val scope = TestScope()
        val asked = mutableListOf<String>()
        val kit = install(scope, asked)
        val key = kit.liveTvSources().first().key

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
        // Playing an episode, as a show under the `tv` type does: not a channel until listed.
        assertFalse(kit.isLiveChannel("tv", "ch1", "ch1:1:1"))
        val channel = channels(scope, kit, kit.liveTvSources().first().key, null).channels.first()
        assertTrue(kit.isLiveChannel("tv", "ch1", "ch1:1:1"))
        // A movie under the same id is still a movie.
        assertFalse(kit.isLiveChannel("movie", "ch1"))
        assertFalse(kit.isLiveChannel("tv", "tt1", "tt1:1:1"))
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
        val channel = channels(scope, kit, kit.liveTvSources().first().key, null).channels.first()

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
        val key = kit.liveTvSources().first().key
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

    @Test
    fun `favourites are found in every genre a source needs`() {
        val scope = TestScope()
        val kit = install(scope, mutableListOf())
        val countries = kit.liveTvSources().first { it.genreRequired }.key
        // Listing without a genre reads only its first; a favourite from the second still shows.
        assertEquals(listOf("uk1"), channels(scope, kit, countries, null).channels.map { it.videoId })
        assertTrue(kit.toggleLiveTvFavourite("$countries|us1"))
        var list: LiveChannelList? = null
        kit.liveTvFavouriteChannels(countries) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("us1"), list!!.channels.map { it.videoId })
        assertTrue(kit.isLiveChannel("tv", "us1"))
    }

    @Test
    fun `live TV is not offered to a kids profile or one with an age limit`() {
        assertTrue(ProfileLimits.of(DeviceProfile(slot = 1, name = "Me")).allowsLiveTv)
        assertTrue(ProfileLimits.None.allowsLiveTv)
        assertFalse(ProfileLimits.of(DeviceProfile(slot = 2, name = "Teen", maxRating = "TEENS")).allowsLiveTv)
        assertFalse(ProfileLimits.of(DeviceProfile(slot = 3, name = "Kid", isKidsProfile = true)).allowsLiveTv)
    }

    @Test
    fun `a list that loads after another profile opens is not kept or handed back`() {
        val scope = TestScope()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val website = HttpTransport { request ->
            when (request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":2,"id":"p2","name":"Alex"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://iptv.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p2/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                "/profiles/p1/home-layout", "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv", "/profiles/p2/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, "{}")
            }
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    else -> {
                        // A slow catalog: the profile changes while it loads.
                        delay(5_000)
                        AddonHttpResponse(200, """{"metas":[{"id":"ch1","type":"tv","name":"One News"}]}""")
                    }
                }
            }),
            scope, MemoryFiles(), secrets, website, "Apple TV", now = { nowMs }
        )
        kit.sync("1.0") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        val key = kit.liveTvSources().first().key

        var list: LiveChannelList? = null
        var failure: String? = null
        kit.liveTvChannels(key, null) { result, error -> list = result; failure = error }
        scope.testScheduler.advanceTimeBy(1_000)
        assertTrue(kit.openProfile(2))
        scope.testScheduler.advanceUntilIdle()

        assertNull(list)
        assertNotNull(failure)
        assertFalse(kit.isLiveChannel("tv", "ch1", "ch1:1:1"))
    }

    @Test
    fun `a channel opened from anywhere is live by the type it plays as`() {
        val scope = TestScope()
        val kit = install(scope, mutableListOf())
        // Never listed in Live TV here (Search, Home, after a restart), so no resume point all the same.
        assertTrue(kit.isLiveChannel("channel", "x1", "x1"))
        assertTrue(kit.isLiveChannel("tv", "x1", "x1"))
        // A show under `tv` plays an episode, a film is a film.
        assertFalse(kit.isLiveChannel("tv", "tt1", "tt1:1:2"))
        assertFalse(kit.isLiveChannel("movie", "tt1", "tt1"))
        assertFalse(kit.isLiveChannel("series", "tt1", "tt1"))
    }
}
