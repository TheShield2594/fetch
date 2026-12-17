package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.SimklConfig
import com.fetch.tv.data.tracking.TraktConfig
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Simkl on the Apple TV: a PIN sign-in, scrobbles, "Mark watched" and Continue Watching, by the
 * same rules as Trakt's (TraktTest), and both at once.
 */
class SimklTest {

    /** Trakt and Simkl, told apart by host. */
    private class FakeTrackers(var answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }

        /** Simkl requests to [path] (its query string left out). */
        fun simkl(path: String) = sent.filter { it.url.startsWith("https://api.simkl.com/$path?") }
        fun trakt(path: String) = sent.filter { it.url.startsWith("https://api.trakt.tv/") && it.url.endsWith(path) }
    }

    private fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject
    private fun HttpRequest.isSimkl(path: String) = url.startsWith("https://api.simkl.com/$path?")

    private val nowMs = 1_700_000_000_000L
    private val nowSec = nowMs / 1000

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt","kitsu:"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private val seriesMeta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""

    private val movieMeta = """{"meta":{"id":"tt1","type":"movie","name":"A Film","releaseInfo":"2020"}}"""

    private fun kit(
        scope: TestScope,
        http: FakeTrackers,
        simklId: String = "simkl-id",
        secrets: MemorySecrets = MemorySecrets()
    ) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/movie/" in url -> AddonHttpResponse(200, movieMeta)
                "/meta/series/kitsu" in url -> AddonHttpResponse(200, seriesMeta.replace("tt9", "kitsu:9").replace(""""type":"series",""", """"type":"series","imdb_id":"tt9","""))
                "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), secrets, http, "Apple TV",
        now = { nowMs },
        traktConfig = TraktConfig(clientId = "trakt-id"),
        simklConfig = SimklConfig(clientId = simklId),
        appVersion = "test"
    )

    /** Simkl (and Trakt) as they answer a sign-in that goes through, Simkl's after [pendingPolls]. */
    private fun signInAnswers(pendingPolls: Int = 0): (HttpRequest) -> HttpResponse {
        var polls = 0
        return { request ->
            when {
                request.isSimkl("oauth/pin") ->
                    HttpResponse(200, """{"result":"OK","user_code":"ABCDE","verification_url":"https://simkl.com/pin/","expires_in":900,"interval":5}""")
                request.isSimkl("oauth/pin/ABCDE") ->
                    if (polls++ < pendingPolls) HttpResponse(200, """{"result":"KO","message":"Authorization pending"}""")
                    else HttpResponse(200, """{"result":"OK","access_token":"simkl-token"}""")
                request.isSimkl("users/settings") -> HttpResponse(200, """{"user":{"name":"sam"}}""")
                request.url.endsWith("oauth/device/code") ->
                    HttpResponse(200, """{"device_code":"dc","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""")
                request.url.endsWith("oauth/device/token") ->
                    HttpResponse(200, """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":7776000,"created_at":$nowSec}""")
                request.url.endsWith("users/settings") -> HttpResponse(200, """{"user":{"username":"sean"}}""")
                else -> HttpResponse(201, "{}")
            }
        }
    }

    /** Simkl's answers once signed in: a film 40% in, and the show's first episode watched. */
    private fun withHistory(signIn: (HttpRequest) -> HttpResponse): (HttpRequest) -> HttpResponse = { request ->
        when {
            request.isSimkl("sync/playback") -> HttpResponse(
                200,
                """[{"progress":40,"paused_at":"2023-11-14T12:00:00Z","movie":{"title":"A Film","year":2020,"ids":{"imdb":"tt1"}}}]"""
            )
            request.isSimkl("sync/all-items/shows") -> HttpResponse(
                200,
                """{"shows":[{"status":"watching","show":{"title":"The Show","ids":{"imdb":"tt9"}},
                   "seasons":[{"number":1,"episodes":[{"number":1,"watched_at":"2023-11-13T12:00:00Z"}]}]}]}"""
            )
            request.url.startsWith("https://api.simkl.com/sync/all-items/") -> HttpResponse(200, "null")
            else -> signIn(request)
        }
    }

    private fun signInToSimkl(scope: TestScope, kit: FetchKit): Pair<TrackerCode?, TrackerAccountSummary?> {
        var code: TrackerCode? = null
        var account: TrackerAccountSummary? = null
        kit.signInToSimkl(onCode = { code = it }) { result, error -> assertNull(error); account = result }
        scope.testScheduler.advanceUntilIdle()
        return code to account
    }

    private fun signInToTrakt(scope: TestScope, kit: FetchKit) {
        kit.signInToTrakt(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun refresh(scope: TestScope, kit: FetchKit): Boolean? {
        var changed: Boolean? = null
        kit.refreshWatchState(force = true) { result, error -> assertNull(error); changed = result }
        scope.testScheduler.advanceUntilIdle()
        return changed
    }

    private fun open(scope: TestScope, kit: FetchKit, type: String, id: String) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta(type, id) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `signing in shows the PIN then keeps the account apart from Trakt's`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers(pendingPolls = 2))
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)
        assertTrue(kit.simklAvailable)
        assertNull(kit.simklAccount())

        val (code, account) = signInToSimkl(scope, kit)

        assertEquals("ABCDE", code!!.userCode)
        assertEquals("https://simkl.com/pin/", code.verificationUrl)
        assertEquals("sam", account!!.userName)
        assertEquals("sam", kit.simklAccount()!!.userName)
        assertNull(kit.traktAccount())
        assertEquals(3, http.simkl("oauth/pin/ABCDE").size)
        // Kept as simkl.<slot> (the primary profile is slot 1), beside Trakt's trakt.<slot>, which keeps its format.
        assertNotNull(secrets.values["simkl.1"])
        signInToTrakt(scope, kit)
        assertTrue(secrets.values["trakt.1"]!!.contains("\"refreshToken\":\"refresh-1\""))
        assertEquals("sean", kit.traktAccount()!!.userName)

        kit.signOutOfSimkl()
        assertNull(kit.simklAccount())
        assertNull(secrets.values["simkl.1"])
        assertEquals("sean", kit.traktAccount()!!.userName)
    }

    @Test
    fun `a build without a Simkl client id offers no sign-in`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http, simklId = " ")
        assertFalse(kit.simklAvailable)
        var message: String? = null
        kit.signInToSimkl(onCode = {}) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("This build has no Simkl client id", message)
        assertTrue(http.sent.isEmpty())
    }

    @Test
    fun `playback scrobbles to Simkl and Trakt both when both are connected`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        signInToTrakt(scope, kit)

        kit.playbackStarted("tt9", "tt9:1:1", positionMs = 60_000, durationMs = 3_000_000)
        kit.playbackStopped("tt9", "tt9:1:1", positionMs = 2_950_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        val start = http.simkl("scrobble/start").single()
        assertEquals("Bearer simkl-token", start.headers["Authorization"])
        assertEquals("simkl-id", start.headers["simkl-api-key"])
        assertEquals(Json.parseToJsonElement("""{"season":1,"number":1}"""), start.json()["episode"])
        // Finished by the TV's own rule: Simkl hears 100%, so it records the watch.
        assertEquals(100.0, http.simkl("scrobble/stop").single().json()["progress"]!!.jsonPrimitive.double, 0.001)
        assertEquals(1, http.trakt("scrobble/start").size)
        assertEquals(1, http.trakt("scrobble/stop").size)
    }

    @Test
    fun `Simkl fills Continue Watching when it is the only tracker - and leaves with the sign-out`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        http.answer = withHistory(http.answer)

        assertEquals(true, refresh(scope, kit))
        val rows = kit.continueWatching()
        assertEquals(0.4, rows.single { it.contentId == "tt1" }.fraction, 0.001)
        val next = rows.single { it.contentId == "tt9" }
        assertTrue(next.upNext)
        assertEquals("tt9:1:2", next.videoId)

        // Read again within five minutes: Simkl isn't asked again.
        val reads = http.simkl("sync/playback").size
        refresh(scope, kit)
        assertEquals(reads, http.simkl("sync/playback").size)

        kit.signOutOfSimkl()
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
    }

    @Test
    fun `with Trakt the source - Simkl's resume points stay out but its watched marks count`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        signInToTrakt(scope, kit)
        // Trakt has nothing in progress or watched; the profile's source is Trakt (the default).
        val simkl = withHistory(http.answer)
        http.answer = { request ->
            when {
                request.url.endsWith("sync/playback") && request.url.startsWith("https://api.trakt.tv/") -> HttpResponse(200, "[]")
                request.url.contains("api.trakt.tv/sync/watched/") -> HttpResponse(200, "[]")
                else -> simkl(request)
            }
        }

        refresh(scope, kit)

        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
        assertEquals(1, http.simkl("sync/playback").size)
        kit.meta("series", "tt9") { detail, error ->
            assertNull(error)
            assertTrue(detail!!.seasons.single().episodes.first { it.id == "tt9:1:1" }.watched)
        }
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `marking watched by hand goes to Simkl's history - unmarking takes it out`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "movie", "tt1")
        signInToSimkl(scope, kit)

        assertTrue(kit.setWatched("tt1", emptyList(), true)!!.watched)
        scope.testScheduler.advanceUntilIdle()
        val added = http.simkl("sync/history").single().json()
        assertEquals("tt1", added["movies"]!!.jsonArray[0].jsonObject["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)

        assertFalse(kit.setWatched("tt1", emptyList(), false)!!.watched)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, http.simkl("sync/history/remove").size)
        // Trakt isn't connected: nothing went there.
        assertTrue(http.sent.none { it.url.startsWith("https://api.trakt.tv/") })
    }

    @Test
    fun `Simkl refusing the sign-in disconnects the profile - there is nothing to refresh`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)

        http.answer = { HttpResponse(401, "") }
        kit.playbackPaused("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        assertNull(kit.simklAccount())
        assertTrue(http.sent.none { "oauth/token" in it.url })
    }

    @Test
    fun `an addon's own id scrobbles by its IMDb id`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "kitsu:9")
        signInToSimkl(scope, kit)

        kit.playbackStarted("kitsu:9", "kitsu:9:1:1", positionMs = 60_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        val start = http.simkl("scrobble/start").single().json()
        assertEquals("tt9", start["show"]!!.jsonObject["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"season":1,"number":1}"""), start["episode"])
    }

    @Test
    fun `a scrobble Simkl refuses takes its resume points out at the next refresh`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        val history = withHistory(http.answer)
        http.answer = history
        refresh(scope, kit)
        assertTrue(kit.continueWatching().any { it.contentId == "tt1" })

        http.answer = { request -> if (request.isSimkl("scrobble/pause")) HttpResponse(401, "") else history(request) }
        kit.playbackPaused("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
        assertNull(kit.simklAccount())

        refresh(scope, kit)
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
    }

    @Test
    fun `disconnecting Trakt the source reads Simkl again at the next refresh`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        signInToTrakt(scope, kit)
        val simkl = withHistory(http.answer)
        http.answer = { request ->
            when {
                request.url.endsWith("sync/playback") && request.url.startsWith("https://api.trakt.tv/") -> HttpResponse(200, "[]")
                request.url.contains("api.trakt.tv/sync/watched/") -> HttpResponse(200, "[]")
                else -> simkl(request)
            }
        }
        refresh(scope, kit)
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })

        // Simkl is the source now; it was read moments ago without its resume points.
        kit.signOutOfTrakt()
        refresh(scope, kit)

        assertEquals(2, http.simkl("sync/playback").size)
        assertEquals(0.4, kit.continueWatching().single { it.contentId == "tt1" }.fraction, 0.001)
    }

    @Test
    fun `marks still queued are dropped once the profile is signed out - not sent to the next account`() {
        val scope = TestScope()
        val http = FakeTrackers(signInAnswers())
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)
        open(scope, kit, "series", "tt9")
        signInToSimkl(scope, kit)
        val other = secrets.values["simkl.1"]!!.replace("simkl-token", "token-b")

        kit.setWatched("tt9", listOf("tt9:1:1", "tt9:1:2"), true)
        // Before the queue runs: signed out, and another account in the Keychain.
        kit.signOutOfSimkl()
        secrets.values["simkl.1"] = other
        scope.testScheduler.advanceUntilIdle()

        assertTrue(http.sent.none { it.headers["Authorization"] == "Bearer token-b" })
    }

    @Test
    fun `a sign-in Simkl refuses at once fails and keeps nothing`() {
        val scope = TestScope()
        val signIn = signInAnswers()
        val http = FakeTrackers { request -> if (request.isSimkl("users/settings")) HttpResponse(401, "") else signIn(request) }
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)

        var message: String? = null
        var account: TrackerAccountSummary? = null
        kit.signInToSimkl(onCode = {}) { result, error -> account = result; message = error }
        scope.testScheduler.advanceUntilIdle()

        assertNull(account)
        assertEquals("Simkl didn't accept the sign-in. Try again.", message)
        assertNull(kit.simklAccount())
        assertNull(secrets.values["simkl.1"])
    }

    @Test
    fun `Simkl's lists show in the Library and a title moves between them`() {
        val scope = TestScope()
        val http = FakeTrackers(withHistory(signInAnswers()))
        val kit = kit(scope, http)
        signInToSimkl(scope, kit)

        var lists: List<LibraryListSummary>? = null
        kit.libraryLists { result, error -> assertNull(error); lists = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(
            listOf("watching", "plantowatch", "hold", "completed", "dropped"),
            lists!!.filter { it.source == LibrarySources.SIMKL }.map { it.id }
        )
        assertEquals("Plan to watch", lists!!.first { it.id == SimklStatuses.PLAN_TO_WATCH }.name)

        var placement: SimklPlacement? = null
        kit.simklPlacement("series", "tt9") { result, error -> assertNull(error); placement = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(SimklStatuses.WATCHING, placement!!.status)
        assertEquals("Watching", placement!!.name)
        assertEquals(listOf("watching", "plantowatch", "hold", "dropped"), placement!!.choices.map { it.status })
        assertEquals(listOf(true, false, false, false), placement!!.choices.map { it.selected })

        // A movie can only be planned or dropped here; Completed is Simkl's to fill.
        kit.simklPlacement("movie", "tt1") { result, error -> assertNull(error); placement = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("", placement!!.status)
        assertEquals(listOf("plantowatch", "dropped"), placement!!.choices.map { it.status })
        var refused: String? = null
        kit.setSimklStatus("movie", "tt1", "A Film", SimklStatuses.WATCHING) { _, error -> refused = error }
        scope.testScheduler.advanceUntilIdle()
        assertNotNull(refused)
        assertTrue(http.simkl("sync/add-to-list").isEmpty())

        val reads = http.sent.count { it.url.startsWith("https://api.simkl.com/sync/all-items/") }
        kit.setSimklStatus("series", "tt9", "The Show", SimklStatuses.HOLD) { result, error -> assertNull(error); placement = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(SimklStatuses.HOLD, placement!!.status)
        val moved = http.simkl("sync/add-to-list").single().json()["shows"]!!.jsonArray.single().jsonObject
        assertEquals("hold", moved["to"]!!.jsonPrimitive.content)
        assertEquals("tt9", moved["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)

        // The Library shows the move at once, without reading Simkl again.
        var held: List<LibraryItemSummary>? = null
        kit.libraryItems(LibrarySources.SIMKL, SimklStatuses.HOLD) { result, error -> assertNull(error); held = result }
        var watching: List<LibraryItemSummary>? = null
        kit.libraryItems(LibrarySources.SIMKL, SimklStatuses.WATCHING) { result, error -> assertNull(error); watching = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("tt9"), held!!.map { it.id })
        assertEquals(emptyList<String>(), watching!!.map { it.id })
        assertEquals(reads, http.sent.count { it.url.startsWith("https://api.simkl.com/sync/all-items/") })

        // Off Simkl's lists altogether.
        kit.setSimklStatus("series", "tt9", "The Show", "") { result, error -> assertNull(error); placement = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("", placement!!.status)
        assertEquals(1, http.simkl("sync/history/remove").size)

        // Signed out, the lists leave the Library.
        kit.signOutOfSimkl()
        kit.libraryLists { result, error -> assertNull(error); lists = result }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(lists!!.none { it.source == LibrarySources.SIMKL })
    }
}
