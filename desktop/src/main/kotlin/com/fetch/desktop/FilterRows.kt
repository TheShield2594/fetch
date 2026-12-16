package com.fetch.desktop

import com.fetch.desktop.data.JsonFile
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/**
 * A Home row built from filters over one source, as the TV's `FilterRow`: a media server
 * library (genre, years, watched, rating and sort, applied by the server), or an addon catalog
 * that takes a `genre` (only the genre applies; addons take no other filter).
 */
@Serializable
data class FilterRow(
    val id: String,
    val title: String,
    val source: FilterRowSource,
    val filters: FilterRowFilters = FilterRowFilters()
)

@Serializable
sealed interface FilterRowSource {
    @Serializable
    @SerialName("server")
    data class ServerLibrary(val accountId: String, val libraryId: String) : FilterRowSource

    /** [addonId] is the manifest id, as on TV; [type] and [catalogId] the catalog's. */
    @Serializable
    @SerialName("addon")
    data class AddonCatalog(val addonId: String, @SerialName("catalogType") val type: String, val catalogId: String) : FilterRowSource
}

/** The TV's `WatchedFilter` for filter rows (shared with the media-server clients, which apply it). */
typealias RowWatched = com.fetch.tv.data.mediaserver.client.ServerRowWatched

/** The TV's `FilterRowSort`. */
typealias RowSort = com.fetch.tv.data.mediaserver.client.ServerRowSort

typealias FilterRowFilters = com.fetch.tv.data.mediaserver.client.ServerRowFilters

@Serializable
data class FilterRowsFile(val rows: List<FilterRow> = emptyList())

/** A profile's filter rows, kept on this computer only, as the TV keeps them on each TV. */
fun filterRowsFile(dir: File) = JsonFile(File(dir, "filter-rows.json"), FilterRowsFile.serializer()) { FilterRowsFile() }

/** The Home row key of an addon filter row, apart from its source catalog's. */
fun filterRowKey(row: FilterRow) = "filter|${row.id}"
