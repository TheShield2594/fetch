package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Fetch website's watchlist and lists on the Apple TV's title page, as the Android TV's list
 * buttons: where the title is, and putting it on or taking it off, without reading them again.
 */
class WebsiteListsTest {

    /** The website, with a profile whose watchlist holds tt1, a custom list, its collection and a smart list. */
    private class Website : HttpTransport {
        val sent = mutableListOf<HttpRequest>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return when (val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{},"readable":true,"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                "/lists" -> HttpResponse(
                    200,
                    """{"lists":[{"id":"w1","name":"Watchlist","kind":"watchlist"},{"id":"l2","name":"Favourites","kind":"custom"},
                        {"id":"c3","name":"Collection","kind":"collection"},{"id":"s4","name":"New this week","kind":"smart"}]}"""
                )
                "/lists/w1/items" -> if (request.method == "GET") HttpResponse(200, """{"items":[{"type":"movie","imdbId":"tt1"}]}""") else HttpResponse(201, "{}")
                "/lists/l2/items", "/lists/c3/items" -> if (request.method == "GET") HttpResponse(200, """{"items":[]}""") else HttpResponse(201, "{}")
                "/lists/w1/items/movie/tt1" -> HttpResponse(204, "")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun to(method: String, path: String) =
            sent.filter { it.method == method && it.url.removePrefix("https://fetch.example.com/api").substringBefore('?') == path }
    }

    private fun kit(scope: TestScope, website: Website, paired: Boolean = true): FetchKit {
        val secrets = MemorySecrets()
        if (paired) secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
            scope, MemoryFiles(), secrets, website, "Apple TV", appVersion = "test"
        )
        if (paired) {
            kit.sync("test") { _, error -> assertNull(error) }
            scope.testScheduler.advanceUntilIdle()
        }
        return kit
    }

    /** [call]'s answer once [scope] has run it, failing the test on an error. */
    private fun <T : Any> answer(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): T? {
        var result: T? = null
        call { value, error -> assertNull(error); result = value }
        scope.testScheduler.advanceUntilIdle()
        return result
    }

    private fun failure(scope: TestScope, call: ((ListMembership?, String?) -> Unit) -> Unit): String? {
        var message: String? = null
        call { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        return message
    }

    @Test
    fun `the title page shows the website watchlist and lists - and a change shows without reading them again`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)

        val membership = answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }!!
        assertTrue(membership.watchlisted)
        // The watchlist has its own button, and nothing can be added to a smart list.
        assertEquals(listOf("Favourites" to "l2", "Collection" to "c3"), membership.lists.map { it.name to it.key })
        assertTrue(membership.lists.none { it.contains })
        assertTrue(website.to("GET", "/lists/s4/items").isEmpty())

        val listed = answer<ListMembership>(scope) { kit.setFetchListed("l2", "movie", "tt1", "A Film", true, it) }!!
        assertTrue(listed.lists.first { it.key == "l2" }.contains)
        val body = Json.parseToJsonElement(website.to("POST", "/lists/l2/items").single().body!!).jsonObject
        assertEquals("movie", body["type"]!!.jsonPrimitive.content)
        assertEquals("tt1", body["imdbId"]!!.jsonPrimitive.content)
        assertEquals("A Film", body["title"]!!.jsonPrimitive.content)
        assertEquals("p1", website.to("POST", "/lists/l2/items").single().headers["x-profile-id"])

        val off = answer<ListMembership>(scope) { kit.setFetchWatchlisted("movie", "tt1", "A Film", false, it) }!!
        assertFalse(off.watchlisted)
        assertEquals(1, website.to("DELETE", "/lists/w1/items/movie/tt1").size)

        // Read once for all of it.
        assertEquals(1, website.to("GET", "/lists").size)
        val again = answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }!!
        assertFalse(again.watchlisted)
        assertTrue(again.lists.first { it.key == "l2" }.contains)
        assertEquals(1, website.to("GET", "/lists").size)
    }

    @Test
    fun `a series goes by its website type - and nothing is sent unpaired or for a list that is gone`() {
        val scope = TestScope()
        val website = Website()
        val unpaired = kit(scope, website, paired = false)
        assertEquals("Pair with your Fetch website to use its lists", failure(scope) { unpaired.fetchListMembership("tt1", it) })
        assertTrue(website.sent.isEmpty())

        val kit = kit(scope, website)
        answer<ListMembership>(scope) { kit.setFetchListed("c3", "series", "tmdb:42", "A Show", true, it) }
        val body = Json.parseToJsonElement(website.to("POST", "/lists/c3/items").single().body!!).jsonObject
        assertEquals("series", body["type"]!!.jsonPrimitive.content)
        assertEquals("tmdb:42", body["imdbId"]!!.jsonPrimitive.content)

        assertEquals(FetchKit.LIST_GONE, failure(scope) { kit.setFetchListed("s4", "movie", "tt1", "A Film", true, it) })
        assertTrue(website.to("POST", "/lists/s4/items").isEmpty())
    }
}
