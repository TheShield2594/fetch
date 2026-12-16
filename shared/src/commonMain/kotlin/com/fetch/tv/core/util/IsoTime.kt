package com.fetch.tv.core.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Instant

/*
 * ISO-8601 parsing and printing. On the JVM (Android and desktop) each of these is the java.time
 * call it replaced, so what parses and how instants print there is exactly what it was. Elsewhere
 * (tvOS) they are the portable versions in IsoTimePortable.kt, which IsoTimeParityTest holds to
 * the JVM's answers.
 */

/** `Instant.parse`, else `OffsetDateTime.parse`, in epoch milliseconds; null when neither reads [value]. */
expect fun parseIsoInstantMillis(value: String): Long?

/** `Instant.parse`, else `OffsetDateTime.parse`, else `ZonedDateTime.parse`; null when none reads [value]. */
expect fun parseIsoZonedInstant(value: String): Instant?

/** `LocalDateTime.parse` (ISO, no zone); null when it can't read [value]. */
expect fun parseIsoLocalDateTime(value: String): LocalDateTime?

/** `LocalDate.parse` (ISO); null when it can't read [value]. */
expect fun parseIsoLocalDate(value: String): LocalDate?

/** The current instant as `Instant.now().toString()` writes it. */
expect fun nowIsoInstant(): String

/** [epochMs] as `Instant.ofEpochMilli(epochMs).toString()` writes it: `2024-01-02T03:04:05Z`, or with `.123` when there are milliseconds. */
expect fun epochMillisToIsoInstant(epochMs: Long): String

/**
 * An HTTP date (`Retry-After`, RFC 1123: `Wed, 21 Oct 2015 07:28:00 GMT`), as
 * `ZonedDateTime.parse(value, RFC_1123_DATE_TIME)` reads it, in epoch milliseconds; null when it
 * can't read [value].
 */
expect fun parseHttpDateMillis(value: String): Long?
