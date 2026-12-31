package com.fetch.tv.data.website

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PairingHubClientTest {

    private class Fake(private val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse = answer(request).also { sent += request }
    }

    @Test
    fun startSendsTheNameAndOnlyTheHashOfTheSecret() = runTest {
        val http = Fake { HttpResponse(200, """{"code":"AB12","pollSecret":"p","expiresAt":"2026-12-15T20:00:00Z","linkUrl":"https://watchfetch.tv/link?code=AB12"}""") }
        val start = PairingHubClient(http, "https://hub.test/api/").start("Living room", "abc123")
        assertEquals("AB12", start.code)
        assertEquals(3, start.intervalSec)
        val request = http.sent.single()
        assertEquals("POST", request.method)
        assertEquals("https://hub.test/api/hub/pair/start", request.url)
        assertEquals("""{"name":"Living room","handoffHash":"abc123"}""", request.body)
    }

    @Test
    fun pollReadsPendingExpiredAndLinked() = runTest {
        var next = HttpResponse(202, "")
        val http = Fake { next }
        val hub = PairingHubClient(http, "https://hub.test/api")
        assertEquals(HubPairingPoll.Pending, hub.poll("s"))
        assertEquals("s", http.sent.single().header("x-pairing-secret"))
        next = HttpResponse(404, "")
        assertEquals(HubPairingPoll.Expired, hub.poll("s"))
        next = HttpResponse(200, """{"status":"linked","api":"https://fetch.example.com/api/","web":"https://fetch.example.com"}""")
        assertEquals(HubPairingPoll.Linked("https://fetch.example.com/api", "https://fetch.example.com"), hub.poll("s"))
        // A linked answer without a usable API address waits on.
        next = HttpResponse(200, """{"status":"linked","api":"javascript:alert(1)"}""")
        assertEquals(HubPairingPoll.Pending, hub.poll("s"))
        next = HttpResponse(503, "")
        assertEquals(503, assertFailsWith<PairingHubException> { hub.poll("s") }.status)
    }

    @Test
    fun theHandoffSecretAndItsHash() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PairingHubClient.hash("abc"))
        val secret = PairingHubClient.newHandoffSecret()
        assertEquals(43, secret.length)
        assertTrue(secret.all { it.isLetterOrDigit() || it == '-' || it == '_' }, secret)
        assertTrue(secret != PairingHubClient.newHandoffSecret())
        assertEquals("https://watchfetch.tv/link?code=AB+12", PairingHubClient.linkUrl("AB 12"))
    }

    @Test
    fun theCheckIsFourReadableCharactersAfterTheHubsCode() {
        val checks = List(200) { PairingHubClient.newCheck() }
        assertTrue(checks.all { Regex("[A-HJKMNP-TV-Z2-9]{4}").matches(it) }, checks.toString())
        assertTrue(checks.toSet().size > 190)
        assertEquals("ABCD-EFGH-JKMN", PairingHubClient.shownCode("ABCD-EFGH", "JKMN"))
    }

    @Test
    fun anAddressThatCouldPassForAnotherIsRefused() {
        assertEquals("http://192.168.1.25:7000", PairingHubClient.httpUrlOrNull("http://192.168.1.25:7000/"))
        listOf(
            "https://yours.example@other.example/api",
            "https://other.example/?https://yours.example",
            "https://other.example/#yours.example",
            "https://other.example\\yours.example",
            "https://other.example/\u202Eelpmaxe.sruoy",
            "https://y\u043Eurs.example/api",
            "https://other.example/\nhttps://yours.example",
            "https://other.example/" + "a".repeat(300)
        ).forEach { assertEquals(null, PairingHubClient.httpUrlOrNull(it), it) }
    }

    private fun HttpRequest.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}
