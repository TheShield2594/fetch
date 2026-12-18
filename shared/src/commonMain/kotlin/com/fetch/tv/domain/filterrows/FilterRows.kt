package com.fetch.tv.domain.filterrows

import com.fetch.tv.data.mediaserver.client.ServerRowFilters
import com.fetch.tv.data.mediaserver.client.ServerRowSort
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A Home row built from filters over one source, as the Android TV's `FilterRow`: a media server
 * library (genre, years, watched, rating and sort, applied by the server), or an addon catalog
 * that takes a `genre` (only the genre applies; addons take no other filter). Kept on each
 * device, for each profile, as the Android TV keeps them: they point at this device's servers
 * and addons, so they aren't synced.
 */
@Serializable
data class FilterRow(
    val id: String,
    val title: String,
    val source: FilterRowSource,
    val filters: ServerRowFilters = ServerRowFilters()
)

@Serializable
sealed interface FilterRowSource {
    @Serializable
    @SerialName("server")
    data class ServerLibrary(val accountId: String, val libraryId: String) : FilterRowSource

    /** [addonId] is the manifest id, as on the Android TV; [type] and [catalogId] the catalog's. */
    @Serializable
    @SerialName("addon")
    data class AddonCatalog(val addonId: String, @SerialName("catalogType") val type: String, val catalogId: String) : FilterRowSource
}

/** A profile's filter rows, as they are written to its file. */
@Serializable
data class FilterRowsFile(val rows: List<FilterRow> = emptyList())

object FilterRows {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** One key for each source, for pickers and for matching a row to its source. */
    fun sourceKey(source: FilterRowSource): String = when (source) {
        is FilterRowSource.ServerLibrary -> "server|${source.accountId}|${source.libraryId}"
        is FilterRowSource.AddonCatalog -> "addon|${source.addonId}|${source.type}|${source.catalogId}"
    }

    /** The rows in [text]; none when it is missing or can't be read. */
    fun decode(text: String?): List<FilterRow> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(FilterRowsFile.serializer(), text).rows
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encode(rows: List<FilterRow>): String = json.encodeToString(FilterRowsFile.serializer(), FilterRowsFile(rows))

    /** [rows] with [row] in place of the one with its id, or added at the end. */
    fun saved(rows: List<FilterRow>, row: FilterRow): List<FilterRow> =
        if (rows.any { it.id == row.id }) rows.map { if (it.id == row.id) row else it } else rows + row

    /**
     * [row]'s filters as kept: an addon catalog takes only a genre, so the rest go back to their
     * defaults; for a library, years the wrong way round are swapped.
     */
    fun normalized(row: FilterRow): FilterRow {
        val filters = row.filters
        val kept = when (row.source) {
            is FilterRowSource.AddonCatalog -> ServerRowFilters(genre = filters.genre)
            is FilterRowSource.ServerLibrary -> {
                val from = filters.yearFrom
                val to = filters.yearTo
                if (from != null && to != null && from > to) filters.copy(yearFrom = to, yearTo = from) else filters
            }
        }
        return row.copy(title = row.title.trim(), filters = kept.copy(genre = kept.genre?.trim()?.takeIf { it.isNotEmpty() }))
    }

    /**
     * Whether [row] is one page only: a server reshuffles a random sort on every request, so
     * later pages would repeat and skip titles, as the Android TV says.
     */
    fun isOnePage(row: FilterRow): Boolean =
        row.source is FilterRowSource.ServerLibrary && row.filters.sort == ServerRowSort.RANDOM

    /**
     * [rows] with each of [extras] (a filter row's loaded row, by its source) right after the row
     * of its source, in the order given, as the Android TV shows a filter row among its source's
     * catalogs. One whose source has no row here (hidden, or empty) goes at the end.
     */
    fun <T> placed(rows: List<T>, extras: List<Pair<FilterRowSource, T>>, sourceOf: (T) -> FilterRowSource?): List<T> {
        if (extras.isEmpty()) return rows
        val left = extras.toMutableList()
        val out = ArrayList<T>(rows.size + extras.size)
        for (row in rows) {
            out += row
            val source = sourceOf(row) ?: continue
            val mine = left.filter { it.first == source }
            if (mine.isEmpty()) continue
            out += mine.map { it.second }
            left.removeAll { it.first == source }
        }
        out += left.map { it.second }
        return out
    }
}
