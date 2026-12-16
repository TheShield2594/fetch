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

/**
 * MDBList ratings on the Apple TV: a new device takes the profile's MDBList settings and key from
 * the website, with nothing to set up here, and shows the providers it shows, in its order.
 */
class MdbListTest {

    private class Network(var mdbList: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        var keys = mapOf(
            "p1" to """{"keys":{"mdblist_api_key":"mdb-key"},"readable":true,"version":1}""",
            "p2" to """{"keys":{},"readable":true,"version":0}"""
        )

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            if (request.url.startsWith("https://api.mdblist.com/")) return mdbList(request)
            return when (val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"},{"slot":2,"id":"p2","name":"Alex"}]}""")
                "/profiles/p1/addons", "/profiles/p2/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                "/profiles/p1/home-layout", "/profiles/p2/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv", "/profiles/p2/settings/tv" -> HttpResponse(200, SETTINGS)
                "/profiles/p1/provider-keys" -> HttpResponse(200, keys.getValue("p1"))
                "/profiles/p2/provider-keys" -> HttpResponse(200, keys.getValue("p2"))
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun mdbListRequests() = sent.filter { it.url.startsWith("https://api.mdblist.com/") }
    }

    private val film = """{"title":"A Film","ids":{"imdb":"tt1"},"ratings":[
        {"source":"imdb","value":8.1},{"source":"trakt","value":84},{"source":"tomatoes","value":93},{"source":"metacritic","value":null}],
        "keywords":[{"name":"certified-fresh"}]}"""

    private fun kit(scope: TestScope, network: Network, paired: Boolean = true): FetchKit {
        val secrets = MemorySecrets()
        if (paired) secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        return FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
            scope, MemoryFiles(), secrets, network, "Apple TV", appVersion = "test"
        )
    }

    private fun sync(scope: TestScope, kit: FetchKit) {
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun ratings(scope: TestScope, kit: FetchKit, type: String = "movie", id: String = "tt1"): List<RatingBadge> {
        var result: List<RatingBadge>? = null
        kit.ratings(type, id) { badges, error -> assertNull(error); result = badges }
        scope.testScheduler.advanceUntilIdle()
        return result!!
    }

    @Test
    fun `a new Apple TV shows the profile's ratings once it has synced - in its order with its providers`() {
        val scope = TestScope()
        val network = Network { HttpResponse(200, film) }
        val kit = kit(scope, network)
        // Nothing synced yet: no key, so MDBList isn't asked.
        assertTrue(ratings(scope, kit).isEmpty())
        assertTrue(network.mdbListRequests().isEmpty())

        sync(scope, kit)
        val badges = ratings(scope, kit)

        // The website's order (Rotten Tomatoes first), Trakt hidden there, Metacritic without a value.
        assertEquals(listOf("tomatoes", "imdb"), badges.map { it.provider })
        assertEquals(listOf("93%", "8.1"), badges.map { it.text })
        assertEquals(listOf("Rotten Tomatoes", "IMDb"), badges.map { it.label })
        assertEquals("Certified Fresh", badges[0].status)
        assertNull(badges[1].status)
        val asked = network.mdbListRequests().single()
        assertTrue(asked.url.startsWith("https://api.mdblist.com/imdb/movie/tt1?"), asked.url)
        assertTrue("apikey=mdb-key" in asked.url, asked.url)

        // Read once a session.
        ratings(scope, kit)
        assertEquals(1, network.mdbListRequests().size)
    }

    @Test
    fun `no ratings without a key - unpaired - for a title without an IMDb id - or when MDBList fails`() {
        val scope = TestScope()
        val network = Network { HttpResponse(500, "") }
        val unpaired = kit(scope, network, paired = false)
        assertTrue(ratings(scope, unpaired).isEmpty())

        val kit = kit(scope, network)
        sync(scope, kit)
        assertTrue(ratings(scope, kit, "series", "kitsu:1").isEmpty())
        assertTrue(network.mdbListRequests().isEmpty())
        // MDBList down: nothing shown, no error, and asked again next time.
        assertTrue(ratings(scope, kit).isEmpty())
        assertTrue(ratings(scope, kit).isEmpty())
        assertEquals(2, network.mdbListRequests().size)

        // Alex has no MDBList key on the website.
        assertTrue(kit.openProfile(2))
        sync(scope, kit)
        network.mdbList = { HttpResponse(200, film) }
        assertTrue(ratings(scope, kit, id = "tt2").isEmpty())
        assertEquals(2, network.mdbListRequests().size)
    }

    @Test
    fun `a key removed on the website stops the ratings`() {
        val scope = TestScope()
        val network = Network { HttpResponse(200, film) }
        val kit = kit(scope, network)
        sync(scope, kit)
        assertEquals(2, ratings(scope, kit).size)

        network.keys = network.keys + ("p1" to """{"keys":{},"readable":true,"version":2}""")
        sync(scope, kit)
        assertTrue(ratings(scope, kit).isEmpty())
    }

    private companion object {
        const val SETTINGS = """{"settings":{"features":{"mdblist_settings":{
            "mdblist_enabled":{"value":true},"mdblist_show_trakt":{"value":false},
            "mdblist_rating_order":{"value":"tomatoes,imdb,trakt,metacritic"}}}},"version":1}"""
    }
}
