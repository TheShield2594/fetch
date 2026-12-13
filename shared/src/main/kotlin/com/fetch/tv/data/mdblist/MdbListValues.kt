package com.fetch.tv.data.mdblist

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/*
 * How both apps read values out of MDBList's answers (#1446). MDBList is loose about types (ids
 * come as numbers or strings, timestamps in several formats), so every reader is lenient about
 * the form and returns null for anything it cannot read; each app decides whether that fails the
 * answer (the TV) or skips the row (desktop).
 */

/** The first of [names] holding non-blank text, trimmed. */
fun JsonObject.text(vararg names: String): String? = names.firstNotNullOfOrNull { name ->
    (get(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
}

/** The first of [names] holding a whole number, written as `12`, `"12"` or `12.0`. */
fun JsonObject.number(vararg names: String): Long? = names.firstNotNullOfOrNull { name ->
    text(name)?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.takeIf { d -> d % 1.0 == 0.0 }?.toLong() }
}

/** As [number], when it fits an Int. */
fun JsonObject.integer(vararg names: String): Int? = number(*names)
    ?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }?.toInt()

fun JsonObject.flag(name: String): Boolean? = (get(name) as? JsonPrimitive)?.booleanOrNull

private val mdbListLocalTimestamp = DateTimeFormatterBuilder()
    .appendPattern("yyyy-MM-dd HH:mm:ss")
    .optionalStart()
    .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
    .optionalEnd()
    .toFormatter()

/**
 * An MDBList time in epoch milliseconds: ISO-8601 with a zone or offset, or `yyyy-MM-dd HH:mm:ss[.f]`
 * in UTC; null for anything else.
 */
fun mdbListTimestampMillis(value: String): Long? = runCatching { Instant.parse(value).toEpochMilli() }
    .recoverCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
    .recoverCatching { LocalDateTime.parse(value, mdbListLocalTimestamp).toInstant(ZoneOffset.UTC).toEpochMilli() }
    .getOrNull()

/**
 * As [mdbListTimestampMillis], else the date its first ten characters name, at midnight UTC. For
 * values only used to order things (when an item was listed), which external lists give as bare
 * dates, so one odd value doesn't fail a whole answer.
 */
fun mdbListDateMillis(value: String): Long? = mdbListTimestampMillis(value)
    ?: runCatching { LocalDate.parse(value.take(10)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()

/** A poster or backdrop: a full URL as given, a TMDB path at [size], or null. */
fun mdbListImageUrl(value: String?, size: String): String? = when {
    value == null -> null
    value.startsWith("https://") || value.startsWith("http://") -> value
    value.startsWith('/') && !value.startsWith("//") -> "https://image.tmdb.org/t/p/$size$value"
    else -> null
}

/**
 * Where a paged answer goes next, from its `pagination` object (or the answer itself). MDBList
 * pages by cursor or by offset; [hasMore] falls back to offset + limit < total when unsaid.
 */
data class MdbListPagination(val cursor: String?, val offset: Long?, val limit: Long?, val total: Long?, val hasMore: Boolean) {
    /** The next offset, or null when there is none or the numbers can't give a sound one. */
    val nextOffset: Int?
        get() = if (!hasMore || offset == null || offset < 0L || limit == null || limit < 1L || offset + limit > Int.MAX_VALUE) {
            null
        } else (offset + limit).toInt()

    companion object {
        fun of(payload: JsonObject): MdbListPagination {
            val pagination = payload["pagination"] as? JsonObject ?: payload
            val offset = pagination.number("offset")
            val limit = pagination.number("limit")
            val total = pagination.number("total")
            val hasMore = pagination.flag("has_more")
                ?: (offset != null && limit != null && total != null && offset + limit < total)
            return MdbListPagination(pagination.text("next_cursor"), offset, limit, total, hasMore)
        }
    }
}

/**
 * MDBList's `sort=released` order, oldest first. Which way `order` runs is undocumented, so it is
 * checked against the items' own release dates (or years) and turned round when newest came first.
 */
fun <T> List<T>.mdbListOldestFirst(released: (T) -> String?): List<T> {
    val dates = mapNotNull(released)
    return if (dates.isNotEmpty() && dates.first() > dates.last()) reversed() else this
}
