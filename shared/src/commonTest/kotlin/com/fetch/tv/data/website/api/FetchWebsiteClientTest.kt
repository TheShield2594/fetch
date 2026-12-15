package com.fetch.tv.data.website.api

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FetchWebsiteClientTest {

    private class Fake(private val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val session = WebsiteSession("https://fetch.example.com/api", "device-token", "Apple TV")

    private fun HttpRequest.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    @Test
    fun authedCallsCarryTheBearerProfileAndVersion() = runTest {
        val http = Fake { HttpResponse(200, """{"settings":{"version":1},"version":8}""") }
        val client = FetchWebsiteClient(http, { session })
        val saved = client.putTvSettings("p1", "pt", JsonObject(emptyMap()), version = 7)
        assertEquals(8, saved.version)
        val request = http.sent.single()
        assertEquals("PUT", request.method)
        assertEquals("https://fetch.example.com/api/profiles/p1/settings/tv", request.url)
        assertEquals("Bearer device-token", request.header("Authorization"))
        assertEquals("pt", request.header("x-profile-token"))
        assertEquals("\"7\"", request.header("If-Match"))
        assertEquals("""{"settings":{}}""", request.body)
    }

    @Test
    fun watchCallsNameTheProfileAndSkipABlankToken() = runTest {
        val http = Fake { HttpResponse(200, """{"playback":[]}""") }
        FetchWebsiteClient(http, { session }).playback("p2", "")
        val request = http.sent.single()
        assertEquals("https://fetch.example.com/api/playback?limit=200", request.url)
        assertEquals("p2", request.header("x-profile-id"))
        assertNull(request.header("x-profile-token"))
    }

    @Test
    fun aBearer401SignsOutAndAnyOther401IsAnError() = runTest {
        var signedOut = 0
        val revoked = FetchWebsiteClient(Fake { HttpResponse(401, "{}", mapOf("WWW-Authenticate" to "Bearer error=\"invalid_token\"")) }, { session }) { signedOut++ }
        assertFailsWith<FetchWebsiteSignedOutException> { revoked.profiles() }
        assertEquals(1, signedOut)
        assertEquals(false, revoked.checkSession())
        assertEquals(2, signedOut)

        var wrongPinSignedOut = 0
        val wrongPin = FetchWebsiteClient(Fake { HttpResponse(401, """{"error":"Wrong PIN"}""") }, { session }) { wrongPinSignedOut++ }
        assertNull(wrongPin.verifyPin("p1", "1234"))
        assertEquals(0, wrongPinSignedOut)
    }

    @Test
    fun aBearerChallengeAnywhereInTheHeaderSignsOutButBasicAloneDoesNot() = runTest {
        suspend fun signsOut(challenge: String): Boolean {
            var signedOut = 0
            val client = FetchWebsiteClient(Fake { HttpResponse(401, "{}", mapOf("WWW-Authenticate" to challenge)) }, { session }) { signedOut++ }
            runCatching { client.profiles() }
            return signedOut == 1
        }
        assertEquals(true, signsOut("Basic realm=\"fetch\", Bearer error=\"invalid_token\""))
        assertEquals(true, signsOut("bearer"))
        assertEquals(false, signsOut("Basic realm=\"fetch\""))
        assertEquals(false, signsOut("Basic realm=\"fetch\", charset=\"Bearer\""))
    }

    @Test
    fun anAnswerToASessionThatEndedMeanwhileIsDropped() = runTest {
        var current: WebsiteSession? = session
        var signedOut = 0
        // The website revokes the old token, but a new pairing replaced it while the call was out.
        val client = FetchWebsiteClient(Fake {
            current = WebsiteSession(session.serverUrl, "new-token", session.deviceName)
            HttpResponse(401, "{}", mapOf("WWW-Authenticate" to "Bearer"))
        }, { current }) { signedOut++ }
        assertFailsWith<FetchWebsiteSignedOutException> { client.profiles() }
        assertEquals(0, signedOut, "the new session stays")

        // A good answer to a session that was signed out is dropped too.
        current = session
        val late = FetchWebsiteClient(Fake {
            current = null
            HttpResponse(200, """{"profiles":[]}""")
        }, { current }, dropStaleAnswers = true)
        assertFailsWith<FetchWebsiteSignedOutException> { late.profiles() }
    }

    @Test
    fun errorsCarryTheWebsitesCode() = runTest {
        val conflict = FetchWebsiteClient(Fake { HttpResponse(412, """{"error":"Changed","code":"version_conflict"}""") }, { session })
        val e = assertFailsWith<FetchWebsiteException> { conflict.putAddons("p1", null, emptyList(), version = 2) }
        assertTrue(e.isVersionConflict)
        assertEquals("Changed", e.message)

        val locked = FetchWebsiteClient(Fake { HttpResponse(403, """{"error":"Locked","code":"profile_verification_required"}""") }, { session })
        assertTrue(assertFailsWith<FetchWebsiteException> { locked.addons("p1", null) }.isProfileLocked)

        val lockout = FetchWebsiteClient(Fake { HttpResponse(429, """{"error":"Wait","retryAfterSec":30}""") }, { session })
        assertEquals(30, assertFailsWith<FetchWebsiteException> { lockout.verifyPin("p1", "0000") }.retryAfterSec)
    }

    @Test
    fun withoutASessionNothingIsSent() = runTest {
        val http = Fake { HttpResponse(200, "{}") }
        assertFailsWith<FetchWebsiteSignedOutException> { FetchWebsiteClient(http, { null }).profiles() }
        assertTrue(http.sent.isEmpty())
    }

    @Test
    fun pairingByCode() = runTest {
        var poll = HttpResponse(202, "")
        val http = Fake { request ->
            if (request.url.endsWith("/devices/pair/start")) {
                HttpResponse(200, """{"code":"ABCD","pollSecret":"ps","expiresAt":"2026-12-15T20:00:00Z"}""")
            } else {
                poll
            }
        }
        val client = FetchWebsiteClient(http, { null })
        val start = client.startPairing("https://fetch.example.com/api", "Apple TV")
        assertEquals("ABCD", start.code)
        assertEquals("""{"name":"Apple TV"}""", http.sent[0].body)
        assertEquals(WebsitePairingPoll.Pending, client.pollPairing("https://fetch.example.com/api", "ps"))
        assertEquals("ps", http.sent[1].header("x-pairing-secret"))
        poll = HttpResponse(404, "")
        assertEquals(WebsitePairingPoll.Expired, client.pollPairing("https://fetch.example.com/api", "ps"))
        poll = HttpResponse(200, """{"status":"approved","token":"tok","device":{"id":"d1","name":"Bedroom TV"}}""")
        assertEquals(WebsitePairingPoll.Approved("tok", "Bedroom TV"), client.pollPairing("https://fetch.example.com/api", "ps"))
    }

    @Test
    fun resolveServerFindsTheApiBehindTheWebsite() = runTest {
        val http = Fake { request ->
            when (request.url) {
                "https://fetch.example.com/health" -> HttpResponse(200, "<html></html>")
                "https://fetch.example.com/fetch-server.json" -> HttpResponse(200, """{"api":"/api"}""")
                "https://fetch.example.com/api/health" -> HttpResponse(200, """{"service":"api"}""")
                else -> throw IllegalStateException("offline")
            }
        }
        val resolved = FetchWebsiteClient(http, { null }).resolveServer("fetch.example.com")
        assertEquals("https://fetch.example.com/api", resolved?.apiUrl)
        assertEquals("https://fetch.example.com", resolved?.webUrl)
    }

    @Test
    fun listItemsFollowTheCursor() = runTest {
        val http = Fake { request ->
            if ("cursor=" in request.url) {
                HttpResponse(200, """{"items":[{"id":"2","type":"movie","imdbId":"tt2","addedAt":"2026-01-01T00:00:00Z"}]}""")
            } else {
                HttpResponse(200, """{"items":[{"id":"1","type":"movie","imdbId":"tt1","addedAt":"2026-01-01T00:00:00Z"}],"nextCursor":"c 1"}""")
            }
        }
        val items = FetchWebsiteClient(http, { session }).listItems("p1", null, "watch later")
        assertEquals(2, items.size)
        assertEquals("https://fetch.example.com/api/lists/watch%20later/items?limit=500&cursor=c%201", http.sent[1].url)
    }
}
