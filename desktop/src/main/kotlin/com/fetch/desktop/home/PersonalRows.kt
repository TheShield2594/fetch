package com.fetch.desktop.home

import com.fetch.desktop.AppState
import com.fetch.desktop.ListProvider
import com.fetch.desktop.LibraryList
import com.fetch.desktop.data.LibraryEntry
import com.fetch.desktop.tracking.LibrarySourceOption
import com.fetch.desktop.ui.kidsHome
import com.fetch.tv.data.hidden.HiddenTitle
import com.fetch.tv.data.hidden.HiddenTitles
import com.fetch.tv.data.history.NewEpisodes
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.history.WatchHistory
import com.fetch.tv.data.home.HomeChartMemory
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toKotlinLocalDate

// The rows Home builds from the profile's own data, and the titles its suggestions leave out, as
// the TV's HomePersonalRows and TitleVisibility decide them.

/** Titles the Watchlist row shows (the TV's HOME_WATCHLIST_MAX_ITEMS). */
private const val WATCHLIST_ROW_MAX = 40

/** The list of [provider] the Watchlist row shows, by its key. */
internal fun watchlistOf(provider: ListProvider, lists: List<LibraryList>): LibraryList? = when (provider) {
    ListProvider.LOCAL -> lists.firstOrNull { it.key == "local:library" }
    ListProvider.TRAKT -> lists.firstOrNull { it.key == "trakt:watchlist" }
    ListProvider.SIMKL -> lists.firstOrNull { it.key == "simkl:status:plantowatch" }
    ListProvider.MDBLIST -> lists.firstOrNull { it.key == "mdblist:watchlist" }
    // The website names its lists itself; its watchlist comes first.
    ListProvider.FETCH_WEBSITE -> lists.firstOrNull()
}

/** The Library source Settings › Tracking picks, when this profile has it; else Fetch's own. */
fun AppState.libraryProvider(): ListProvider {
    val wanted = when (settings.tracking.library) {
        LibrarySourceOption.LOCAL -> ListProvider.LOCAL
        LibrarySourceOption.TRAKT -> ListProvider.TRAKT
        LibrarySourceOption.SIMKL -> ListProvider.SIMKL
        LibrarySourceOption.MDBLIST -> ListProvider.MDBLIST
        LibrarySourceOption.FETCH_WEBSITE -> ListProvider.FETCH_WEBSITE
    }
    return wanted.takeIf { it in lists.providers } ?: ListProvider.LOCAL
}

/** Home's Watchlist row: the library source's watchlist, most recently added first. */
fun AppState.homeWatchlist(): List<MetaPreview> {
    if (HomeLayout.WATCHLIST in settings.disabledCatalogs) return emptyList()
    val provider = libraryProvider()
    val entries = watchlistOf(provider, lists.lists(provider))?.items.orEmpty()
    return watchlistRow(entries, ::allowed, kidsHome, kidsRules?.approvedTitlesOnly == true)
}

/** Capped last, so a title the profile may not see never takes the place of an older one it may. */
internal fun watchlistRow(entries: List<LibraryEntry>, allowed: (MetaPreview) -> Boolean, kidsHome: Boolean, approvedTitlesOnly: Boolean): List<MetaPreview> =
    HomeChartMemory.personalRowItems(
        entries.distinctBy { it.type.lowercase() to it.id }.sortedByDescending { it.addedAt }.map { it.toPreview() }.filter(allowed),
        kidsHome, approvedTitlesOnly,
        // With "Approved titles only", what the profile may see is what's approved.
        isApproved = { true }
    ).take(WATCHLIST_ROW_MAX)

/** Home's New episodes row: followed shows' next unwatched episode, when it came out in the last week. */
fun AppState.homeNewEpisodes(): List<ProgressEntry> {
    if (HomeLayout.NEW_EPISODES in settings.disabledCatalogs) return emptyList()
    val today = java.time.LocalDate.now().toKotlinLocalDate()
    return newEpisodeEntries(continueWatching, today) {
        settings.layout.randomEpisodeEnabled && homeExtras.shuffleFor(it).enabled
    }.let { HomeChartMemory.personalRowItems(it, kidsHome, kidsRules?.approvedTitlesOnly == true) { true } }
}

internal fun newEpisodeEntries(entries: List<ProgressEntry>, today: LocalDate, shuffles: (contentId: String) -> Boolean): List<ProgressEntry> =
    NewEpisodes.pick(
        entries.map { NewEpisodes.Candidate(it, it.contentId, it.airDate, it.upNext, it.upNext && shuffles(it.contentId), WatchHistory.isUpcoming(it, today)) },
        today
    )

/** Whether the catalog row [tvKey] shows as a Top 10 chart on this Home. */
fun AppState.isChart(tvKey: String): Boolean =
    tvKey in settings.chartCatalogs && HomeChartMemory.personalRowsAllowed(kidsHome, kidsRules?.approvedTitlesOnly == true)

/**
 * The titles suggestions leave out: "Not interested" ones everywhere titles are suggested, and with
 * "Hide watched titles" watched movies and finished shows from Home's rows and See all. Continue
 * Watching, the library and your lists are never filtered.
 */
class TitleVisibility(val state: HiddenTitles.State, progress: ProgressFile) {
    private val byId: Map<String, List<HiddenTitle>> =
        state.titles.flatMap { title -> title.ids.map { it to title } }.groupBy({ it.first }, { it.second })
    private val watchedMovies = if (state.hideWatched) progress.watched.toSet() else emptySet()
    private val watchedShows = if (state.hideWatched) progress.caughtUp.mapTo(HashSet()) { it.contentId } else emptySet()

    /** Whether anything would be left out of Home's rows. */
    val filtersHome: Boolean get() = byId.isNotEmpty() || watchedMovies.isNotEmpty() || watchedShows.isNotEmpty()

    fun isNotInterested(item: MetaPreview): Boolean =
        byId.isNotEmpty() && ids(item).any { id -> byId[id]?.any { it.matches(id, item.apiType) } == true }

    fun isWatched(item: MetaPreview): Boolean = when (item.apiType.lowercase()) {
        "movie" -> ids(item).any { it in watchedMovies }
        "series", "tv", "anime" -> ids(item).any { it in watchedShows }
        else -> false
    }

    /** For Home's catalog rows and See all. */
    fun onHome(item: MetaPreview): Boolean = !isNotInterested(item) && !isWatched(item)

    private fun ids(item: MetaPreview) = listOfNotNull(item.id, item.imdbId?.takeIf { it.isNotBlank() && it != item.id })
}
