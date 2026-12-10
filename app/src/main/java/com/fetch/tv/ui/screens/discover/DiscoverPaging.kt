package com.fetch.tv.ui.screens.discover

import com.fetch.tv.domain.model.MetaPreview

/** Below this many filtered results, Discover pages on its own to fill the grid. */
internal const val DISCOVER_MIN_RESULTS = 30

/** Extra rounds one load may run to fill the grid before waiting for the user to scroll. */
internal const val DISCOVER_MAX_FILL_ROUNDS = 3

/** Rounds in a row that add nothing visible before scroll paging pauses. */
internal const val DISCOVER_MAX_UNPRODUCTIVE_ROUNDS = 3

/** Failed pages in a row before a catalog is left out of further paging. */
internal const val DISCOVER_MAX_SOURCE_FAILURES = 2

/** Results older than this are fetched again when Discover is entered (#845). */
internal const val DISCOVER_STALE_AFTER_MS = 30 * 60 * 1000L

/** One catalog Discover pages through, and where its next page starts. */
internal data class DiscoverSourceCursor(
    val catalog: DiscoverCatalog,
    val nextSkip: Int = 0,
    val hasMore: Boolean = true,
    val failures: Int = 0
)

/** The paging state and grid a keep-grid refresh replaced, so a failed refetch can put them back (#845). */
internal class DiscoverSnapshot(
    val paging: DiscoverPaging,
    val state: DiscoverUiState
)

/**
 * Everything Discover's paging keeps between rounds, in one immutable value. The view model holds
 * one of these and replaces it through a single update function.
 */
internal data class DiscoverPaging(
    /** The catalogs merged into the current results, in catalog order. */
    val cursors: List<DiscoverSourceCursor> = emptyList(),
    /** Every title loaded so far, merged across catalogs, before Hide watched. */
    val merged: List<MetaPreview> = emptyList(),
    /** Paging rounds in a row that added nothing the grid shows. */
    val unproductiveRounds: Int = 0,
    /** Set once a catalog list has been built, so a later addon change rebuilds it (#845). */
    val catalogsLoaded: Boolean = false,
    /** The grid a keep-grid refresh in flight would put back if it fails (#845). */
    val refreshSnapshot: DiscoverSnapshot? = null,
    /** When the current results were first loaded, for the refetch on entry (#845). */
    val loadedAtMs: Long? = null
) {
    /** Whether any catalog can still page. */
    fun canFetch(): Boolean = cursors.any { it.hasMore }
}
