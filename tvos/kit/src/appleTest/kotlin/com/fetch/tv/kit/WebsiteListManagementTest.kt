package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CompletableDeferred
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
 * Library › Manage lists for the profile's lists on the Fetch website, as the Android TV's: every
 * list but the watchlist, made, renamed and deleted on the website, each private to the profile.
 */
class WebsiteListManagementTest {

    /** The website, keeping the profile's lists as they are changed. */
    private class Website : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        val lists = mutableListOf(
            Triple("w1", "Watchlist", "watchlist"),
            Triple("l2", "Favourites", "custom"),
            Triple("c3", "Collection", "collection"),
            Triple("s4", "New this week", "smart")
        )
        val descriptions = mutableMapOf<String, String>()
        /** Reading the lists fails (500) while set. */
        var listsDown = false
        /** Held until completed: a title page's read of list l2's titles. */
        var holdItems: CompletableDeferred<Unit>? = null

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')
            return when {
                path == "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                path == "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[],"version":0}""")
                path == "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                path == "/profiles/p1/settings/tv" -> HttpResponse(200, """{"settings":{},"version":0}""")
                path == "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{},"readable":true,"version":0}""")
                path == "/devices/me/report" -> HttpResponse(200, "{}")
                path == "/lists" && request.method == "GET" && listsDown -> HttpResponse(500, """{"error":"down"}""")
                path == "/lists" && request.method == "GET" -> HttpResponse(200, """{"lists":[${lists.joinToString(",") { json(it) }}]}""")
                path == "/lists" && request.method == "POST" -> {
                    val body = Json.parseToJsonElement(request.body!!).jsonObject
                    val list = Triple("n${lists.size + 1}", body["name"]!!.jsonPrimitive.content, body["kind"]!!.jsonPrimitive.content)
                    lists += list
                    body["description"]?.let { descriptions[list.first] = it.jsonPrimitive.content }
                    HttpResponse(201, """{"list":${json(list)}}""")
                }
                path.endsWith("/items") -> {
                    if (path == "/lists/l2/items") holdItems?.await()
                    HttpResponse(200, """{"items":[]}""")
                }
                path.startsWith("/lists/") -> {
                    val id = path.removePrefix("/lists/")
                    val index = lists.indexOfFirst { it.first == id }
                    when {
                        index < 0 -> HttpResponse(404, """{"error":"No such list"}""")
                        request.method == "PATCH" -> {
                            val body = Json.parseToJsonElement(request.body!!).jsonObject
                            lists[index] = lists[index].copy(second = body["name"]!!.jsonPrimitive.content)
                            descriptions[id] = body["description"]!!.jsonPrimitive.content
                            HttpResponse(200, "{}")
                        }
                        request.method == "DELETE" && lists[index].third != "custom" ->
                            HttpResponse(409, """{"error":"The profile's ${lists[index].second.lowercase()} can't be deleted"}""")
                        request.method == "DELETE" -> {
                            lists.removeAt(index)
                            HttpResponse(204, "")
                        }
                        else -> HttpResponse(405, "{}")
                    }
                }
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        private fun json(list: Triple<String, String, String>): String {
            val note = descriptions[list.first]?.let { ""","description":"$it"""" } ?: ""
            return """{"id":"${list.first}","name":"${list.second}","kind":"${list.third}"$note}"""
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

    /** [call]'s answer and error once [scope] has run it. */
    private fun <T : Any> outcome(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): Pair<T?, String?> {
        var result: Pair<T?, String?> = null to "never answered"
        call { value, error -> result = value to error }
        scope.testScheduler.advanceUntilIdle()
        return result
    }

    private fun <T : Any> answer(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): T {
        val (value, error) = outcome(scope, call)
        assertNull(error)
        return value!!
    }

    @Test
    fun `every website list but the watchlist is managed - private to the profile and with a description`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)

        val management = answer<ListManagement>(scope) { kit.managedLists(LibrarySources.FETCH, it) }
        assertEquals(LibrarySources.FETCH, management.source)
        assertEquals(listOf(ListPrivacy.PRIVATE), management.privacyOptions)
        assertTrue(management.supportsDescription)
        assertFalse(management.supportsReordering)
        assertEquals(listOf("l2", "c3", "s4"), management.lists.map { it.id })
        assertTrue(management.lists.all { it.privacy == ListPrivacy.PRIVATE })
    }

    @Test
    fun `a list made or renamed on the website shows on the title page at once`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)
        // The title page reads the lists once and keeps them.
        answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }

        val made = answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.FETCH, "  Picks ", " For the weekend ", ListPrivacy.PRIVATE, it) }
        val body = Json.parseToJsonElement(website.to("POST", "/lists").single().body!!).jsonObject
        assertEquals("Picks", body["name"]!!.jsonPrimitive.content)
        assertEquals("custom", body["kind"]!!.jsonPrimitive.content)
        assertEquals("For the weekend", body["description"]!!.jsonPrimitive.content)
        assertEquals("p1", website.to("POST", "/lists").single().headers["x-profile-id"])
        val picks = made.lists.single { it.name == "Picks" }
        assertEquals("For the weekend", picks.listDescription)
        assertTrue(answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }.lists.any { it.name == "Picks" })

        val renamed = answer<ListManagement>(scope) { kit.updateLibraryList(LibrarySources.FETCH, "l2", "Best ever", "", ListPrivacy.PRIVATE, it) }
        val patch = Json.parseToJsonElement(website.to("PATCH", "/lists/l2").single().body!!).jsonObject
        assertEquals("Best ever", patch["name"]!!.jsonPrimitive.content)
        assertEquals("", patch["description"]!!.jsonPrimitive.content)
        assertEquals("Best ever", renamed.lists.single { it.id == "l2" }.name)
        assertEquals(listOf("Best ever", "Collection", "Picks"), answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }.lists.map { it.name })
    }

    @Test
    fun `deleting says what the website says - and the watchlist or a list that is gone is never sent`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)

        val left = answer<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.FETCH, "l2", it) }
        assertEquals(1, website.to("DELETE", "/lists/l2").size)
        assertEquals(listOf("c3", "s4"), left.lists.map { it.id })

        assertEquals("The profile's collection can't be deleted", outcome<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.FETCH, "c3", it) }.second)

        assertEquals(FetchKit.LIST_GONE, outcome<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.FETCH, "w1", it) }.second)
        assertEquals(FetchKit.LIST_GONE, outcome<ListManagement>(scope) { kit.updateLibraryList(LibrarySources.FETCH, "l2", "Back", "", ListPrivacy.PRIVATE, it) }.second)
        assertTrue(website.to("DELETE", "/lists/w1").isEmpty())
        assertTrue(website.to("PATCH", "/lists/l2").isEmpty())

        // Website lists are never shared.
        assertEquals(
            "That privacy isn't one this service has",
            outcome<ListManagement>(scope) { kit.createLibraryList(LibrarySources.FETCH, "Open", "", ListPrivacy.PUBLIC, it) }.second
        )
        assertTrue(website.to("POST", "/lists").isEmpty())
    }

    @Test
    fun `a list made while the lists can't be read again is shown made - never made twice`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)
        answer<ListManagement>(scope) { kit.managedLists(LibrarySources.FETCH, it) }

        website.listsDown = true
        val made = answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.FETCH, "Picks", "", ListPrivacy.PRIVATE, it) }
        assertEquals(listOf("l2", "c3", "s4", "n5"), made.lists.map { it.id })
        assertEquals(1, website.to("POST", "/lists").size)

        // A change that failed still says so.
        assertEquals(
            "down",
            outcome<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.FETCH, "l2", it) }.second
        )
    }

    @Test
    fun `a title page read begun before a change doesn't keep the lists from before it`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website)
        val hold = CompletableDeferred<Unit>()
        website.holdItems = hold
        var early: ListMembership? = null
        kit.fetchListMembership("tt1") { value, error -> assertNull(error); early = value }
        scope.testScheduler.advanceUntilIdle()
        assertNull(early)

        answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.FETCH, "Picks", "", ListPrivacy.PRIVATE, it) }
        hold.complete(Unit)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(early!!.lists.none { it.name == "Picks" })

        website.holdItems = null
        val reads = website.to("GET", "/lists").size
        assertTrue(answer<ListMembership>(scope) { kit.fetchListMembership("tt1", it) }.lists.any { it.name == "Picks" })
        assertEquals(reads + 1, website.to("GET", "/lists").size)
    }

    @Test
    fun `nothing is sent while unpaired`() {
        val scope = TestScope()
        val website = Website()
        val kit = kit(scope, website, paired = false)
        assertEquals(
            "Pair with your Fetch website to use its lists",
            outcome<ListManagement>(scope) { kit.createLibraryList(LibrarySources.FETCH, "Picks", "", ListPrivacy.PRIVATE, it) }.second
        )
        assertEquals("Pair with your Fetch website to use its lists", outcome<ListManagement>(scope) { kit.managedLists(LibrarySources.FETCH, it) }.second)
        assertTrue(website.sent.isEmpty())
    }
}
