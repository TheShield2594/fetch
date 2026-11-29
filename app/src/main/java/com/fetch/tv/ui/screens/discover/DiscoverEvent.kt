package com.fetch.tv.ui.screens.discover

sealed interface DiscoverEvent {
    data class SelectType(val type: String) : DiscoverEvent
    data class SelectGenre(val genre: String?) : DiscoverEvent
    data class SelectYearRange(val range: DiscoverYearRange?) : DiscoverEvent
    data class SelectMinRating(val minRating: Int?) : DiscoverEvent
    data class SelectSort(val sort: DiscoverSort) : DiscoverEvent
    /** Hide watched and Include unrated toggles (#857). */
    data object ToggleHideWatched : DiscoverEvent
    data object ToggleIncludeUnrated : DiscoverEvent
    /** The Reset chip: genre, year, rating, sort and both toggles back to their defaults (#857). */
    data object ResetFilters : DiscoverEvent
    /** Loads the next page from every catalog that has more. */
    data object LoadNextResults : DiscoverEvent
    /** Reloads from the first page of every catalog after an error, or reads the addons again. */
    data object Retry : DiscoverEvent
}
