package com.fetch.tv.ui.screens.discover

import com.fetch.tv.domain.model.MetaPreview

/** Below this many filtered results, Discover pages on its own to fill the grid. */
internal const val DISCOVER_MIN_RESULTS = 30

/** Extra rounds one load may run to fill the grid before waiting for the user to scroll. */
internal const val DISCOVER_MAX_FILL_ROUNDS = 3

/** Rounds in a row that add nothing visible before scroll paging pauses. */
internal const val DISCOVER_MAX_UNPRODUCTIVE_ROUNDS = 3

/**
 * Titles one sorted batch covers: a Rating, Newest or Title sort loads this many (or all there
 * are) before sorting once, and Load more adds another batch below.
 */
internal const val DISCOVER_SORT_BATCH_SIZE = 300

/** Most paging rounds one sorted batch may take; the batch is sorted with what came. */
internal const val DISCOVER_SORT_MAX_ROUNDS = 12

/** Failed pages in a row before a catalog is left out of further paging. */
internal const val DISCOVER_MAX_SOURCE_FAILURES = 2

/** Results older than this are fetched again when Discover is entered (#845). */
internal const val DISCOVER_STALE_AFTER_MS = 30 * 60 * 1000L

/** One catalog Discover pages through, and where its next page starts. */
internal data class DiscoverSourceCursor(
    val catalog: DiscoverCatalog,
    val nextSkip: Int = 0,
    val hasMore: Boolean = true,
    val failures: Int = 0,
    /** Whether a page from this catalog has had titles, and whether any of them had a rating (#864). */
    val sawTitles: Boolean = false,
    val sawRating: Boolean = false
) {
    /** Titles have come, none rated: a Rating filter (without "Include unrated") keeps none of them. */
    val sendsNoRatings: Boolean get() = sawTitles && !sawRating

    /**
     * Whether paging this catalog can add anything [filters] keep. Under a Rating filter, a
     * catalog that sends no ratings is left out of paging, so it cannot stall the others (#864).
     */
    fun pageable(filters: DiscoverFilters): Boolean =
        hasMore && !(filters.excludesUnrated && sendsNoRatings)
}

/** The paging state and grid a keep-grid refresh replaced, so a failed refetch can put them back (#845). */
internal class DiscoverSnapshot(
    val paging: DiscoverPaging,
    val state: DiscoverUiState
)

/**
 * Everything Discover's paging keeps between rounds, in one immutable value. The view model holds
 * one of these and replaces it through a single update function; the transitions below are pure.
 */
internal data class DiscoverPaging(
    /** The catalogs merged into the current results, in catalog order. */
    val cursors: List<DiscoverSourceCursor> = emptyList(),
    /** Every title loaded so far, merged across catalogs, before the year, rating and sort filters. */
    val merged: List<MetaPreview> = emptyList(),
    /**
     * Under a Rating, Newest or Title sort (#843): the grid as shown, batch after sorted batch, and
     * how many of [merged] those batches cover. Titles loaded past that wait for the next batch, so
     * new titles are only ever appended below, never sorted in above.
     */
    val sortedShown: List<MetaPreview> = emptyList(),
    val sortedCount: Int = 0,
    /** Where each placed sorted batch ends in [merged], partial batches included (#857). */
    val sortedBatchEnds: List<Int> = emptyList(),
    /** Paging rounds in a row that added nothing the filters keep. */
    val unproductiveRounds: Int = 0,
    /** Set once a catalog list has been built, so a later addon change rebuilds it (#845). */
    val catalogsLoaded: Boolean = false,
    /** The grid a keep-grid refresh in flight would put back if it fails (#845). */
    val refreshSnapshot: DiscoverSnapshot? = null,
    /** When the current results were first loaded, for the refetch on entry (#845). */
    val loadedAtMs: Long? = null
) {
    /** Whether any catalog can still page for [filters]. */
    fun canFetch(filters: DiscoverFilters): Boolean = cursors.any { it.pageable(filters) }

    /** Titles loaded but not yet placed in a sorted batch. */
    val bufferedCount: Int get() = (merged.size - sortedCount).coerceAtLeast(0)

    /** Whether more can come: a catalog has more pages, or (sorted) loaded titles wait for a batch. */
    fun hasMoreTitles(filters: DiscoverFilters): Boolean =
        canFetch(filters) || (filters.sorted && bufferedCount > 0)

    fun withoutSortedBatches(): DiscoverPaging =
        copy(sortedShown = emptyList(), sortedCount = 0, sortedBatchEnds = emptyList())

    /**
     * Sorts the next batch of loaded titles, at most [DISCOVER_SORT_BATCH_SIZE], and appends it
     * below the last. A round can load more than that (several catalogs with large pages); the
     * rest waits for the next batch.
     */
    fun withNextSortedBatch(filters: DiscoverFilters, isWatched: (MetaPreview) -> Boolean): DiscoverPaging {
        val start = sortedCount.coerceAtMost(merged.size)
        val end = minOf(merged.size, start + DISCOVER_SORT_BATCH_SIZE)
        return copy(
            sortedShown = appendDiscoverSortedBatch(
                shown = sortedShown,
                batch = merged.subList(start, end),
                filters = filters,
                isWatched = isWatched
            ),
            sortedBatchEnds = if (end > start) sortedBatchEnds + end else sortedBatchEnds,
            sortedCount = end
        )
    }

    /**
     * Rebuilds the sorted batches exactly as they were placed, partial ones included, so a title
     * from a later batch can never move ahead of one already shown (#857).
     */
    fun withSortedBatchesReplayed(filters: DiscoverFilters, isWatched: (MetaPreview) -> Boolean): DiscoverPaging {
        var shown = emptyList<MetaPreview>()
        val ends = ArrayList<Int>(sortedBatchEnds.size)
        var start = 0
        for (recordedEnd in sortedBatchEnds) {
            val end = recordedEnd.coerceIn(start, merged.size)
            shown = appendDiscoverSortedBatch(
                shown = shown,
                batch = merged.subList(start, end),
                filters = filters,
                isWatched = isWatched
            )
            ends += end
            start = end
        }
        return copy(sortedShown = shown, sortedCount = start, sortedBatchEnds = ends)
    }
}
