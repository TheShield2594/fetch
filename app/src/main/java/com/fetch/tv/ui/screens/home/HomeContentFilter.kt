package com.fetch.tv.ui.screens.home

import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.HomeBuiltInRow

/** Home's filter above the rows: All · Movies · Shows, plus Anime with anime catalogs (#814). */
enum class HomeContentFilter {
    ALL,
    MOVIES,
    SHOWS,
    ANIME;

    /** Whether a row or title of this addon type stays on Home under this filter. */
    fun matchesType(apiType: String?): Boolean {
        val type = apiType?.trim()?.lowercase()
        return when (this) {
            ALL -> true
            MOVIES -> type == "movie"
            SHOWS -> type == "series"
            ANIME -> type == "anime"
        }
    }

    companion object {
        /** The stored name, or All for none or one this version doesn't know. */
        fun fromStored(name: String?): HomeContentFilter =
            entries.firstOrNull { it.name == name } ?: ALL
    }
}

/**
 * The filters worth offering: All, and each of the others that would leave something on Home.
 * Empty when at most one kind of content is there, as a filter would then change nothing, and
 * on a Simple Home.
 */
internal fun availableHomeContentFilters(input: ModernHomePresentationInput): List<HomeContentFilter> {
    // A Simple Home is two rows; a filter would only be one more thing to understand.
    if (input.simpleHome) return emptyList()
    val types = buildSet {
        input.catalogRows.filter { it.items.isNotEmpty() }.forEach { add(it.apiType) }
        input.homeRows.forEach { row ->
            when (row) {
                is HomeRow.Catalog -> add(row.row.apiType)
                is HomeRow.PlaceholderCatalog -> add(row.apiType)
                is HomeRow.CollectionRow -> Unit
                is HomeRow.BuiltIn -> when (row.kind) {
                    HomeBuiltInRow.WATCHLIST -> input.watchlistEntries.forEach { add(it.type) }
                    HomeBuiltInRow.NEW_EPISODES -> input.newEpisodeItems.forEach { add(it.contentType()) }
                }
            }
        }
        input.continueWatchingItems.forEach { add(it.contentType()) }
        input.upcomingItems.forEach { add(it.contentType()) }
        // Ready tonight's watchlist cards are movies, and count only when the row would show under
        // Movies; recommendation rows show on all but a kids Home.
        val readyMovies = input.readyWatchlistMovies.size +
            input.readyTonightItems.count { HomeContentFilter.MOVIES.matchesType(it.contentType()) }
        if (input.readyWatchlistMovies.isNotEmpty() && readyMovies >= READY_TONIGHT_MIN_ITEMS) add("movie")
        if (!input.kidsHome) input.becauseYouWatchedRows.filter { it.items.isNotEmpty() }.forEach { add(it.apiType) }
    }
    val offered = HomeContentFilter.entries
        .filter { it != HomeContentFilter.ALL }
        .filter { filter -> types.any(filter::matchesType) }
    return if (offered.size < 2) emptyList() else listOf(HomeContentFilter.ALL) + offered
}

/**
 * The input with only what [filter] keeps: catalog rows of its type, and Continue Watching,
 * Upcoming and Ready tonight titles of its type. Collection and YouTube rows show only under All.
 */
internal fun ModernHomePresentationInput.filteredBy(filter: HomeContentFilter): ModernHomePresentationInput {
    if (filter == HomeContentFilter.ALL) return this
    fun CatalogRow.kept() = filter.matchesType(apiType)
    return copy(
        homeRows = homeRows.filter { row ->
            when (row) {
                is HomeRow.Catalog -> row.row.kept()
                is HomeRow.PlaceholderCatalog -> filter.matchesType(row.apiType)
                is HomeRow.CollectionRow -> false
                // Kept: their titles are filtered below, and an emptied one is left out.
                is HomeRow.BuiltIn -> true
            }
        },
        watchlistEntries = watchlistEntries.filter { filter.matchesType(it.type) },
        newEpisodeItems = newEpisodeItems.filter { filter.matchesType(it.contentType()) },
        catalogRows = catalogRows.filter { it.kept() },
        becauseYouWatchedRows = becauseYouWatchedRows.filter { it.kept() },
        continueWatchingItems = continueWatchingItems.filter { filter.matchesType(it.contentType()) },
        upcomingItems = upcomingItems.filter { filter.matchesType(it.contentType()) },
        readyTonightItems = readyTonightItems.filter { filter.matchesType(it.contentType()) },
        readyWatchlistMovies = if (filter == HomeContentFilter.MOVIES) readyWatchlistMovies else emptyList(),
        youTubeVideos = emptyList()
    )
}
