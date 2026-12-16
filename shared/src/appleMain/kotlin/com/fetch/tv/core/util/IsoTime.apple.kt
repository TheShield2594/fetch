package com.fetch.tv.core.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.time.Instant

actual fun parseIsoInstantMillis(value: String): Long? = portableParseIsoInstantMillis(value)

actual fun parseIsoZonedInstant(value: String): Instant? = portableParseIsoZonedInstant(value)

actual fun parseIsoLocalDateTime(value: String): LocalDateTime? = portableParseIsoLocalDateTime(value)

actual fun parseIsoLocalDate(value: String): LocalDate? = portableParseIsoLocalDate(value)

actual fun nowIsoInstant(): String = portableNowIsoInstant()

actual fun epochMillisToIsoInstant(epochMs: Long): String = portableEpochMillisToIsoInstant(epochMs)

actual fun parseHttpDateMillis(value: String): Long? = portableParseHttpDateMillis(value)
