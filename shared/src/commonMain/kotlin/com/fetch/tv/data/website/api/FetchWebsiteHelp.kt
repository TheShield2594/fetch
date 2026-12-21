package com.fetch.tv.data.website.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Ask a helper (`/devices/me/help`): the person at the TV asks for help, and someone signed in to
// the website types the code shown, sees the device's Check everything report, and may change the
// profile's settings and addons for up to an hour. The Android TV's models are its own
// (com.fetch.tv.data.website.WebsiteHelp*); these are the same shapes for the Apple TV.

/** What `POST /devices/me/help` answers: the code to read out, and where the helper types it. */
@Serializable
data class WebsiteHelpStart(
    val id: String,
    val code: String,
    val expiresAt: String,
    val helpUrl: String? = null,
    val helper: WebsiteHelper? = null,
    val pollIntervalSec: Int = 5,
)

/** An open help session as the device sees it. [changedAt] moves each time the helper changes something. */
@Serializable
data class WebsiteHelpSession(
    val id: String,
    val expiresAt: String,
    val helper: WebsiteHelper? = null,
    val changedAt: String? = null,
    val pollIntervalSec: Int = 5,
)

@Serializable
data class WebsiteHelper(val name: String)

@Serializable
internal data class WebsiteHelpSessionBody(val session: WebsiteHelpSession? = null)

/** The Check everything screen in the device's own words, for the helper's page. */
@Serializable
data class WebsiteHelpReport(
    val rows: List<WebsiteHelpReportRow>,
    val addons: List<WebsiteHelpReportAddon> = emptyList(),
    val appVersion: String? = null,
)

@Serializable
data class WebsiteHelpReportRow(
    val key: String,
    /** "good", "attention" or "checking". */
    val tone: String,
    val title: String,
    val detail: String,
)

@Serializable
data class WebsiteHelpReportAddon(
    val name: String,
    val enabled: Boolean,
    /** "ok", "slow", "failing" or "unknown". */
    val status: String,
    /** The manifest address, so the website can tell which of its addons this is. */
    val manifestUrl: String? = null,
)

/** What the website keeps of a report (`parseHelpReport` in the API's lib/help-session.ts). */
object WebsiteHelpReportLimits {
    /** Under the website's 32 KiB for a report, with room for how it counts the bytes. */
    const val MAX_BYTES = 30 * 1024
    const val MAX_ROWS = 40
    const val MAX_KEY = 40
    const val MAX_TITLE = 200
    const val MAX_DETAIL = 600
    const val MAX_ADDONS = 100
    const val MAX_ADDON_NAME = 120
    const val MAX_ADDRESS = 2048
    const val MAX_APP_VERSION = 40

    /**
     * [report] cut to what the website takes, as the Android TV's `fitHelpReport`: one that fits
     * is sent as it is. Otherwise every field is cut to what the website keeps of it anyway, then
     * addons at the end are left out whole (an address is never shortened, which would stop the
     * website matching it), then rows at the end, only if it still doesn't fit.
     */
    fun fit(report: WebsiteHelpReport, json: Json = Json): WebsiteHelpReport {
        fun size(candidate: WebsiteHelpReport) =
            json.encodeToString(WebsiteHelpReport.serializer(), candidate).encodeToByteArray().size
        if (size(report) <= MAX_BYTES) return report
        var candidate = WebsiteHelpReport(
            rows = report.rows.take(MAX_ROWS).map { row ->
                row.copy(key = row.key.cutTo(MAX_KEY), title = row.title.cutTo(MAX_TITLE), detail = row.detail.cutTo(MAX_DETAIL))
            },
            addons = report.addons.take(MAX_ADDONS).map { addon ->
                addon.copy(name = addon.name.cutTo(MAX_ADDON_NAME), manifestUrl = addon.manifestUrl?.takeIf { it.length <= MAX_ADDRESS })
            },
            appVersion = report.appVersion?.cutTo(MAX_APP_VERSION),
        )
        while (size(candidate) > MAX_BYTES && candidate.addons.isNotEmpty()) candidate = candidate.copy(addons = candidate.addons.dropLast(1))
        while (size(candidate) > MAX_BYTES && candidate.rows.isNotEmpty()) candidate = candidate.copy(rows = candidate.rows.dropLast(1))
        return candidate
    }

    /** At most [max] chars, as the website counts them, without splitting a character in two. */
    private fun String.cutTo(max: Int): String =
        if (length <= max) this else take(if (this[max - 1].isHighSurrogate()) max - 1 else max)
}
