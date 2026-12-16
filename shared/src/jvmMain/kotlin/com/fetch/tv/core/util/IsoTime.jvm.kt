package com.fetch.tv.core.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.datetime.toKotlinLocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import kotlin.time.Instant
import kotlin.time.toKotlinInstant

actual fun parseIsoInstantMillis(value: String): Long? = runCatching { java.time.Instant.parse(value).toEpochMilli() }
    .recoverCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
    .getOrNull()

actual fun parseIsoZonedInstant(value: String): Instant? =
    (runCatching { java.time.Instant.parse(value) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
        ?: runCatching { ZonedDateTime.parse(value).toInstant() }.getOrNull())
        ?.toKotlinInstant()

actual fun parseIsoLocalDateTime(value: String): LocalDateTime? =
    runCatching { java.time.LocalDateTime.parse(value) }.getOrNull()?.toKotlinLocalDateTime()

actual fun parseIsoLocalDate(value: String): LocalDate? =
    runCatching { java.time.LocalDate.parse(value) }.getOrNull()?.toKotlinLocalDate()

actual fun nowIsoInstant(): String = java.time.Instant.now().toString()

actual fun epochMillisToIsoInstant(epochMs: Long): String = java.time.Instant.ofEpochMilli(epochMs).toString()

actual fun parseHttpDateMillis(value: String): Long? =
    runCatching { ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
