package com.fetch.tv.kit

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * Home's filter above the rows, as on the Android TV (HomeContentFilter): All · Movies · Shows,
 * plus Anime when anime catalogs are there. The choice is the profile's synced
 * `layout_settings.home_content_filter`, by the Android TV's stored names.
 */
object HomeFilter {
    const val ALL = "ALL"
    const val MOVIES = "MOVIES"
    const val SHOWS = "SHOWS"
    const val ANIME = "ANIME"

    const val FEATURE = "layout_settings"
    const val KEY = "home_content_filter"

    private val all = listOf(ALL, MOVIES, SHOWS, ANIME)

    /** The addon types each filter keeps. */
    private val typeOf = mapOf(MOVIES to "movie", SHOWS to "series", ANIME to "anime")

    /** The stored name, or All for none or one this version doesn't know. */
    fun fromStored(name: String?): String = all.firstOrNull { it == name } ?: ALL

    /** Whether a row or title of this addon type stays on Home under [filter]. */
    fun matches(filter: String, type: String?): Boolean {
        if (filter == ALL) return true
        return type?.trim()?.lowercase() == typeOf[filter]
    }

    /**
     * What of [row] stays under [filter], or null when nothing does. A movie, series or anime
     * catalog stays or goes whole, as on the Android TV; a list of mixed types (Trakt, MDBList,
     * a media server's) keeps the titles of the filter's type.
     */
    fun row(filter: String, row: CatalogRow): CatalogRow? {
        if (filter == ALL) return row
        if (row.catalog.type.wholeRow()) return row.takeIf { matches(filter, row.catalog.type) }
        val items = row.items.filter { matches(filter, it.type) }
        return if (items.isEmpty()) null else CatalogRow(row.catalog, row.title, items)
    }

    /** The types [rows] would offer a filter for: a whole row's own, else its titles'. */
    fun rowTypes(rows: List<CatalogRow>): List<String> = rows.filter { it.items.isNotEmpty() }.flatMap { row ->
        if (row.catalog.type.wholeRow()) listOf(row.catalog.type) else row.items.map { it.type }
    }.distinct()

    /**
     * The filters worth offering for Home's [types]: All and each other filter that would leave
     * something. Empty when at most one would, as a filter would then change nothing.
     */
    fun available(types: List<String>): List<String> {
        val offered = all.filter { it != ALL && types.any { type -> matches(it, type) } }
        return if (offered.size < 2) emptyList() else listOf(ALL) + offered
    }

    /** [settings]' stored filter. */
    fun from(settings: JsonObject): String {
        val feature = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        val value = ((feature?.get(KEY) as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull
        return fromStored(value)
    }

    /** [settings] with [filter] stored, All as no value, as the Android TV stores it. */
    fun with(settings: JsonObject, filter: String): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val stored = fromStored(filter).takeIf { it != ALL }
        val edited = JsonObject(
            if (stored == null) feature - KEY
            else feature + (KEY to buildJsonObject { put("type", "string"); put("value", stored) })
        )
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to edited))))
    }

    private fun String.wholeRow() = trim().lowercase() in typeOf.values
}
