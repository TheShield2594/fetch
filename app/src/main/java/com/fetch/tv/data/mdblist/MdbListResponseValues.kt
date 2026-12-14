package com.fetch.tv.data.mdblist

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

internal fun mdbListResponseElement(body: String): JsonElement =
    runCatching { Json.parseToJsonElement(body) }.getOrElse { throw MdbListDecodingException() }

internal fun JsonElement.objectValue(): JsonObject = this as? JsonObject ?: throw MdbListDecodingException()
internal fun JsonObject.objectValue(name: String): JsonObject? = when (val value = get(name)) {
    null, JsonNull -> null
    else -> value.objectValue()
}

internal fun JsonObject.arrayValue(name: String): JsonArray = when (val value = get(name)) {
    null, JsonNull -> JsonArray(emptyList())
    is JsonArray -> value
    else -> throw MdbListDecodingException()
}

// The value readers (text, number, integer, flag), timestamps, image URLs and pagination are
// shared with the desktop app, in :shared's MdbListValues.kt (#1446).

internal fun mdbListTimestamp(value: String): Long = mdbListTimestampMillis(value) ?: throw MdbListDecodingException()

internal fun JsonObject.timestamp(vararg names: String): String? = text(*names)?.also(::mdbListTimestamp)

internal fun decodeMdbListIds(value: JsonObject): MdbListIds {
    val ids = value.objectValue("ids") ?: value
    return MdbListIds(
        imdb = ids.text("imdb", "imdbid")?.takeIf { it.matches(Regex("tt[0-9]+")) },
        tmdb = ids.number("tmdb", "tmdbid")?.takeIf { it > 0L },
        tvdb = ids.number("tvdb", "tvdbid")?.takeIf { it > 0L },
        trakt = ids.number("trakt", "traktid")?.takeIf { it > 0L },
        mdblist = ids.text("mdblist")
    ).also { it.key }
}

internal fun decodeMdbListMedia(value: JsonObject): MdbListMedia = MdbListMedia(
    ids = decodeMdbListIds(value),
    title = value.text("title", "name"),
    year = value.integer("year"),
    poster = mdbListImageUrl(value.text("poster"), "w500"),
    backdrop = mdbListImageUrl(value.text("backdrop", "background"), "w1280"),
    runtimeMinutes = value.number("runtime")?.takeIf { it in 1..Int.MAX_VALUE }?.toInt()
)

internal fun <T> mdbListPage(value: JsonObject, items: List<T>): MdbListPage<T> {
    value.objectValue("pagination") // A pagination that isn't an object fails the answer.
    val pagination = MdbListPagination.of(value)
    val nextOffset = if (pagination.hasMore && pagination.cursor == null) {
        pagination.nextOffset ?: throw MdbListDecodingException()
    } else null
    return MdbListPage(items, pagination.cursor, nextOffset, value.timestamp("server_time"))
}
