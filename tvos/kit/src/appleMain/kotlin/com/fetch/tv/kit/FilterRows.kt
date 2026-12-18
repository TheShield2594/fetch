package com.fetch.tv.kit

import com.fetch.tv.data.mediaserver.client.ServerRowFilters
import com.fetch.tv.data.mediaserver.client.ServerRowSort
import com.fetch.tv.data.mediaserver.client.ServerRowWatched
import com.fetch.tv.domain.filterrows.FilterRow
import com.fetch.tv.domain.filterrows.FilterRows

/**
 * One of the profile's filter rows, for Settings › Filter rows (the Android TV's). Numbers that
 * aren't set are 0, so Swift needn't unwrap them.
 */
class FilterRowSummary(
    val id: String,
    val title: String,
    /** The [FilterRowSourceOption.key] it reads from. */
    val sourceKey: String,
    /** Its source's name; null when that library or catalog is gone. */
    val sourceLabel: String?,
    val genre: String?,
    val yearFrom: Int,
    val yearTo: Int,
    /** "Any", "Unwatched" or "Watched": the shared filter's English label, which Swift keys its menu by. */
    val watched: String,
    val minRating: Double,
    /** "Date added", "Title", "Release date", "Rating" or "Random", the same way. */
    val sort: String,
    val descending: Boolean
)

/**
 * What a filter row can read from: a picked library of one of the profile's servers, or an addon
 * catalog that takes a genre (and needs nothing else), as the Android TV offers them.
 */
class FilterRowSourceOption(
    val key: String,
    val label: String,
    val isServer: Boolean,
    /** An addon catalog's genres; a library's are asked of its server ([FetchKit.filterRowGenres]). */
    val genres: List<String>,
    /** The addon rejects the catalog without a genre, so a row of it must pick one. */
    val genreRequired: Boolean
)

internal fun FilterRow.toSummary(labels: Map<String, String>): FilterRowSummary {
    val key = FilterRows.sourceKey(source)
    return FilterRowSummary(
        id = id,
        title = title,
        sourceKey = key,
        sourceLabel = labels[key],
        genre = filters.genre,
        yearFrom = filters.yearFrom ?: 0,
        yearTo = filters.yearTo ?: 0,
        watched = filters.watched.label,
        minRating = filters.minRating ?: 0.0,
        sort = filters.sort.label,
        descending = filters.descending
    )
}

/** Filters from the editor's values, 0 meaning "any" and labels naming choices, as in [FilterRowSummary]. */
internal fun filterRowFilters(
    genre: String?,
    yearFrom: Int,
    yearTo: Int,
    watched: String,
    minRating: Double,
    sort: String,
    descending: Boolean
) = ServerRowFilters(
    genre = genre,
    yearFrom = yearFrom.takeIf { it > 0 },
    yearTo = yearTo.takeIf { it > 0 },
    watched = ServerRowWatched.entries.firstOrNull { it.label == watched }
        ?: ServerRowWatched.ANY,
    minRating = minRating.takeIf { it > 0.0 },
    sort = ServerRowSort.entries.firstOrNull { it.label == sort }
        ?: ServerRowSort.DATE_ADDED,
    descending = descending
)
