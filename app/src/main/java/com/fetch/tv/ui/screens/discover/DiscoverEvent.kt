package com.fetch.tv.ui.screens.discover

sealed interface DiscoverEvent {
    data class SelectType(val type: String) : DiscoverEvent
    data class SelectGenre(val genre: String?) : DiscoverEvent
    data class SelectYearRange(val range: DiscoverYearRange?) : DiscoverEvent
    data class SelectMinRating(val minRating: Int?) : DiscoverEvent
    data class SelectSort(val sort: DiscoverSort) : DiscoverEvent
    /** The Hide watched toggle (#857). */
    data object ToggleHideWatched : DiscoverEvent
    /** The Reset chip: genre, year, rating, sort and Hide watched back to their defaults (#857). */
    data object ResetFilters : DiscoverEvent
    /**
     * An empty filtered grid's "Clear filters" (#849): the genre and every filter off, Hide watched
     * included, since with it on by default Reset alone could leave the grid as empty as it was.
     */
    data object ClearFilters : DiscoverEvent
    /** Loads the next page from every catalog that has more. */
    data object LoadNextResults : DiscoverEvent
    /** Reloads from the first page of every catalog after an error, or reads the addons again. */
    data object Retry : DiscoverEvent
}
