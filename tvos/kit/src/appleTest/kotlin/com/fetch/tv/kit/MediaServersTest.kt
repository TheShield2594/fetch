package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaServersTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private val movieItem = """{"Id":"m1","Name":"The Matrix","Type":"Movie","RunTimeTicks":81600000000,"ProviderIds":{"Imdb":"tt0133093"},
        "MediaSources":[{"Id":"src-hd","Path":"/media/The.Matrix.1080p.mkv","Size":10000000000,
          "MediaStreams":[{"Type":"Video","Codec":"h264","Width":1920,"Height":1080},{"Type":"Audio","Codec":"ac3","Channels":6}]}]}"""

    /** A Jellyfin server at http://den:8096 with one movie library. */
    private class Jellyfin(private val movie: String) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix("http://den:8096").substringBefore('?')
            return when (path) {
                "/System/Info/Public" -> HttpResponse(200, """{"ServerName":"Den","Version":"10.9.11","ProductName":"Jellyfin Server","Id":"srv-1"}""")
                "/Users/AuthenticateByName" -> HttpResponse(200, """{"User":{"Id":"u1","Name":"bob"},"AccessToken":"tok-1","ServerId":"srv-1"}""")
                "/UserViews" -> HttpResponse(200, """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"}]}""")
                // Recently added (newest first), else a title search.
                "/Items" -> if ("sortBy=DateCreated" in request.url) {
                    HttpResponse(200, """{"Items":[{"Id":"m9","Name":"Home Video","Type":"Movie","ProviderIds":{}}]}""")
                } else {
                    HttpResponse(200, """{"Items":[{"Id":"m1","Name":"The Matrix","ProviderIds":{"Imdb":"tt0133093"}}]}""")
                }
                "/Items/m1" -> HttpResponse(200, movie)
                "/Items/m9" -> HttpResponse(200, """{"Id":"m9","Name":"Home Video","Type":"Movie","MediaSources":[{"Id":"src9","Path":"/media/home.mkv","MediaStreams":[]}]}""")
                else -> HttpResponse(204, "")
            }
        }

        fun sentTo(path: String) = sent.filter { it.url.removePrefix("http://den:8096").substringBefore('?') == path }
    }

    private fun kit(scope: TestScope, server: Jellyfin, secrets: MemorySecrets = MemorySecrets()) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, """{"meta":{"id":"tt0133093","type":"movie","name":"The Matrix","releaseInfo":"1999"}}""")
                "/stream/" in url -> AddonHttpResponse(200, """{"streams":[{"name":"1080p","title":"The.Matrix.1999.mkv","url":"https://cdn.example/1.mkv"}]}""")
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), secrets, server, "Living room"
    )

    private fun signIn(scope: TestScope, kit: FetchKit): MediaServerSummary {
        var server: MediaServerSummary? = null
        kit.signInToMediaServer("jellyfin", "den:8096", "bob", "pw") { result, error -> assertNull(error); server = result }
        scope.testScheduler.advanceUntilIdle()
        return server!!
    }

    @Test
    fun `a jellyfin sign-in lists the server with its libraries and keeps it in the keychain`() {
        val scope = TestScope()
        val secrets = MemorySecrets()
        val server = Jellyfin(movieItem)
        val kit = kit(scope, server, secrets)
        val added = signIn(scope, kit)
        assertEquals("Jellyfin · Den", added.label)
        assertEquals(listOf("Movies"), added.libraries.map { it.name })
        assertEquals(listOf(added.id), kit.mediaServers().map { it.id })
        assertTrue(secrets.values.keys.any { it.startsWith("mediaservers.") })
        // The server lists this Apple TV by its name.
        val header = server.sentTo("/Users/AuthenticateByName").single().headers.values.joinToString()
        assertTrue(header.contains("Client=\"Fetch for Apple TV\"") && header.contains("Device=\"Living room\""), header)

        assertNull(kit.setMediaServerLibrary(added.id, "lib-m", false))
        assertEquals(false, kit.mediaServers().single().libraries.single().selected)
        assertNull(kit.removeMediaServer(added.id))
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.mediaServers().isEmpty())
        assertTrue(secrets.values.keys.none { it.startsWith("mediaservers.") })

        var refused: String? = null
        kit.signInToMediaServer("plex", "den", "bob", "pw") { _, error -> refused = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Pick Jellyfin or Emby", refused)
    }

    /** A Keychain that stops taking changes once [frozen]. */
    private class StuckSecrets : MemorySecrets() {
        var frozen = false
        override fun write(key: String, value: String?) {
            if (!frozen) super.write(key, value)
        }
    }

    @Test
    fun `a change the keychain refuses comes back as a message - the server stays`() {
        val scope = TestScope()
        val secrets = StuckSecrets()
        val kit = kit(scope, Jellyfin(movieItem), secrets)
        val added = signIn(scope, kit)
        secrets.frozen = true
        assertEquals("Couldn't save the media server sign-in on this device.", kit.setMediaServerEnabled(added.id, false))
        assertEquals("Couldn't forget the media server sign-in on this device.", kit.removeMediaServer(added.id))
        assertEquals(listOf(true), kit.mediaServers().map { it.enabled })
    }

    @Test
    fun `the server's copy joins the addons' sources and is ranked first - its stop is reported`() {
        val scope = TestScope()
        val server = Jellyfin(movieItem)
        val kit = kit(scope, server)
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        signIn(scope, kit)
        kit.meta("movie", "tt0133093") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        val answers = mutableListOf<AddonStreams>()
        var done = false
        kit.streams("movie", "tt0133093", onAnswer = { answers += it }, onDone = { done = true })
        scope.testScheduler.advanceUntilIdle()

        assertTrue(done)
        assertEquals(setOf("Example", "Jellyfin · Den"), answers.map { it.addonName }.toSet())
        val own = answers.single { it.addonName == "Jellyfin · Den" }.streams.single()
        assertTrue(own.url!!.startsWith("http://den:8096/Videos/m1/stream?"))
        // The title the server was searched for came from the detail page.
        assertEquals("The Matrix", server.sentTo("/Items").single().url.substringAfter("searchTerm=").substringBefore('&').replace("%20", " "))
        assertEquals(own.url, kit.rankSources(answers).sources.first().source.url)

        kit.reportToMediaServer(own.url!!, 8_100_000L, 8_160_000L)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, server.sentTo("/Sessions/Playing/Stopped").size)
        assertEquals(1, server.sentTo("/UserPlayedItems/m1").size)
    }

    @Test
    fun `recently added rows open server-only titles that play from the server alone`() {
        val scope = TestScope()
        val server = Jellyfin(movieItem)
        val kit = kit(scope, server)
        signIn(scope, kit)
        var rows: List<CatalogRow>? = null
        kit.mediaServerRows { result, error -> assertNull(error); rows = result }
        scope.testScheduler.advanceUntilIdle()
        val row = rows!!.single()
        assertEquals("Recently added in Movies · Den", row.title)
        val item = row.items.single()
        assertTrue(item.id.startsWith("srv1:"))

        var detail: MetaDetail? = null
        kit.meta(item.type, item.id) { result, error -> assertNull(error); detail = result }
        val answers = mutableListOf<AddonStreams>()
        kit.streams(item.type, item.id, onAnswer = { answers += it }, onDone = {})
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Home Video", detail!!.name)
        assertEquals("Jellyfin · Den", answers.single().addonName)
        assertTrue(answers.single().streams.single().url!!.contains("/Videos/m9/stream"))
    }
}
