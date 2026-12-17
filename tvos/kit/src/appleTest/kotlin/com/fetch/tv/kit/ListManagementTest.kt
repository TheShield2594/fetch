package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TraktConfig
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Library › Manage lists on the Apple TV, as on the Android TV: the profile's own Trakt and
 * MDBList lists created, edited, put in order (Trakt's) and deleted, the Library and Home showing
 * each change without reading the service again.
 */
class ListManagementTest {

    /** Trakt (its lists kept as they are changed) and MDBList, told apart by host. */
    private class FakeServices : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        /** Trakt's lists, in its order: id to name. */
        val traktLists = mutableListOf(7L to "Favourites")

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val url = request.url
            if (url.startsWith("https://api.mdblist.com")) return mdbList(request, url.removePrefix("https://api.mdblist.com").substringBefore('?'))
            return when {
                url.endsWith("oauth/device/code") ->
                    HttpResponse(200, """{"device_code":"dc","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""")
                url.endsWith("oauth/device/token") ->
                    HttpResponse(200, """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":7776000,"created_at":1700000000}""")
                url.endsWith("users/settings") -> HttpResponse(200, """{"user":{"username":"sean"}}""")
                "sync/watchlist/" in url -> HttpResponse(200, "[]")
                url.endsWith("users/me/lists") && request.method == "GET" -> HttpResponse(
                    200,
                    traktLists.joinToString(",", "[", "]") { (id, name) -> """{"name":"$name","privacy":"private","ids":{"trakt":$id,"slug":"s$id"}}""" }
                )
                url.endsWith("users/me/lists") && request.method == "POST" -> {
                    val body = Json.parseToJsonElement(request.body!!).jsonObject
                    val name = body["name"]!!.jsonPrimitive.content
                    traktLists += 8L to name
                    HttpResponse(
                        201,
                        """{"name":"$name","description":${body["description"]},"privacy":${body["privacy"]},"ids":{"trakt":8,"slug":"new"}}"""
                    )
                }
                url.endsWith("users/me/lists/reorder") -> {
                    // Trakt keeps the order it's sent.
                    val rank = Json.parseToJsonElement(request.body!!).jsonObject["rank"]!!.jsonArray.map { it.jsonPrimitive.long }
                    traktLists.sortBy { rank.indexOf(it.first) }
                    HttpResponse(200, """{"updated":2}""")
                }
                "users/me/lists/" in url && "/items" in url -> HttpResponse(200, "[]")
                url.endsWith("users/me/lists/7") || url.endsWith("users/me/lists/8") -> {
                    if (request.method == "DELETE") traktLists.removeAll { url.endsWith("/${it.first}") }
                    HttpResponse(if (request.method == "DELETE") 204 else 200, if (request.method == "DELETE") "" else "{}")
                }
                else -> HttpResponse(404, "")
            }
        }

        private fun mdbList(request: HttpRequest, path: String): HttpResponse = when (path) {
            "/oauth/device-authorization/" -> HttpResponse(
                200,
                """{"device_code":"dc","user_code":"MDB123","verification_uri":"https://mdblist.com/device/","expires_in":600,"interval":5}"""
            )
            "/oauth/token/" -> HttpResponse(
                200,
                """{"access_token":"mdb-access","refresh_token":"mdb-refresh","token_type":"Bearer","expires_in":3600,"scope":"write"}"""
            )
            "/user" -> HttpResponse(200, """{"user_id":5,"username":"sam"}""")
            "/watchlist/items" -> HttpResponse(200, """{"movies":[],"shows":[]}""")
            "/lists/user" -> HttpResponse(
                200,
                """[{"id":7,"name":"Favourites","user_id":5,"type":"static","private":true},{"id":8,"name":"Top","user_id":5,"dynamic":true}]"""
            )
            "/external/lists/user" -> HttpResponse(200, "[]")
            "/lists/liked" -> HttpResponse(200, """{"lists":[]}""")
            "/lists/7/items", "/lists/8/items" -> HttpResponse(200, """{"items":[]}""")
            "/lists/user/add" -> HttpResponse(200, """{"id":9,"name":"${Json.parseToJsonElement(request.body!!).jsonObject["name"]!!.jsonPrimitive.content}"}""")
            "/lists/7" -> if (request.method == "DELETE") HttpResponse(204, "") else HttpResponse(200, """{"success":true,"id":7}""")
            else -> HttpResponse(404, """{"error":"$path"}""")
        }

        fun trakt(method: String, path: String) = sent.filter { it.method == method && it.url.startsWith("https://api.trakt.tv/") && it.url.endsWith(path) }
        fun mdbList(method: String, path: String) =
            sent.filter { it.method == method && it.url.removePrefix("https://api.mdblist.com").substringBefore('?') == path }
    }

    private fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    private fun kit(scope: TestScope, http: FakeServices) = FetchKit(
        AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
        scope, MemoryFiles(), MemorySecrets(), http, "Apple TV",
        now = { 1_700_000_000_000L },
        traktConfig = TraktConfig(clientId = "trakt-id"),
        appVersion = "test",
        mdbListClientId = "mdb-id"
    )

    /** [call]'s answer once [scope] has run it, failing the test on an error. */
    private fun <T : Any> answer(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): T? {
        var result: T? = null
        call { value, error -> assertNull(error); result = value }
        scope.testScheduler.advanceUntilIdle()
        return result
    }

    /** [call]'s error once [scope] has run it. */
    private fun <T : Any> failure(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): String? {
        var message: String? = null
        call { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        return message
    }

    private fun libraryNames(scope: TestScope, kit: FetchKit, source: String) =
        answer<List<LibraryListSummary>>(scope) { kit.libraryLists(it) }!!.filter { it.source == source }.map { it.name }

    @Test
    fun `Trakt lists are created - edited - put in order and deleted - and the Library shows each change`() {
        val scope = TestScope()
        val http = FakeServices()
        val kit = kit(scope, http)
        kit.signInToTrakt(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()

        val first = answer<ListManagement>(scope) { kit.managedLists(LibrarySources.TRAKT, it) }!!
        assertEquals("Trakt", first.service)
        assertEquals(listOf("private", "link", "friends", "public"), first.privacyOptions)
        assertTrue(first.supportsDescription)
        assertTrue(first.supportsReordering)
        assertEquals(listOf("7" to "Favourites"), first.lists.map { it.id to it.name })

        val created = answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.TRAKT, "  Weekend  ", "For Saturdays", "friends", it) }!!
        val body = http.trakt("POST", "users/me/lists").single().json()
        assertEquals("Weekend", body["name"]!!.jsonPrimitive.content)
        assertEquals("For Saturdays", body["description"]!!.jsonPrimitive.content)
        assertEquals("friends", body["privacy"]!!.jsonPrimitive.content)
        assertEquals(listOf("Favourites", "Weekend"), created.lists.map { it.name })
        assertEquals("friends", created.lists[1].privacy)
        assertEquals(listOf("Trakt Watchlist", "Favourites · Trakt", "Weekend · Trakt"), libraryNames(scope, kit, LibrarySources.TRAKT))

        val edited = answer<ListManagement>(scope) { kit.updateLibraryList(LibrarySources.TRAKT, "8", "Sunday", "", "public", it) }!!
        val update = http.trakt("PUT", "users/me/lists/8").single().json()
        assertEquals("Sunday", update["name"]!!.jsonPrimitive.content)
        assertEquals("public", update["privacy"]!!.jsonPrimitive.content)
        assertEquals("Sunday", edited.lists[1].name)
        assertEquals("", edited.lists[1].listDescription)

        val moved = answer<ListManagement>(scope) { kit.moveLibraryList(LibrarySources.TRAKT, "8", true, it) }!!
        val rank = http.trakt("POST", "users/me/lists/reorder").single().json()["rank"]!!.jsonArray.map { it.jsonPrimitive.long }
        assertEquals(listOf(8L, 7L), rank)
        assertEquals(listOf("Sunday", "Favourites"), moved.lists.map { it.name })
        // Already first: nothing to send.
        answer<ListManagement>(scope) { kit.moveLibraryList(LibrarySources.TRAKT, "8", true, it) }
        assertEquals(1, http.trakt("POST", "users/me/lists/reorder").size)

        val deleted = answer<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.TRAKT, "8", it) }!!
        assertEquals(1, http.trakt("DELETE", "users/me/lists/8").size)
        assertEquals(listOf("Favourites"), deleted.lists.map { it.name })
        assertEquals(listOf("Trakt Watchlist", "Favourites · Trakt"), libraryNames(scope, kit, LibrarySources.TRAKT))
        // Read once for the shelf; each move reads Trakt's order of every list, nothing else reads them again.
        assertEquals(3, http.trakt("GET", "users/me/lists").size)
    }

    @Test
    fun `only MDBList's own static lists can be changed - private or public - with no order of their own`() {
        val scope = TestScope()
        val http = FakeServices()
        val kit = kit(scope, http)
        kit.signInToMdbList(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()

        val first = answer<ListManagement>(scope) { kit.managedLists(LibrarySources.MDBLIST, it) }!!
        assertEquals(listOf("private", "public"), first.privacyOptions)
        assertFalse(first.supportsDescription)
        assertFalse(first.supportsReordering)
        // The dynamic list is MDBList's to fill.
        assertEquals(listOf("mdblist:list:7" to "Favourites"), first.lists.map { it.id to it.name })
        assertEquals("private", first.lists.single().privacy)

        val created = answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.MDBLIST, "Weekend", "", "public", it) }!!
        val body = http.mdbList("POST", "/lists/user/add").single().json()
        assertEquals("Weekend", body["name"]!!.jsonPrimitive.content)
        assertFalse(body["private"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("Favourites", "Weekend"), created.lists.map { it.name })
        assertTrue("Weekend · MDBList" in libraryNames(scope, kit, LibrarySources.MDBLIST))

        val edited = answer<ListManagement>(scope) { kit.updateLibraryList(LibrarySources.MDBLIST, "mdblist:list:7", "Loved", "", "public", it) }!!
        val update = http.mdbList("PUT", "/lists/7").single().json()
        assertEquals("Loved", update["name"]!!.jsonPrimitive.content)
        assertFalse(update["private"]!!.jsonPrimitive.boolean)
        assertEquals("public", edited.lists.first { it.id == "mdblist:list:7" }.privacy)

        assertNotNull(failure<ListManagement>(scope) { kit.moveLibraryList(LibrarySources.MDBLIST, "mdblist:list:7", true, it) })
        assertNotNull(failure<ListManagement>(scope) { kit.updateLibraryList(LibrarySources.MDBLIST, "mdblist:list:7", "Loved", "", "friends", it) })
        assertNotNull(failure<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.MDBLIST, "mdblist:dynamic:8", it) })

        val deleted = answer<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.MDBLIST, "mdblist:list:7", it) }!!
        assertEquals(1, http.mdbList("DELETE", "/lists/7").size)
        assertEquals(listOf("Weekend"), deleted.lists.map { it.name })
    }

    @Test
    fun `nothing is changed before the service is connected - or without a name`() {
        val scope = TestScope()
        val http = FakeServices()
        val kit = kit(scope, http)

        assertEquals("Connect Trakt in Settings first", failure<ListManagement>(scope) { kit.managedLists(LibrarySources.TRAKT, it) })
        assertNotNull(failure<ListManagement>(scope) { kit.createLibraryList(LibrarySources.MDBLIST, "Weekend", "", "private", it) })
        assertNotNull(failure<ListManagement>(scope) { kit.managedLists(LibrarySources.FETCH, it) })
        assertTrue(http.sent.isEmpty())

        kit.signInToTrakt(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Give the list a name", failure<ListManagement>(scope) { kit.createLibraryList(LibrarySources.TRAKT, "   ", "", "private", it) })
        assertTrue(http.trakt("POST", "users/me/lists").isEmpty())
    }
}
