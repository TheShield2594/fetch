package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.SimklConfig
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * AniList on the Apple TV: a token pasted from AniList's page, and a finished anime episode
 * moving the list entry forward by the Android TV's rules.
 */
class AniListTest {

    /** AniList's GraphQL endpoint and Simkl's id lookups. */
    private class FakeAniList : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        /** The viewer's entry for anime 200: status, progress, and its episode count. */
        var entry = """{"status":"PLANNING","progress":0}"""
        var episodes = "12"
        var refuse = false
        /** AniList unreachable: every call answers 503. */
        var down = false
        /** Runs as the entry is read, before it is answered. */
        var onEntryRead: (() -> Unit)? = null

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.substringAfter("api.simkl.com/", "").substringBefore('?')
            return when {
                request.url == "https://graphql.anilist.co" -> graphql(request)
                path == "search/id" && "kitsu=1376" in request.url -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":2}}]""")
                path == "anime/2" -> HttpResponse(200, """{"season":1,"ids":{"anilist":"200","mal":"20"}}""")
                else -> HttpResponse(404, "")
            }
        }

        private fun graphql(request: HttpRequest): HttpResponse {
            if (down) return HttpResponse(503, "<html>Service Unavailable</html>")
            if (refuse || request.headers["Authorization"] != "Bearer ani-token") {
                return HttpResponse(400, """{"errors":[{"message":"Invalid token","status":401}],"data":null}""")
            }
            val query = request.json()["query"]!!.jsonPrimitive.content
            return when {
                "Viewer" in query -> HttpResponse(200, """{"data":{"Viewer":{"id":7,"name":"Rin"}}}""")
                "MediaListCollection" in query -> HttpResponse(200, """{"data":{"MediaListCollection":{"lists":[{"entries":[
                    {"status":"CURRENT","progress":2,"updatedAt":0,"media":{"id":200,"idMal":20,"format":"TV","title":{"userPreferred":"A"}}},
                    {"status":"COMPLETED","progress":1,"updatedAt":0,"media":{"id":300,"idMal":null,"format":"MOVIE","title":{"userPreferred":"B"}}}
                    ]}]}}}""")
                "SaveMediaListEntry" in query -> HttpResponse(200, """{"data":{"SaveMediaListEntry":{"id":1}}}""")
                "mediaListEntry" in query -> {
                    onEntryRead?.invoke()
                    HttpResponse(200, """{"data":{"Media":{"id":200,"episodes":$episodes,"mediaListEntry":$entry}}}""")
                }
                else -> HttpResponse(200, """{"data":{}}""")
            }
        }

        fun saves() = sent.filter { it.url == "https://graphql.anilist.co" && "SaveMediaListEntry" in it.body.orEmpty() }
            .map { it.json()["variables"]!!.jsonObject }
    }

    private companion object {
        fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject
    }

    private var nowMs = 1_700_000_000_000L

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt","kitsu:"],"catalogs":[{"type":"series","id":"top","name":"Popular"}]}"""

    /** An anime as the Kitsu addon lists it: each video id names the entry and its own episode. */
    private val animeMeta = """{"meta":{"id":"kitsu:1376","type":"series","name":"An Anime","videos":[
        {"id":"kitsu:1376:1","title":"One","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"kitsu:1376:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""

    private fun kit(scope: TestScope, http: FakeAniList, aniListId: String = "ani-id", secrets: MemorySecrets = MemorySecrets()) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, animeMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), secrets, http, "Apple TV",
        now = { nowMs },
        simklConfig = SimklConfig(clientId = "simkl-id"),
        appVersion = "test",
        aniListClientId = aniListId
    )

    private fun connect(scope: TestScope, kit: FetchKit, token: String = "  ani-\ntoken "): Pair<TrackerAccountSummary?, String?> {
        var result: TrackerAccountSummary? = null
        var message: String? = null
        kit.connectAniList(token) { account, error -> result = account; message = error }
        scope.testScheduler.advanceUntilIdle()
        return result to message
    }

    private fun open(scope: TestScope, kit: FetchKit) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta("series", "kitsu:1376") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun finish(scope: TestScope, kit: FetchKit, episode: Int, positionMs: Long = 2_950_000) {
        kit.playbackStopped("kitsu:1376", "kitsu:1376:$episode", positionMs = positionMs, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `a pasted token signs the profile in and out`() {
        val scope = TestScope()
        val http = FakeAniList()
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)
        assertTrue(kit.aniListAvailable)
        assertEquals("https://anilist.co/api/v2/oauth/authorize?client_id=ani-id&response_type=token", kit.aniListSignInUrl)
        assertNull(kit.aniListAccount())

        // Copied with spaces and a line break around and in it: AniList's tokens have none.
        val (account, error) = connect(scope, kit)
        assertNull(error)
        assertEquals("Rin", account!!.userName)
        assertEquals("Rin", kit.aniListAccount()!!.userName)
        assertTrue(secrets.values["anilist.1"]!!.contains("\"accessToken\":\"ani-token\""))

        kit.signOutOfAniList()
        assertNull(kit.aniListAccount())
        assertNull(secrets.values["anilist.1"])
    }

    @Test
    fun `a token AniList refuses is not kept and a build without a client id offers none`() {
        val scope = TestScope()
        val http = FakeAniList()
        val kit = kit(scope, http)
        val (account, error) = connect(scope, kit, token = "half-a-tok")
        assertNull(account)
        assertEquals("AniList didn't accept that token. Copy all of it from AniList's page and try again.", error)
        assertNull(kit.aniListAccount())

        val unbuilt = TestScope()
        val none = kit(unbuilt, FakeAniList(), aniListId = " ")
        assertFalse(none.aniListAvailable)
        var message: String? = null
        none.connectAniList("ani-token") { _, e -> message = e }
        unbuilt.testScheduler.advanceUntilIdle()
        assertEquals("This build has no AniList client id", message)
    }

    @Test
    fun `a finished episode moves the entry forward and never back`() {
        val scope = TestScope()
        val http = FakeAniList()
        val kit = kit(scope, http)
        open(scope, kit)
        // Not connected: AniList hears nothing.
        finish(scope, kit, episode = 1)
        assertTrue(http.saves().isEmpty())
        connect(scope, kit)

        // Under 80%: nothing.
        finish(scope, kit, episode = 2, positionMs = 1_000_000)
        assertTrue(http.saves().isEmpty())

        // The Kitsu id goes through Simkl to AniList's entry 200; a planned entry starts being watched.
        finish(scope, kit, episode = 2)
        val saved = http.saves().single()
        assertEquals("200", saved["mediaId"]!!.jsonPrimitive.content)
        assertEquals("2", saved["progress"]!!.jsonPrimitive.content)
        assertEquals("CURRENT", saved["status"]!!.jsonPrimitive.content)

        // AniList is further on: an earlier episode changes nothing.
        http.entry = """{"status":"CURRENT","progress":5}"""
        finish(scope, kit, episode = 1)
        assertEquals(1, http.saves().size)

        // The last episode completes it.
        http.entry = """{"status":"CURRENT","progress":1}"""
        http.episodes = "2"
        finish(scope, kit, episode = 2)
        assertEquals("COMPLETED", http.saves().last()["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a token AniList stops taking or that ran out reads as signed out`() {
        val scope = TestScope()
        val http = FakeAniList()
        val kit = kit(scope, http)
        open(scope, kit)
        connect(scope, kit)

        // Revoked on AniList: the next update finds out and signs the profile out.
        http.refuse = true
        finish(scope, kit, episode = 2)
        assertNull(kit.aniListAccount())
        assertTrue(http.saves().isEmpty())

        // A year on, a token AniList can't renew is no sign-in.
        http.refuse = false
        connect(scope, kit)
        assertNotNull(kit.aniListAccount())
        nowMs += 365L * 24 * 3600 * 1000
        assertNull(kit.aniListAccount())
        finish(scope, kit, episode = 2)
        assertTrue(http.saves().isEmpty())
    }

    @Test
    fun `importing reads the signed-in viewer's lists and a refused token signs out`() {
        val scope = TestScope()
        val http = FakeAniList()
        val kit = kit(scope, http)
        connect(scope, kit)

        var summary: AnimeImportSummary? = null
        kit.importAniList { result, error -> assertNull(error); summary = result }
        scope.testScheduler.advanceUntilIdle()
        // mal:20 episodes 1 and 2, and the film by its AniList id as it has no MyAnimeList one.
        assertEquals(3, summary!!.added)
        val lists = http.sent.last().json()
        assertTrue("MediaListCollection" in lists["query"]!!.jsonPrimitive.content)
        assertEquals("7", lists["variables"]!!.jsonObject["userId"]!!.jsonPrimitive.content)
        assertTrue(http.saves().isEmpty())

        http.refuse = true
        var message: String? = null
        kit.importAniList { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Connect AniList first.", message)
        assertNull(kit.aniListAccount())
    }

    @Test
    fun `a token pasted while AniList can't be reached isn't kept`() {
        val scope = TestScope()
        val http = FakeAniList()
        http.down = true
        val kit = kit(scope, http)
        val (account, error) = connect(scope, kit)
        assertNull(account)
        assertEquals("Couldn't reach AniList to check the sign-in. Try again.", error)
        assertNull(kit.aniListAccount())
    }

    @Test
    fun `a disconnect while the entry is read sends nothing`() {
        val scope = TestScope()
        val http = FakeAniList()
        val kit = kit(scope, http)
        open(scope, kit)
        connect(scope, kit)
        http.onEntryRead = { kit.signOutOfAniList() }
        finish(scope, kit, episode = 2)
        assertNull(kit.aniListAccount())
        assertTrue(http.saves().isEmpty())

        // Connected again: updates go through as before.
        http.onEntryRead = null
        connect(scope, kit)
        finish(scope, kit, episode = 2)
        assertEquals(1, http.saves().size)
    }
}
