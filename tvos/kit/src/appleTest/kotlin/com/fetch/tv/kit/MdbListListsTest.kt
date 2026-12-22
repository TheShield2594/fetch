package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An MDBList account on the Apple TV, as on the Android TV app: a device sign-in, the watchlist
 * and lists as Home rows, and the title page's watchlist and list buttons.
 */
class MdbListListsTest {

    /** MDBList, as it answers an account with a watchlist, a static and a dynamic list. */
    private class FakeMdbList : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        /** Overrides by path, ahead of the usual answers. */
        val overrides = mutableMapOf<String, (HttpRequest) -> HttpResponse>()

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.removePrefix("https://api.mdblist.com").substringBefore('?')
            overrides[path]?.let { return it(request) }
            return when (path) {
                "/oauth/device-authorization/" -> HttpResponse(
                    200,
                    """{"device_code":"dc","user_code":"MDB123","verification_uri":"https://mdblist.com/device/","expires_in":600,"interval":5}"""
                )
                "/oauth/token/" -> HttpResponse(
                    200,
                    """{"access_token":"mdb-access","refresh_token":"mdb-refresh","token_type":"Bearer","expires_in":3600,"scope":"write"}"""
                )
                "/oauth/revoke_token/" -> HttpResponse(200, "{}")
                "/user" -> HttpResponse(200, """{"user_id":5,"username":"sam"}""")
                "/watchlist/items" -> HttpResponse(200, """{"movies":[{"title":"A Film","release_year":2020,"ids":{"imdb":"tt1"}}],"shows":[]}""")
                "/lists/user" -> HttpResponse(
                    200,
                    """[{"id":7,"name":"Favourites","user_id":5,"type":"static","private":true},{"id":8,"name":"Top","user_id":5,"dynamic":true}]"""
                )
                "/external/lists/user" -> HttpResponse(200, "[]")
                "/lists/liked" -> HttpResponse(200, """{"lists":[]}""")
                "/lists/7/items" -> HttpResponse(200, """{"items":[{"mediatype":"show","title":"The Show","ids":{"imdb":"tt9"}}]}""")
                "/lists/8/items" -> HttpResponse(
                    200,
                    """{"items":[{"mediatype":"movie","title":"Picked","ids":{"imdb":"tt3"}},{"mediatype":"movie","title":"No IMDb","ids":{"tmdb":42}}]}"""
                )
                "/watchlist/items/add", "/lists/7/items/add" -> HttpResponse(200, """{"added":{"movies":1},"existing":{"movies":0},"not_found":{"movies":0}}""")
                "/watchlist/items/remove", "/lists/7/items/remove" -> HttpResponse(200, """{"removed":{"movies":1},"not_found":{"movies":0}}""")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun to(path: String) = sent.filter { it.url.removePrefix("https://api.mdblist.com").substringBefore('?') == path }
    }

    private val nowMs = 1_700_000_000_000L

    private fun kit(scope: TestScope, http: FakeMdbList, clientId: String = "mdb-id", secrets: MemorySecrets = MemorySecrets()) = FetchKit(
        AddonClient(AddonTransport { AddonHttpResponse(404, "") }),
        scope, MemoryFiles(), secrets, http, "Apple TV",
        now = { nowMs },
        appVersion = "test",
        mdbListClientId = clientId
    )

    private fun signIn(scope: TestScope, kit: FetchKit): TrackerCode? {
        var code: TrackerCode? = null
        kit.signInToMdbList(onCode = { code = it }) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return code
    }

    private fun rows(scope: TestScope, kit: FetchKit): List<CatalogRow> {
        var rows: List<CatalogRow>? = null
        kit.mdbListRows { result, error -> assertNull(error); rows = result }
        scope.testScheduler.advanceUntilIdle()
        return rows!!
    }

    private fun membership(scope: TestScope, call: ((ListMembership?, String?) -> Unit) -> Unit): ListMembership {
        var membership: ListMembership? = null
        call { result, error -> assertNull(error); membership = result }
        scope.testScheduler.advanceUntilIdle()
        return membership!!
    }

    @Test
    fun `signing in shows the code then keeps the account for the profile - signing out revokes it`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)
        assertTrue(kit.mdbListAvailable)
        assertNull(kit.mdbListAccount())

        val code = signIn(scope, kit)

        assertEquals("MDB123", code!!.userCode)
        assertEquals("https://mdblist.com/device/", code.verificationUrl)
        assertEquals("sam", kit.mdbListAccount()!!.userName)
        assertNotNull(secrets.values["mdblist.1"])
        assertEquals("Bearer mdb-access", http.to("/user").single().headers["Authorization"])

        kit.signOutOfMdbList()
        scope.testScheduler.advanceUntilIdle()
        assertNull(kit.mdbListAccount())
        assertNull(secrets.values["mdblist.1"])
        assertTrue(http.to("/oauth/revoke_token/").single().body!!.contains("token=mdb-refresh"))
    }

    @Test
    fun `a list turned off leaves Home and the list buttons until it is turned on again`() {
        val scope = TestScope()
        val kit = kit(scope, FakeMdbList())
        signIn(scope, kit)
        fun lists(): List<MdbListLibraryListSummary> {
            var lists: List<MdbListLibraryListSummary>? = null
            kit.mdbListLibraryLists { result, error -> assertNull(error); lists = result }
            scope.testScheduler.advanceUntilIdle()
            return lists!!
        }
        val favourites = lists().first { it.name == "Favourites" }
        assertTrue(lists().all { it.shown })
        assertEquals(3, rows(scope, kit).size)

        kit.setMdbListLibraryListShown(favourites.key, false)
        assertEquals(listOf("MDBList Watchlist", "Top · MDBList"), rows(scope, kit).map { it.title })
        assertTrue(membership(scope) { kit.mdbListMembership("series", "tt9", it) }.lists.isEmpty())
        assertFalse(lists().first { it.key == favourites.key }.shown)

        kit.setMdbListLibraryListShown(favourites.key, true)
        assertEquals(3, rows(scope, kit).size)
    }

    @Test
    fun `a build without an MDBList client id offers no sign-in`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http, clientId = " ")
        assertFalse(kit.mdbListAvailable)
        var message: String? = null
        kit.signInToMdbList(onCode = {}) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("This build has no MDBList client id", message)
        assertTrue(http.sent.isEmpty())
    }

    @Test
    fun `Home shows the watchlist then each list - titles without an IMDb id left out`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        // Not connected: no rows, and MDBList isn't asked.
        assertTrue(rows(scope, kit).isEmpty())
        assertTrue(http.sent.isEmpty())
        signIn(scope, kit)

        val rows = rows(scope, kit)

        assertEquals(listOf("MDBList Watchlist", "Favourites · MDBList", "Top · MDBList"), rows.map { it.title })
        assertEquals(listOf("tt1"), rows[0].items.map { it.id })
        assertEquals("movie", rows[0].items.single().type)
        assertEquals("series", rows[1].items.single().type)
        assertEquals(listOf("tt3"), rows[2].items.map { it.id })
        assertEquals("Bearer mdb-access", http.to("/watchlist/items").single().headers["Authorization"])

        // Read again within five minutes: MDBList isn't asked again.
        rows(scope, kit)
        assertEquals(1, http.to("/watchlist/items").size)
    }

    @Test
    fun `the title page puts it on and off the watchlist and the profile's own lists - shown without reading again`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        signIn(scope, kit)

        val start = membership(scope) { kit.mdbListMembership("movie", "tt1", it) }
        assertTrue(start.watchlisted)
        // Only its own static lists can be changed: the dynamic one isn't offered.
        assertEquals(listOf("Favourites"), start.lists.map { it.name })
        assertFalse(start.lists.single().contains)

        val off = membership(scope) { kit.setMdbListWatchlisted("movie", "tt1", "A Film", false, it) }
        assertFalse(off.watchlisted)
        assertEquals(
            Json.parseToJsonElement("""{"movies":[{"ids":{"imdb":"tt1"}}]}"""),
            Json.parseToJsonElement(http.to("/watchlist/items/remove").single().body!!)
        )

        val listed = membership(scope) { kit.setMdbListListed(7L, "movie", "tt1", "A Film", true, it) }
        assertTrue(listed.lists.single().contains)
        assertEquals(
            Json.parseToJsonElement("""{"movies":[{"imdb":"tt1"}]}"""),
            Json.parseToJsonElement(http.to("/lists/7/items/add").single().body!!)
        )

        val rows = rows(scope, kit)
        assertTrue(rows.none { it.title == "MDBList Watchlist" })
        assertEquals(listOf("tt1", "tt9"), rows.single { it.title == "Favourites · MDBList" }.items.map { it.id })
        assertEquals(1, http.to("/watchlist/items").size)
    }

    @Test
    fun `a list it can't change is refused here - nothing goes to MDBList`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        signIn(scope, kit)
        var message: String? = null
        kit.setMdbListListed(8L, "movie", "tt1", "A Film", true) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("That MDBList list can't be changed from here", message)
        assertTrue(http.to("/lists/8/items/add").isEmpty())
    }

    @Test
    fun `a token MDBList refuses is refreshed once - a refresh it refuses signs the profile out`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        signIn(scope, kit)
        http.overrides["/watchlist/items"] = { request ->
            if (request.headers["Authorization"] == "Bearer mdb-access") HttpResponse(401, """{"error":"invalid_token"}""")
            else HttpResponse(200, """{"movies":[],"shows":[]}""")
        }
        http.overrides["/oauth/token/"] = {
            HttpResponse(200, """{"access_token":"mdb-access-2","refresh_token":"mdb-refresh-2","token_type":"Bearer","expires_in":3600,"scope":"write"}""")
        }

        rows(scope, kit)

        assertEquals(listOf("Bearer mdb-access", "Bearer mdb-access-2"), http.to("/watchlist/items").map { it.headers["Authorization"] })
        assertTrue(http.to("/oauth/token/").last().body!!.contains("grant_type=refresh_token"))
        assertEquals("sam", kit.mdbListAccount()!!.userName)

        // Refused again, and the refresh with it: signed out.
        http.overrides["/watchlist/items/add"] = { HttpResponse(401, """{"error":"invalid_token"}""") }
        http.overrides["/oauth/token/"] = { HttpResponse(400, """{"error":"invalid_grant"}""") }
        var message: String? = null
        kit.setMdbListWatchlisted("movie", "tt1", "A Film", true) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Connect MDBList in Settings first", message)
        assertNull(kit.mdbListAccount())
    }
}
