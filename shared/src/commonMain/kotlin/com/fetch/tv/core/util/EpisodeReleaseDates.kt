package com.fetch.tv.core.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

private val ISO_DATE_PATTERN = Regex("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)")

/**
 * Converts timestamped episode releases into the viewer's local calendar date. Plain dates have
 * no timezone information and are preserved as supplied by the provider.
 */
fun releaseLocalDate(
    raw: String?,
    zone: TimeZone = TimeZone.currentSystemDefault()
): LocalDate? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null

    return parseIsoLocalDate(value)
        ?: parseIsoZonedInstant(value)?.toLocalDateTime(zone)?.date
        ?: parseIsoLocalDateTime(value)?.date
        ?: parseEmbeddedReleaseDate(value)
}

/**
 * Returns whether a known release has been reached. Zoned timestamps use their exact instant,
 * while date-only values use UTC midnight. A local timestamp without a zone is interpreted in
 * [zone], the viewer's.
 */
fun isReleaseAired(
    raw: String?,
    now: Instant = Clock.System.now(),
    zone: TimeZone = TimeZone.currentSystemDefault()
): Boolean? {
    val releaseInstant = releaseInstant(raw, zone) ?: return null
    return releaseInstant <= now
}

fun releaseInstant(
    raw: String?,
    zone: TimeZone = TimeZone.currentSystemDefault()
): Instant? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null

    return parseIsoZonedInstant(value)
        ?: parseIsoLocalDateTime(value)?.toInstant(zone)
        ?: parseIsoLocalDate(value)?.atStartOfDayIn(TimeZone.UTC)
        ?: parseEmbeddedReleaseDate(value)?.atStartOfDayIn(TimeZone.UTC)
}

/**
 * Uses the add-on release timestamp unless the user explicitly opts into TMDB's date-only
 * broadcaster calendar dates.
 */
fun selectEpisodeReleaseValue(
    addonReleased: String?,
    tmdbAirDate: String?,
    useTmdbReleaseDates: Boolean
): String? {
    val addonValue = addonReleased?.trim()?.takeIf { it.isNotEmpty() }
    if (!useTmdbReleaseDates) return addonValue
    return tmdbAirDate?.trim()?.takeIf { it.isNotEmpty() } ?: addonValue
}

private fun parseEmbeddedReleaseDate(value: String): LocalDate? =
    ISO_DATE_PATTERN.find(value)?.value?.let(::parseIsoLocalDate)
