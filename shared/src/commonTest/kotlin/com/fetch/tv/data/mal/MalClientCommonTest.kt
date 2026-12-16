package com.fetch.tv.data.mal

import com.fetch.tv.core.util.formUrlDecode
import com.fetch.tv.data.anime.AnimeEntry
import com.fetch.tv.data.anime.AnimeListStatus
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingException
import com.fetch.tv.data.tracking.TrackingTokens
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MalClientCommonTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private fun form(request: HttpRequest): Map<String, String> =
        request.body!!.split('&').associate { formUrlDecode(it.substringBefore('=')) to formUrlDecode(it.substringAfter('=')) }

    private val nowMs = 1_700_000_000_000L

    @Test
    fun `the sign-in link carries the plain PKCE challenge and the callback page`() {
        val client = MalClient(Fake { HttpResponse(500, "") }, " mal-id ", "")
        val url = client.authorizeUrl("verifier-1", "state-1")
        assertTrue(url.startsWith("https://myanimelist.net/v1/oauth2/authorize?"))
        val params = url.substringAfter('?').split('&').associate { it.substringBefore('=') to formUrlDecode(it.substringAfter('=')) }
        assertEquals("mal-id", params["client_id"])
        assertEquals("verifier-1", params["code_challenge"])
        assertEquals("plain", params["code_challenge_method"])
        assertEquals(MalClient.DEFAULT_REDIRECT_URI, params["redirect_uri"])
        assertEquals("state-1", params["state"])
    }

    @Test
    fun `a code is exchanged with its verifier and a refused one is an auth failure`() = runTest {
        val fake = Fake { HttpResponse(200, """{"token_type":"Bearer","expires_in":2678400,"access_token":"a1","refresh_token":"r1"}""") }
        val client = MalClient(fake, "mal-id", "https://example.org/cb", now = { nowMs })
        assertEquals(TrackingTokens("a1", "r1", nowMs / 1000 + 2_678_400), client.exchangeCode("code-1", "verifier-1"))
        val sent = fake.sent.single()
        assertEquals("https://myanimelist.net/v1/oauth2/token", sent.url)
        assertEquals("application/x-www-form-urlencoded", sent.contentType)
        assertEquals(
            mapOf("client_id" to "mal-id", "grant_type" to "authorization_code", "code" to "code-1", "code_verifier" to "verifier-1", "redirect_uri" to "https://example.org/cb"),
            form(sent)
        )

        val refused = MalClient(Fake { HttpResponse(400, """{"error":"invalid_grant","message":"Authorization code has expired"}""") }, "mal-id")
        assertEquals("Authorization code has expired", assertFailsWith<TrackingAuthException> { refused.refresh("r1") }.message)
        val down = MalClient(Fake { HttpResponse(503, "") }, "mal-id")
        assertTrue(assertFailsWith<TrackingException> { down.refresh("r1") } !is TrackingAuthException)
    }

    @Test
    fun `an entry reads its list status and progress and saving writes them as MyAnimeList names them`() = runTest {
        val fake = Fake { request ->
            when (request.method) {
                "GET" -> HttpResponse(200, """{"id":21,"num_episodes":12,"my_list_status":{"status":"on_hold","num_episodes_watched":4,"is_rewatching":false}}""")
                else -> HttpResponse(200, "{}")
            }
        }
        val client = MalClient(fake, "mal-id")
        assertEquals(AnimeEntry(AnimeListStatus.PAUSED, 4, 12), client.entry("tok", 21))
        assertEquals("Bearer tok", fake.sent.single().headers["Authorization"])

        client.saveProgress("tok", 21, 5, AnimeListStatus.CURRENT)
        val save = fake.sent.last()
        assertEquals("PATCH", save.method)
        assertEquals("https://api.myanimelist.net/v2/anime/21/my_list_status", save.url)
        assertEquals(mapOf("num_watched_episodes" to "5", "status" to "watching"), form(save))
        client.saveProgress("tok", 21, 12, AnimeListStatus.COMPLETED)
        assertEquals(mapOf("num_watched_episodes" to "12", "status" to "completed", "is_rewatching" to "false"), form(fake.sent.last()))
        client.saveProgress("tok", 21, 6, AnimeListStatus.REPEATING)
        assertEquals(mapOf("num_watched_episodes" to "6", "is_rewatching" to "true"), form(fake.sent.last()))

        assertNull(MalClient(Fake { HttpResponse(404, """{"error":"not_found"}""") }, "mal-id").entry("tok", 99))
        assertFailsWith<TrackingAuthException> { MalClient(Fake { HttpResponse(401, "") }, "mal-id").entry("tok", 21) }
    }

    @Test
    fun `verifiers use only unreserved characters`() {
        val verifier = MalClient.newVerifier()
        assertEquals(128, verifier.length)
        assertTrue(verifier.all { it.isLetterOrDigit() || it in "-._~" })
        assertEquals(32, MalClient.newVerifier(32).length)
        assertTrue(MalClient.newVerifier() != verifier)
    }

    @Test
    fun `statuses and pasted callbacks read as on the Android TV`() {
        assertEquals(AnimeListStatus.PLANNING, malStatusOf("plan_to_watch", rewatching = false))
        assertEquals(AnimeListStatus.REPEATING, malStatusOf("completed", rewatching = true))
        AnimeListStatus.entries.filter { it != AnimeListStatus.REPEATING }.forEach { assertEquals(it, malStatusOf(malStatusName(it), rewatching = false)) }
        assertEquals(MalCallback("def502abc", null), parseMalCallback("  def502abc "))
        assertEquals(MalCallback("def+502", "xyz"), parseMalCallback("https://example.github.io/fetch/mal-callback.html?code=def%2B502&state=xyz"))
        assertNull(parseMalCallback("two words"))
        assertNull(parseMalCallback("https://example.github.io/mal-callback.html?error=access_denied&code="))
    }
}
