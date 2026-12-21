package com.fetch.tv.data.website.api

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FetchWebsiteHelpTest {

    private class Fake(private val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val session = WebsiteSession("https://fetch.example.com/api", "device-token", "Apple TV")

    private fun HttpRequest.header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private val report = WebsiteHelpReport(
        rows = listOf(WebsiteHelpReportRow("sources", "good", "Sources", "All 2 of your sources are answering.")),
        addons = listOf(WebsiteHelpReportAddon("Cinemeta", true, "ok", "https://v3-cinemeta.strem.io/manifest.json")),
        appVersion = "1.0",
    )

    @Test
    fun startSendsTheSlotTheReportAndThePinToken() = runTest {
        val http = Fake { HttpResponse(200, """{"id":"h1","code":"482913","expiresAt":"2030-01-01T00:00:00Z","helpUrl":"https://fetch.example.com/help"}""") }
        val started = FetchWebsiteClient(http, { session }).startHelp(2, report, profileToken = "pt")
        assertEquals("482913", started.code)
        assertEquals("https://fetch.example.com/help", started.helpUrl)
        assertEquals(5, started.pollIntervalSec)
        val request = http.sent.single()
        assertEquals("POST", request.method)
        assertEquals("https://fetch.example.com/api/devices/me/help", request.url)
        assertEquals("pt", request.header("x-profile-token"))
        val body = Json.parseToJsonElement(request.body!!).jsonObject
        assertEquals(2, body["profileSlot"]!!.jsonPrimitive.int)
        assertEquals("Sources", body["report"]!!.jsonObject["rows"]!!.jsonArray[0].jsonObject["title"]!!.jsonPrimitive.content)
    }

    @Test
    fun aSessionThatEndedReadsAsNull() = runTest {
        val http = Fake { HttpResponse(200, """{"session":null}""") }
        assertNull(FetchWebsiteClient(http, { session }).helpSession())
        val open = FetchWebsiteClient(Fake { HttpResponse(200, """{"session":{"id":"h1","expiresAt":"2030-01-01T00:00:00Z","helper":{"name":"Sam"},"changedAt":"2030-01-01T00:00:01Z"}}""") }, { session }).helpSession()
        assertEquals("Sam", open?.helper?.name)
        assertEquals("2030-01-01T00:00:01Z", open?.changedAt)
    }

    @Test
    fun reportAndStopUseTheirOwnRoutes() = runTest {
        val http = Fake { HttpResponse(200, "{}") }
        val client = FetchWebsiteClient(http, { session })
        client.putHelpReport(report)
        client.stopHelp()
        assertEquals(listOf("PUT https://fetch.example.com/api/devices/me/help/report", "DELETE https://fetch.example.com/api/devices/me/help"), http.sent.map { "${it.method} ${it.url}" })
    }

    @Test
    fun aReportTooBigForTheWebsiteLosesAddonsFromTheEndBeforeAnyRow() {
        val addons = (1..400).map { WebsiteHelpReportAddon("Addon $it", true, "ok", "https://addon$it.example.com/" + "x".repeat(400) + "/manifest.json") }
        val fitted = WebsiteHelpReportLimits.fit(report.copy(addons = addons))
        assertTrue(Json.encodeToString(WebsiteHelpReport.serializer(), fitted).encodeToByteArray().size <= WebsiteHelpReportLimits.MAX_BYTES)
        assertEquals(report.rows, fitted.rows)
        assertEquals("Addon 1", fitted.addons.first().name)
        assertTrue(fitted.addons.size < WebsiteHelpReportLimits.MAX_ADDONS)
        // One that fits goes as it is.
        assertEquals(report, WebsiteHelpReportLimits.fit(report))
    }
}
