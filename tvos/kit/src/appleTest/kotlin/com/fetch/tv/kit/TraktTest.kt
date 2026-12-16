package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.tracking.TraktConfig
import com.fetch.tv.data.website.device.DeviceSecrets
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Trakt on the Apple TV: sign-in, scrobbles, token refresh and Continue Watching. */
class TraktTest {

    private class FakeTrakt(var answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }

        fun to(path: String) = sent.filter { it.url.endsWith(path) }
    }

    private fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    private val nowMs = 1_700_000_000_000L
    private val nowSec = nowMs / 1000

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private val seriesMeta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""

    private fun kit(
        scope: TestScope,
        trakt: FakeTrakt,
        clientId: String = "trakt-id",
        files: MemoryFiles = MemoryFiles(),
        secrets: DeviceSecrets = MemorySecrets(),
        now: () -> Long = { nowMs }
    ) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, files, secrets, trakt, "Apple TV",
        now = now,
        traktConfig = TraktConfig(clientId = clientId),
        appVersion = "test"
    )

    /** Trakt as it answers a sign-in that goes through, with tokens good for [expiresIn] seconds. */
    private fun signInAnswers(expiresIn: Long = 7_776_000, pendingPolls: Int = 0): (HttpRequest) -> HttpResponse {
        var polls = 0
        return { request ->
            when {
                request.url.endsWith("oauth/device/code") ->
                    HttpResponse(200, """{"device_code":"dc","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""")
                request.url.endsWith("oauth/device/token") ->
                    if (polls++ < pendingPolls) HttpResponse(400, "")
                    else HttpResponse(200, """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":$expiresIn,"created_at":$nowSec}""")
                request.url.endsWith("users/settings") -> HttpResponse(200, """{"user":{"username":"sean"}}""")
                else -> HttpResponse(201, "{}")
            }
        }
    }

    /** Trakt's answers once signed in: a film 40% in, and the show's first episode watched. */
    private fun withHistory(signIn: (HttpRequest) -> HttpResponse): (HttpRequest) -> HttpResponse = { request ->
        when {
            request.url.endsWith("sync/playback") -> HttpResponse(
                200,
                """[{"progress":40,"paused_at":"2023-11-14T12:00:00.000Z","type":"movie","movie":{"title":"A Film","year":2020,"ids":{"imdb":"tt1"}}}]"""
            )
            request.url.endsWith("sync/watched/movies") -> HttpResponse(200, "[]")
            request.url.endsWith("sync/watched/shows") -> HttpResponse(
                200,
                """[{"show":{"title":"The Show","ids":{"imdb":"tt9"}},"seasons":[{"number":1,"episodes":[{"number":1,"last_watched_at":"2023-11-13T12:00:00.000Z"}]}]}]"""
            )
            else -> signIn(request)
        }
    }

    private fun refresh(scope: TestScope, kit: FetchKit, force: Boolean = true): Boolean? {
        var changed: Boolean? = null
        kit.refreshWatchState(force = force) { result, error -> assertNull(error); changed = result }
        scope.testScheduler.advanceUntilIdle()
        return changed
    }

    private fun link(trakt: FakeTrakt, secrets: DeviceSecrets = MemorySecrets(), owner: () -> String? = { null }) =
        TraktLink(TraktClient(trakt, TraktConfig("id"), appVersion = "test"), true, secrets, { nowMs }) { owner() }

    private fun signIn(scope: TestScope, kit: FetchKit): Pair<TraktCode?, TraktAccountSummary?> {
        var code: TraktCode? = null
        var account: TraktAccountSummary? = null
        kit.signInToTrakt(onCode = { code = it }) { result, error -> assertNull(error); account = result }
        scope.testScheduler.advanceUntilIdle()
        return code to account
    }

    private fun openShow(scope: TestScope, kit: FetchKit) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `signing in shows the code then keeps the account for the profile`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers(pendingPolls = 2))
        val kit = kit(scope, trakt)
        assertTrue(kit.traktAvailable)
        assertNull(kit.traktAccount())

        val (code, account) = signIn(scope, kit)

        assertEquals("ABCD1234", code!!.userCode)
        assertEquals("https://trakt.tv/activate", code.verificationUrl)
        assertEquals("sean", account!!.userName)
        assertEquals("sean", kit.traktAccount()!!.userName)
        assertEquals(3, trakt.to("oauth/device/token").size)
    }

    @Test
    fun `a build without a Trakt client id offers no sign-in`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers())
        val kit = kit(scope, trakt, clientId = " ")
        assertFalse(kit.traktAvailable)
        var message: String? = null
        kit.signInToTrakt(onCode = {}) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("This build has no Trakt client id", message)
        assertTrue(trakt.sent.isEmpty())
    }

    @Test
    fun `playback scrobbles to Trakt once connected and not before`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers())
        val kit = kit(scope, trakt)
        openShow(scope, kit)

        kit.playbackStarted("tt9", "tt9:1:1", positionMs = 60_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(trakt.sent.isEmpty())

        signIn(scope, kit)
        kit.playbackStarted("tt9", "tt9:1:1", positionMs = 60_000, durationMs = 3_000_000)
        kit.playbackStopped("tt9", "tt9:1:1", positionMs = 2_950_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        val start = trakt.to("scrobble/start").single()
        assertEquals("Bearer access-1", start.headers["Authorization"])
        assertEquals(Json.parseToJsonElement("""{"ids":{"imdb":"tt9"}}"""), start.json()["show"])
        assertEquals(Json.parseToJsonElement("""{"season":1,"number":1}"""), start.json()["episode"])
        assertEquals(2.0, start.json()["progress"]!!.jsonPrimitive.double, 0.001)
        // Finished by the TV's own rule: Trakt hears 100%, so it records the watch.
        assertEquals(100.0, trakt.to("scrobble/stop").single().json()["progress"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun `a token about to expire is refreshed first - a refused refresh signs the profile out`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers(expiresIn = 3_600))
        val kit = kit(scope, trakt)
        openShow(scope, kit)
        signIn(scope, kit)

        val signIn = trakt.answer
        trakt.answer = { request ->
            if (request.url.endsWith("oauth/token")) {
                HttpResponse(200, """{"access_token":"access-2","refresh_token":"refresh-2","expires_in":7776000,"created_at":$nowSec}""")
            } else signIn(request)
        }
        kit.playbackPaused("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
        assertEquals("refresh-1", trakt.to("oauth/token").single().json()["refresh_token"]!!.jsonPrimitive.content)
        assertEquals("Bearer access-2", trakt.to("scrobble/pause").single().headers["Authorization"])

        // Trakt now refuses the sign-in and its refresh: the profile is disconnected.
        trakt.answer = { HttpResponse(401, "") }
        kit.playbackPaused("tt9", "tt9:1:1", positionMs = 700_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
        assertNull(kit.traktAccount())
    }

    @Test
    fun `Trakt fills Continue Watching with its resume points and Next Up - and leaves with the sign-out`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers())
        val kit = kit(scope, trakt)
        openShow(scope, kit)
        signIn(scope, kit)
        trakt.answer = withHistory(trakt.answer)

        assertEquals(true, refresh(scope, kit))
        val rows = kit.continueWatching()
        val film = rows.single { it.contentId == "tt1" }
        assertEquals(0.4, film.fraction, 0.001)
        val next = rows.single { it.contentId == "tt9" }
        assertTrue(next.upNext)
        assertEquals("tt9:1:2", next.videoId)

        // Trakt keeps a percentage, not a position: the player turns it into a time.
        val resume = kit.resumePoint("tt1")
        assertEquals(0.0, resume.seconds)
        assertEquals(40.0, resume.percent, 0.001)

        // Read again within five minutes, the website's forced refresh included: Trakt isn't asked again.
        val reads = trakt.to("sync/playback").size
        refresh(scope, kit, force = false)
        refresh(scope, kit, force = true)
        assertEquals(reads, trakt.to("sync/playback").size)

        kit.signOutOfTrakt()
        scope.testScheduler.advanceUntilIdle()
        assertNull(kit.traktAccount())
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
        assertEquals(1, trakt.to("oauth/revoke").size)
    }

    @Test
    fun `a sign-in stays with the website profile that made it`() {
        var owner: String? = "profile-a"
        val secrets = MemorySecrets()
        val link = TraktLink(TraktClient(FakeTrakt { HttpResponse(500, "") }, TraktConfig("id"), appVersion = "test"), true, secrets, { nowMs }) { owner }
        val tokens = TrackingTokens("a", "r", nowSec + 1_000_000)

        link.setAccount(0, TraktAccount(tokens, "sean", profileId = "profile-a"))
        assertNotNull(link.account(0))
        owner = "profile-b"
        assertNull(link.account(0))
        owner = null
        assertNotNull(link.account(0))

        // Made before pairing: it stays with the slot.
        link.setAccount(1, TraktAccount(tokens, "sean", profileId = null))
        owner = "profile-b"
        assertNotNull(link.account(1))
    }

    @Test
    fun `a sign-in finished after the website gave the slot to another profile isn't kept`() = runTest {
        var owner: String? = "profile-a"
        val answers = signInAnswers()
        val trakt = FakeTrakt { request ->
            // The code is entered as the slot changes hands.
            if (request.url.endsWith("oauth/device/token")) owner = "profile-b"
            answers(request)
        }
        val link = link(trakt) { owner }
        val failure = assertFailsWith<IllegalStateException> { link.signIn(0) {} }
        assertEquals("The profile changed while signing in. Try again.", failure.message)
        owner = "profile-a"
        assertNull(link.account(0))
    }

    @Test
    fun `a playback event begun for one Trakt account isn't redone as the next`() = runTest {
        val trakt = FakeTrakt { HttpResponse(200, """{"access_token":"x","refresh_token":"y","expires_in":7776000,"created_at":$nowSec}""") }
        val link = link(trakt)
        val first = TrackingTokens("access-a", "refresh-a", nowSec + 7_000_000)
        val second = TrackingTokens("access-b", "refresh-b", nowSec + 7_000_000)
        link.setAccount(0, TraktAccount(first, "a"))

        val used = mutableListOf<TrackingTokens>()
        val result = link.withTokens(0) { tokens ->
            used += tokens
            // Disconnected and connected to another account while Trakt answered, with a 401.
            link.signOut(0)
            link.setAccount(0, TraktAccount(second, "b"))
            throw TrackingAuthException("rejected")
        }

        assertNull(result)
        assertEquals(listOf(first), used)
        assertTrue(trakt.to("oauth/token").isEmpty())
        assertEquals(second, link.account(0)!!.tokens)
    }

    @Test
    fun `a refresh answered after a sign-out doesn't bring the account back`() = runTest {
        lateinit var link: TraktLink
        val trakt = FakeTrakt { request ->
            if (request.url.endsWith("oauth/token")) link.signOut(0)
            HttpResponse(200, """{"access_token":"access-2","refresh_token":"refresh-2","expires_in":7776000,"created_at":$nowSec}""")
        }
        link = link(trakt)
        link.setAccount(0, TraktAccount(TrackingTokens("access-1", "refresh-1", nowSec + 60), "sean"))

        var ran = false
        assertNull(link.withTokens(0) { ran = true })
        assertFalse(ran)
        assertNull(link.account(0))
    }

    @Test
    fun `a Keychain that doesn't keep the sign-in fails it - and one that won't forget it reads as signed out`() = runTest {
        class StuckSecrets(var keeps: Boolean, var forgets: Boolean) : DeviceSecrets {
            val values = HashMap<String, String>()
            override fun read(key: String) = values[key]
            override fun write(key: String, value: String?) {
                if (value == null) { if (forgets) values.remove(key) } else if (keeps) values[key] = value
            }
        }
        val secrets = StuckSecrets(keeps = false, forgets = true)
        val link = link(FakeTrakt(signInAnswers()), secrets)
        assertFailsWith<IllegalStateException> { link.signIn(0) {} }
        assertNull(link.account(0))

        secrets.keeps = true
        secrets.forgets = false
        link.signIn(0) {}
        assertNotNull(link.account(0))
        assertEquals("access-1", link.signOut(0)?.accessToken)
        assertNull(link.account(0))
    }

    @Test
    fun `disconnecting while Trakt is read keeps its resume points out`() {
        val scope = TestScope()
        val trakt = FakeTrakt(signInAnswers())
        val kit = kit(scope, trakt)
        signIn(scope, kit)
        val history = withHistory(trakt.answer)
        trakt.answer = { request ->
            if (request.url.endsWith("sync/watched/shows")) kit.signOutOfTrakt()
            history(request)
        }
        refresh(scope, kit)
        assertNull(kit.traktAccount())
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
    }

    @Test
    fun `Trakt refusing the sign-in takes its resume points out of Continue Watching`() {
        val scope = TestScope()
        var clock = nowMs
        val trakt = FakeTrakt(signInAnswers())
        val files = MemoryFiles()
        val secrets = MemorySecrets()
        val kit = kit(scope, trakt, files = files, secrets = secrets) { clock }
        signIn(scope, kit)
        trakt.answer = withHistory(trakt.answer)
        refresh(scope, kit)
        assertTrue(kit.continueWatching().any { it.contentId == "tt1" })

        // Trakt down: they stay.
        clock += 6 * 60_000
        trakt.answer = { HttpResponse(503, "") }
        refresh(scope, kit)
        assertTrue(kit.continueWatching().any { it.contentId == "tt1" })

        // Opened again later, and Trakt now refuses the sign-in and its refresh.
        val reopened = kit(scope, FakeTrakt { HttpResponse(401, "") }, files = files, secrets = secrets) { clock }
        assertTrue(reopened.continueWatching().any { it.contentId == "tt1" })
        assertEquals(true, refresh(scope, reopened))
        assertNull(reopened.traktAccount())
        assertTrue(reopened.continueWatching().none { it.contentId == "tt1" })
    }
}
