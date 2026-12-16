package com.fetch.tv.core.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.format.DateTimeComponents
import kotlinx.datetime.format.alternativeParsing
import kotlinx.datetime.format.char
import kotlinx.datetime.format.optional
import kotlin.time.Clock
import kotlin.time.Instant

/*
 * The java.time-free versions of IsoTime.kt, used where there is no java.time (tvOS). They live
 * in commonMain, not appleMain, so IsoTimeParityTest can run them on the JVM against the
 * java.time answers.
 */

/** An offset date-time with an optional `[Region/Id]` after it, as `ZonedDateTime.parse` reads. */
private val isoOffsetWithOptionalRegion = DateTimeComponents.Format {
    date(LocalDate.Formats.ISO)
    alternativeParsing({ char('t') }) { char('T') }
    hour(); char(':'); minute()
    optional { char(':'); second(); optional { char('.'); secondFraction(1, 9) } }
    // java.time also reads an offset of whole hours, `+01`, which kotlinx's ISO offset doesn't.
    alternativeParsing({ offsetHours() }) { offset(UtcOffset.Formats.ISO) }
    alternativeParsing({ char('['); timeZoneId(); char(']') }) { }
}

internal fun portableParseIsoInstantMillis(value: String): Long? =
    portableParseIsoOffsetInstant(value, allowRegion = false)?.toEpochMilliseconds()

internal fun portableParseIsoZonedInstant(value: String): Instant? =
    portableParseIsoOffsetInstant(value, allowRegion = true)

private fun portableParseIsoOffsetInstant(value: String, allowRegion: Boolean): Instant? {
    val components = runCatching { isoOffsetWithOptionalRegion.parse(value) }.getOrNull() ?: return null
    if (!allowRegion && components.timeZoneId != null) return null
    return runCatching { components.toInstantUsingOffset() }.getOrNull()
}

internal fun portableParseIsoLocalDateTime(value: String): LocalDateTime? =
    runCatching { LocalDateTime.parse(value) }.getOrNull()

internal fun portableParseIsoLocalDate(value: String): LocalDate? =
    runCatching { LocalDate.parse(value) }.getOrNull()

internal fun portableNowIsoInstant(): String = Clock.System.now().toString()

internal fun portableEpochMillisToIsoInstant(epochMs: Long): String = Instant.fromEpochMilliseconds(epochMs).toString()

internal fun portableParseHttpDateMillis(value: String): Long? {
    // java.time reads the names in any case ("wed", "OCT", "gmt"); kotlinx only as written.
    val normalized = httpDateWord.replace(value) { match ->
        val word = match.value.lowercase()
        if (word == "gmt") "GMT" else word.replaceFirstChar { it.uppercaseChar() }
    }
    return runCatching { DateTimeComponents.Formats.RFC_1123.parse(normalized).toInstantUsingOffset().toEpochMilliseconds() }.getOrNull()
}

private val httpDateWord = Regex("[A-Za-z]+")
