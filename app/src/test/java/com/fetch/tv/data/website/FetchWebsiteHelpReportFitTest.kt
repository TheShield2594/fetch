package com.fetch.tv.data.website

import io.mockk.mockk
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FetchWebsiteHelpReportFitTest {
    private val client = FetchWebsiteClient(mockk(relaxed = true), OkHttpClient(), appVersion = "1.9.9")

    private fun bytes(report: WebsiteHelpReport) =
        Json.encodeToString(WebsiteHelpReport.serializer(), report).toByteArray(Charsets.UTF_8).size

    private fun row(key: String, detail: String = "fine") = WebsiteHelpReportRow(key, "good", key, detail)

    private fun addon(i: Int) =
        WebsiteHelpReportAddon("Addon $i", enabled = true, status = "ok", manifestUrl = "https://addon$i.example/" + "p".repeat(300) + "/manifest.json")

    @Test
    fun `a report that fits is sent as it is`() {
        val report = WebsiteHelpReport(listOf(row("sources", "x".repeat(5_000))), listOf(addon(1)), "1.9.9")
        assertSame(report, client.fitHelpReport(report))
    }

    @Test
    fun `one very long row is cut to what the website keeps, not left to hold the report over`() {
        val report = WebsiteHelpReport(
            rows = listOf(row("sources", "Failing: " + "n".repeat(40_000)), row("network")),
            addons = listOf(addon(1))
        )

        val fitted = client.fitHelpReport(report)

        assertTrue(bytes(fitted) <= FetchWebsiteClient.MAX_HELP_REPORT_BYTES)
        assertEquals(listOf("sources", "network"), fitted.rows.map { it.key })
        assertEquals(600, fitted.rows[0].detail.length)
        // Cutting the row was enough: the addon stays.
        assertEquals(report.addons, fitted.addons)
    }

    @Test
    fun `addons at the end are left out whole, never with a shortened address`() {
        val addons = (1..100).map(::addon)
        val fitted = client.fitHelpReport(WebsiteHelpReport(listOf(row("sources")), addons))

        assertTrue(bytes(fitted) <= FetchWebsiteClient.MAX_HELP_REPORT_BYTES)
        assertTrue(fitted.addons.size in 1 until 100)
        assertEquals(addons.take(fitted.addons.size), fitted.addons)
    }

    @Test
    fun `an address longer than the website keeps is left off rather than cut`() {
        val long = WebsiteHelpReportAddon("Long", true, "ok", "https://a.example/" + "p".repeat(3_000))
        val fitted = client.fitHelpReport(WebsiteHelpReport(listOf(row("sources", "x".repeat(31_000))), listOf(long)))

        assertNull(fitted.addons.single().manifestUrl)
    }

    @Test
    fun `rows that still can't fit go from the end`() {
        // Forty rows of 600 four-byte characters each are far past the limit even once cut.
        val rows = (1..40).map { row("row$it", "📺".repeat(1_000)) }
        val fitted = client.fitHelpReport(WebsiteHelpReport(rows, listOf(addon(1))))

        assertTrue(bytes(fitted) <= FetchWebsiteClient.MAX_HELP_REPORT_BYTES)
        assertTrue(fitted.addons.isEmpty())
        assertEquals(rows.take(fitted.rows.size).map { it.key }, fitted.rows.map { it.key })
        assertTrue(fitted.rows.isNotEmpty())
    }
}
