package com.fetch.tv.kit

import com.fetch.tv.core.util.formUrlDecode
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.SimklConfig
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MyAnimeList on the Apple TV: a PKCE sign-in begun by QR code and finished with the code pasted
 * from the callback page, renewed before it expires, and a finished anime episode moving the
 * list entry forward by the Android TV's rules.
 */
class MalTest {

    /** MyAnimeList's token endpoint and API, and Simkl's id lookups. */
    private class FakeMal : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        var listStatus = """{"status":"plan_to_watch","num_episodes_watched":0,"is_rewatching":false}"""
        var refuseRefresh = false
        var animeList = """{"data":[
            {"node":{"id":20,"title":"Mal Anime","media_type":"tv"},"list_status":{"status":"watching","num_episodes_watched":2}},
            {"node":{"id":21,"title":"Planned","media_type":"tv"},"list_status":{"status":"plan_to_watch","num_episodes_watched":0}},
            {"node":{"id":30,"title":"Film","media_type":"movie"},"list_status":{"status":"completed","num_episodes_watched":1}}
          ],"paging":{}}"""
        var accessToken = "a1"
        var expiresIn = 2_678_400L

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val path = request.url.substringAfter("api.simkl.com/", "").substringBefore('?')
            return when {
                request.url == "https://myanimelist.net/v1/oauth2/token" -> token(form(request))
                request.url.startsWith("https://api.myanimelist.net/v2/") -> api(request)
                path == "search/id" && "kitsu=1376" in request.url -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":2}}]""")
                path == "anime/2" -> HttpResponse(200, """{"season":1,"ids":{"anilist":"200","mal":"20"}}""")
                else -> HttpResponse(404, "")
            }
        }

        private fun token(form: Map<String, String>): HttpResponse {
            if (form["grant_type"] == "refresh_token") {
                if (refuseRefresh) return HttpResponse(400, """{"error":"invalid_grant","message":"Refresh token revoked"}""")
                accessToken = "a2"
                return HttpResponse(200, """{"expires_in":$expiresIn,"access_token":"a2","refresh_token":"r2"}""")
            }
            if (form["code"] != "code-1") return HttpResponse(400, """{"error":"invalid_grant","message":"Invalid code"}""")
            return HttpResponse(200, """{"expires_in":$expiresIn,"access_token":"$accessToken","refresh_token":"r1"}""")
        }

        private fun api(request: HttpRequest): HttpResponse {
            if (request.headers["Authorization"] != "Bearer $accessToken") return HttpResponse(401, "")
            return when {
                request.url.endsWith("/users/@me") -> HttpResponse(200, """{"id":7,"name":"Rin"}""")
                "/users/@me/animelist?" in request.url -> HttpResponse(200, animeList)
                request.method == "PATCH" -> HttpResponse(200, "{}")
                "/anime/20?" in request.url -> HttpResponse(200, """{"id":20,"num_episodes":12,"my_list_status":$listStatus}""")
                else -> HttpResponse(404, "")
            }
        }

        fun saves() = sent.filter { it.method == "PATCH" }.map { form(it) }
        fun refreshes() = sent.filter { it.body?.contains("grant_type=refresh_token") == true }

        companion object {
            fun form(request: HttpRequest): Map<String, String> =
                request.body.orEmpty().split('&').filter { it.isNotEmpty() }
                    .associate { formUrlDecode(it.substringBefore('=')) to formUrlDecode(it.substringAfter('=')) }
        }
    }

    private var nowMs = 1_700_000_000_000L

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt","kitsu:","mal:"],"catalogs":[{"type":"series","id":"top","name":"Popular"}]}"""

    private val animeMeta = """{"meta":{"id":"kitsu:1376","type":"series","name":"An Anime","videos":[
        {"id":"kitsu:1376:1","title":"One","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"kitsu:1376:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""

    private val malMeta = """{"meta":{"id":"mal:20","type":"series","name":"Mal Anime","videos":[
        {"id":"mal:20:1","title":"One","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"mal:20:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"},
        {"id":"mal:20:3","title":"Three","season":1,"episode":3,"released":"2020-01-15T00:00:00.000Z"}]}}"""

    private fun kit(scope: TestScope, http: FakeMal, malId: String = "mal-id", secrets: MemorySecrets = MemorySecrets()) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url && "mal" in url.substringAfter("/meta/") -> AddonHttpResponse(200, malMeta)
                "/meta/" in url -> AddonHttpResponse(200, animeMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), secrets, http, "Apple TV",
        now = { nowMs },
        simklConfig = SimklConfig(clientId = "simkl-id"),
        appVersion = "test",
        malClientId = malId
    )

    private fun stateOf(url: String): String =
        url.substringAfter('?').split('&').first { it.startsWith("state=") }.substringAfter('=').let(::formUrlDecode)

    private fun connect(scope: TestScope, kit: FetchKit, pasted: String): Pair<TrackerAccountSummary?, String?> {
        var result: TrackerAccountSummary? = null
        var message: String? = null
        kit.connectMal(pasted) { account, error -> result = account; message = error }
        scope.testScheduler.advanceUntilIdle()
        return result to message
    }

    private fun signIn(scope: TestScope, kit: FetchKit) {
        val url = kit.malSignInUrl()
        val (account, error) = connect(scope, kit, "https://theshield2594.github.io/fetch/mal-callback.html?code=code-1&state=${stateOf(url)}")
        assertNull(error)
        assertNotNull(account)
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
    fun `the QR code's sign-in finishes with the pasted code and is kept apart for each profile`() {
        val scope = TestScope()
        val http = FakeMal()
        val secrets = MemorySecrets()
        val kit = kit(scope, http, secrets = secrets)
        assertTrue(kit.malAvailable)
        assertNull(kit.malAccount())

        val url = kit.malSignInUrl()
        assertTrue(url.startsWith("https://myanimelist.net/v1/oauth2/authorize?"))
        // The same sign-in while its code is awaited, so the QR code holds still.
        assertEquals(url, kit.malSignInUrl())

        // A code from another sign-in (its state differs) is refused before it is sent.
        val (none, refused) = connect(scope, kit, "https://example.org/mal-callback.html?code=code-1&state=other")
        assertNull(none)
        assertEquals("MyAnimeList didn't accept that code. Sign in again and paste the new code straight away.", refused)
        assertTrue(http.sent.isEmpty())

        // The code on its own works too; it is exchanged with the verifier the QR code's link carried.
        val (account, error) = connect(scope, kit, " code-1 ")
        assertNull(error)
        assertEquals("Rin", account!!.userName)
        assertEquals("Rin", kit.malAccount()!!.userName)
        val exchange = FakeMal.form(http.sent.first())
        val challenge = url.substringAfter("code_challenge=").substringBefore('&').let(::formUrlDecode)
        assertEquals(challenge, exchange["code_verifier"])
        assertTrue(secrets.values["mal.1"]!!.contains("\"refreshToken\":\"r1\""))
        // Used: the next sign-in is a new one.
        assertTrue(kit.malSignInUrl() != url)

        kit.signOutOfMal()
        assertNull(kit.malAccount())
        assertNull(secrets.values["mal.1"])
    }

    @Test
    fun `a sign-in left too long and a build without a client id say so`() {
        val scope = TestScope()
        val kit = kit(scope, FakeMal())
        val url = kit.malSignInUrl()
        nowMs += 21L * 60 * 1000
        val (_, error) = connect(scope, kit, "https://example.org/cb?code=code-1&state=${stateOf(url)}")
        assertEquals("That sign-in has expired. Scan the new QR code and sign in again.", error)

        val unbuilt = TestScope()
        val none = kit(unbuilt, FakeMal(), malId = " ")
        assertFalse(none.malAvailable)
        assertEquals("", none.malSignInUrl())
        var message: String? = null
        none.connectMal("code-1") { _, e -> message = e }
        unbuilt.testScheduler.advanceUntilIdle()
        assertEquals("This build has no MyAnimeList client id", message)
    }

    @Test
    fun `a finished episode moves the entry forward`() {
        val scope = TestScope()
        val http = FakeMal()
        val kit = kit(scope, http)
        open(scope, kit)
        signIn(scope, kit)

        finish(scope, kit, episode = 2, positionMs = 1_000_000)
        assertTrue(http.saves().isEmpty())

        // The Kitsu id goes through Simkl to MyAnimeList's entry 20; a planned entry starts being watched.
        finish(scope, kit, episode = 2)
        assertEquals(mapOf("num_watched_episodes" to "2", "status" to "watching"), http.saves().single())
        assertTrue(http.sent.last().url.endsWith("/anime/20/my_list_status"))

        // Further on already: nothing.
        http.listStatus = """{"status":"watching","num_episodes_watched":5,"is_rewatching":false}"""
        finish(scope, kit, episode = 1)
        assertEquals(1, http.saves().size)
    }

    @Test
    fun `a sign-in is renewed before it expires and one MyAnimeList won't renew signs out`() {
        val scope = TestScope()
        val http = FakeMal()
        http.expiresIn = 3600
        val kit = kit(scope, http)
        open(scope, kit)
        signIn(scope, kit)

        // Within a day of expiring: renewed first, then the update goes with the new token.
        finish(scope, kit, episode = 2)
        assertEquals(1, http.refreshes().size)
        assertEquals("Bearer a2", http.sent.last().headers["Authorization"])
        assertEquals(1, http.saves().size)

        // Revoked on MyAnimeList: the renewal is refused and the profile is signed out.
        http.refuseRefresh = true
        http.listStatus = """{"status":"watching","num_episodes_watched":0,"is_rewatching":false}"""
        finish(scope, kit, episode = 1)
        assertNull(kit.malAccount())
        assertEquals(1, http.saves().size)
    }

    @Test
    fun `importing the list marks the episodes watched so far and only adds`() {
        val scope = TestScope()
        val http = FakeMal()
        val kit = kit(scope, http)
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()

        // Not connected yet: nothing is read.
        var message: String? = null
        kit.importMal { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("Connect MyAnimeList first.", message)

        signIn(scope, kit)
        var summary: AnimeImportSummary? = null
        kit.importMal { result, error -> assertNull(error); summary = result }
        scope.testScheduler.advanceUntilIdle()
        // Episodes 1 and 2 of mal:20 and the film; the planned entry marks nothing.
        assertEquals(3, summary!!.added)
        assertEquals(3, summary!!.total)

        var detail: MetaDetail? = null
        kit.meta("series", "mal:20") { meta, error -> assertNull(error); detail = meta }
        scope.testScheduler.advanceUntilIdle()
        val watched = detail!!.seasons.flatMap { it.episodes }.associate { it.id to it.watched }
        assertEquals(mapOf("mal:20:1" to true, "mal:20:2" to true, "mal:20:3" to false), watched)

        // Again with an episode further on: only the new one is added, and nothing is taken away.
        http.animeList = """{"data":[{"node":{"id":20,"title":"Mal Anime","media_type":"tv"},
            "list_status":{"status":"watching","num_episodes_watched":3}}],"paging":{}}"""
        kit.importMal { result, error -> assertNull(error); summary = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, summary!!.added)
        assertEquals(3, summary!!.total)
        assertTrue(http.sent.none { it.method == "PATCH" })
    }
}
