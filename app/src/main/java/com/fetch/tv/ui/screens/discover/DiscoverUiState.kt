package com.fetch.tv.ui.screens.discover

import androidx.compose.runtime.Immutable
import com.fetch.tv.core.hidden.TitleVisibility
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS

@Immutable
data class DiscoverUiState(
    val initialized: Boolean = false,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val catalogs: List<DiscoverCatalog> = emptyList(),
    val selectedType: String = "movie",
    val selectedGenre: String? = null,
    /**
     * Year, rating and sort, sent to TMDB for a type browsed through it (and always at their
     * defaults otherwise), and Hide watched, applied to the loaded titles on the device.
     */
    val filters: DiscoverFilters = DISCOVER_DEFAULT_FILTERS,
    /** How many catalogs the current results are merged from. */
    val sourceCount: Int = 0,
    /** Merged results across every catalog of the selected type, Hide watched applied. */
    val results: List<MetaPreview> = emptyList(),
    /** At least one catalog can still page further. */
    val hasMore: Boolean = true,
    /** Every catalog failed on the first page; shown with a Retry instead of "No content". */
    val error: String? = null,
    /**
     * Scroll paging has stopped asking on its own: the last page failed everywhere, or several
     * pages in a row added nothing that passes the filters. A Load more cell resumes it, so an
     * offline grid or a narrow filter doesn't page through every catalog in a tight loop.
     */
    val pagingPaused: Boolean = false,
    /**
     * The Trending shelf over the grid (#858): the first page of the selected type's popular or
     * trending catalog, null while there is none for the type. Its title is the catalog's name.
     */
    val trending: CatalogRow? = null,
    val posterLabelsEnabled: Boolean = true,
    val posterCardWidthDp: Int = 126,
    val posterCardCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS
)

@Immutable
data class DiscoverCatalog(
    val addonId: String,
    val addonName: String,
    val addonBaseUrl: String,
    val catalogId: String,
    val catalogName: String,
    val type: String,
    val genres: List<String>,
    val supportsSkip: Boolean,
    val skipStep: Int,
    /** The catalog can't be browsed without a genre, so Discover only asks it for a genre it lists. */
    val genreRequired: Boolean = false,
    /** Genre sent when [genreRequired] and none is chosen: the manifest default, else the first option. */
    val defaultGenre: String? = null,
    /** Values for any other required extras, sent with every request. */
    val requiredExtraArgs: Map<String, String> = emptyMap(),
    /** Set on Discover's TMDB catalog for a type (DiscoverTmdb.kt), which takes year, rating and sort too. */
    val tmdb: DiscoverTmdbConfig? = null
)

/** Applies the active profile's certification limit to the grid and the Trending shelf. */
internal fun DiscoverUiState.filteredForProfile(parentalControls: ParentalControls): DiscoverUiState {
    if (!parentalControls.filtersContent()) return this
    return copy(
        results = results.filter(parentalControls::isAllowed),
        trending = trending?.let { row -> row.copy(items = row.items.filter(parentalControls::isAllowed)) }
    )
}

/** Leaves the profile's "Not interested" titles (#650) out of the grid and the Trending shelf. */
internal fun DiscoverUiState.withoutNotInterested(visibility: TitleVisibility): DiscoverUiState {
    if (visibility.hiddenTitles.isEmpty()) return this
    val visible = visibility.filterSuggestions(results)
    val trendingRow = trending?.let { row ->
        val items = visibility.filterSuggestions(row.items)
        if (items === row.items) row else row.copy(items = items)
    }
    if (visible === results && trendingRow === trending) return this
    return copy(results = visible, trending = trendingRow)
}
