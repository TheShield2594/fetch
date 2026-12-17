package com.fetch.tv.kit

import com.fetch.tv.data.tmdb.DiscoverSort
import com.fetch.tv.data.tmdb.DiscoverYearRange

/** A Year filter choice: [from] to [to], 0 for an open end ("Before 1980" is 0 to 1979). */
class DiscoverYear(val from: Int, val to: Int) {
    internal fun toRange() = DiscoverYearRange(from.takeIf { it > 0 }, to.takeIf { it > 0 })

    override fun equals(other: Any?) = other is DiscoverYear && other.from == from && other.to == to
    override fun hashCode() = from * 31 + to

    internal companion object {
        fun of(range: DiscoverYearRange) = DiscoverYear(range.from ?: 0, range.to ?: 0)
    }
}

/**
 * What Discover offers for a type: through TMDB ([viaTmdb], with [years], [ratings] and the
 * sorts), or the addons' catalogs (a genre only); and the [genres] either has.
 */
class DiscoverSetup(val viaTmdb: Boolean, val genres: List<String>, val years: List<DiscoverYear>, val ratings: List<Int>)

/**
 * One Discover query: [type], [genre] (null for all), and through TMDB only [year], [minRating]
 * (0 for any) and [sort] (0 catalog order, 1 highest rated, 2 newest, 3 title).
 */
class DiscoverQuery(
    val type: String,
    val genre: String?,
    val year: DiscoverYear?,
    val minRating: Int,
    val sort: Int,
    val hideWatched: Boolean
) {
    internal val sortValue: DiscoverSort get() = DiscoverSort.entries.getOrElse(sort) { DiscoverSort.CATALOG }
}

/** Where the next Discover page starts: TMDB's page, or each addon catalog's skip. Opaque to Swift. */
class DiscoverCursor internal constructor(internal val tmdbPage: Int, internal val sources: List<DiscoverSource>)

internal class DiscoverSource(val addonId: String, val type: String, val catalogId: String, val skip: Int, val hasMore: Boolean)

/** A Discover page: the titles to add (some pages may add none) and the cursor for more, or null at the end. */
class DiscoverPage(val titles: List<MetaSummary>, val next: DiscoverCursor?)
