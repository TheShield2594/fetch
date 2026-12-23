package com.fetch.tv.ui.screens.search

import com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS
import androidx.compose.runtime.Immutable
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.search.MergedSearchResults
import com.fetch.tv.domain.search.SearchTypeFilter

internal const val MIN_SEARCH_QUERY_LENGTH = 2

internal fun submittedSearchQuery(rawQuery: String): String =
    rawQuery.trim().takeIf { it.length >= MIN_SEARCH_QUERY_LENGTH }.orEmpty()

@Immutable
data class SearchUiState(
    val query: String = "",
    val submittedQuery: String = "",
    /** Type with the system keyboard rather than the on-screen grid beside the results (#484). */
    val useSystemKeyboard: Boolean = false,
    /** [useSystemKeyboard] has been read from the profile, so entry focus can be placed. */
    val keyboardPreferenceLoaded: Boolean = false,
    val isSearching: Boolean = false,
    val error: String? = null,
    val catalogRows: List<CatalogRow> = emptyList(),
    val installedAddons: List<Addon> = emptyList(),
    val posterLabelsEnabled: Boolean = true,
    val catalogAddonNameEnabled: Boolean = true,
    val catalogTypeSuffixEnabled: Boolean = true,
    val posterCardWidthDp: Int = 126,
    val posterCardCornerRadiusDp: Int = THEME_CARD_CORNER_RADIUS,
    val recentSearches: List<String> = emptyList(),
    val suggestions: List<String> = emptyList(),
    /** People matching the query on TMDB (when TMDB is on), each opening the cast screen. */
    val peopleResults: List<com.fetch.tv.core.tmdb.PersonSearchResult> = emptyList(),
    /** Which titles the merged results show; see [SearchTypeFilter]. */
    val typeFilter: SearchTypeFilter = SearchTypeFilter.ALL,
    /**
     * [catalogRows] merged across addons: one ranked row per type and a top result (roadmap D3).
     * Built by the view model from the profile-filtered rows; the screen shows these.
     */
    val mergedResults: MergedSearchResults = MergedSearchResults(),
    /** Whether the library has anything in it, so "In my library" is worth offering. */
    val hasLibraryItems: Boolean = false
)
