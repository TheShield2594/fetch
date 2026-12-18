package com.fetch.desktop

import com.fetch.desktop.data.JsonFile
import com.fetch.tv.domain.filterrows.FilterRow
import com.fetch.tv.domain.filterrows.FilterRowsFile
import java.io.File

/** The TV's `WatchedFilter` for filter rows (shared with the media-server clients, which apply it). */
typealias RowWatched = com.fetch.tv.data.mediaserver.client.ServerRowWatched

/** The TV's `FilterRowSort`. */
typealias RowSort = com.fetch.tv.data.mediaserver.client.ServerRowSort

typealias FilterRowFilters = com.fetch.tv.data.mediaserver.client.ServerRowFilters

/** A profile's filter rows, kept on this computer only, as the TV keeps them on each TV. */
fun filterRowsFile(dir: File) = JsonFile(File(dir, "filter-rows.json"), FilterRowsFile.serializer()) { FilterRowsFile() }

/** The Home row key of an addon filter row, apart from its source catalog's. */
fun filterRowKey(row: FilterRow) = "filter|${row.id}"
