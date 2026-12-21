package com.fetch.tv.ui.screens.home

import com.fetch.tv.core.tracking.LOCAL_LIBRARY_LIST_KEY
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.MetaPreview
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/*
 * Home's personal rows (#815): Watchlist and New episodes, which take a place in the row order
 * like any catalog, and Top 10, a ranked look for a catalog the profile marks as a chart.
 */

/** The most watchlist titles the Watchlist row shows. */
internal const val HOME_WATCHLIST_MAX_ITEMS = 40

/** How far back an episode's air date may be for New episodes. */
internal const val NEW_EPISODES_WINDOW_MS = 7L * 24L * 60L * 60L * 1000L

/** A chart row shows this many titles, each with its place beside it. */
internal const val TOP_TEN_SIZE = 10

internal val MODERN_WATCHLIST_ROW_KEY: String = HomeBuiltInRow.WATCHLIST.key
internal val MODERN_NEW_EPISODES_ROW_KEY: String = HomeBuiltInRow.NEW_EPISODES.key
internal val MODERN_LIVE_NOW_ROW_KEY: String = HomeBuiltInRow.LIVE_NOW.key

/**
 * The titles on the watchlist, in the same sense as [watchlistMovies]: with a tracking service
 * its watchlist tab, and in the local library every saved title. Most recently added first.
 */
internal fun watchlistEntries(
    entries: List<LibraryEntry>,
    tabs: List<LibraryListTab>,
    mode: LibrarySourceMode,
    max: Int = HOME_WATCHLIST_MAX_ITEMS
): List<LibraryEntry> {
    val onWatchlist = if (mode == LibrarySourceMode.LOCAL) {
        // The saved titles, not those only on one of the profile's own lists.
        entries.filter { it.listKeys.isEmpty() || LOCAL_LIBRARY_LIST_KEY in it.listKeys }
    } else {
        val watchlistKeys = tabs.filter { it.type == LibraryListTab.Type.WATCHLIST }.map { it.key }.toSet()
        entries.filter { entry -> entry.listKeys.any { it in watchlistKeys } }
    }
    return onWatchlist
        .distinctBy { it.type.lowercase() to it.id }
        .sortedByDescending { it.listedAt }
        .take(max)
}

/**
 * The Watchlist row's titles: [watchlist] (newest first, uncapped) through the profile's limits
 * ([allowed]) and the personal-row rule ([personalRowItems]), then the first [max]. Capping last
 * means a title the profile may not see never takes the place of an older one it may.
 */
internal fun homeWatchlistRowEntries(
    watchlist: List<LibraryEntry>,
    allowed: (List<LibraryEntry>) -> List<LibraryEntry>,
    kidsHome: Boolean,
    approvedTitlesOnly: Boolean,
    isApproved: (LibraryEntry) -> Boolean,
    max: Int = HOME_WATCHLIST_MAX_ITEMS
): List<LibraryEntry> = personalRowItems(allowed(watchlist), kidsHome, approvedTitlesOnly, isApproved).take(max)

/**
 * New episodes: the next unwatched episode of each followed show, when it aired within
 * [windowMs] of [nowMs]. Newest first, one card per show. Continue Watching's next-up items are
 * the shows the profile follows and the first episode of each it hasn't watched, so this reads
 * them rather than asking the addons again. A shuffled show has no single next episode, and an
 * episode not out yet or without a known air time is left out.
 */
internal fun newEpisodeItems(
    items: List<ContinueWatchingItem>,
    nowMs: Long,
    windowMs: Long = NEW_EPISODES_WINDOW_MS
): List<ContinueWatchingItem.NextUp> = items.asSequence()
    .filterIsInstance<ContinueWatchingItem.NextUp>()
    .filter { !it.shufflePlayback && it.info.hasAired }
    .filter { item ->
        val aired = item.info.releaseTimestamp ?: return@filter false
        aired <= nowMs && nowMs - aired <= windowMs
    }
    .sortedByDescending { it.info.releaseTimestamp }
    .distinctBy { it.info.contentId }
    .toList()

/** When a new episode aired, as its card says it. */
internal sealed class AirDay {
    data object Today : AirDay()
    data object Yesterday : AirDay()
    data class Weekday(val day: DayOfWeek) : AirDay()
}

internal fun newEpisodeAirDay(releaseMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): AirDay {
    val aired = Instant.ofEpochMilli(releaseMs).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return when (ChronoUnit.DAYS.between(aired, today)) {
        0L -> AirDay.Today
        1L -> AirDay.Yesterday
        else -> AirDay.Weekday(aired.dayOfWeek)
    }
}

/**
 * Whether a personal row (Watchlist, New episodes, a Top 10 treatment) may show: a kids Home has
 * none, except in "Approved titles only" mode, where the titles in them have passed the parent's
 * list.
 */
internal fun personalRowsAllowed(kidsHome: Boolean, approvedTitlesOnly: Boolean): Boolean =
    !kidsHome || approvedTitlesOnly

/**
 * [items] as a personal row may show them on this Home: all of them on a grown-up Home (the
 * profile's limits are applied before), none on a kids Home, and only the approved ones on a
 * kids Home in "Approved titles only" mode.
 */
internal fun <T> personalRowItems(
    items: List<T>,
    kidsHome: Boolean,
    approvedTitlesOnly: Boolean,
    isApproved: (T) -> Boolean
): List<T> = when {
    !kidsHome -> items
    !approvedTitlesOnly -> emptyList()
    else -> items.filter(isApproved)
}

/** The first [TOP_TEN_SIZE] of [items], in the catalog's own order: Fetch has nothing to rank by. */
internal fun <T> topTen(items: List<T>): List<T> = items.take(TOP_TEN_SIZE)

/** Whether the catalog row under [orderKey] gets the Top 10 treatment on this Home. */
internal fun isChartRow(
    orderKey: String,
    chartKeys: Set<String>,
    kidsHome: Boolean,
    approvedTitlesOnly: Boolean
): Boolean = orderKey in chartKeys && personalRowsAllowed(kidsHome, approvedTitlesOnly)

private fun ContinueWatchingItem.titleIdAndType(): Pair<String, String> = when (this) {
    is ContinueWatchingItem.InProgress -> progress.contentId to progress.contentType
    is ContinueWatchingItem.NextUp -> info.contentId to info.contentType
}

/**
 * The key a TMDB-numbered title is excluded by: TMDB numbers movies and shows separately, so the
 * media type is part of it and a movie never matches a show with the same number.
 */
internal fun tmdbExclusionKey(tmdbId: String, type: String?): String {
    val media = when (type?.trim()?.lowercase()) {
        "series", "tv", "show" -> "series"
        else -> "movie"
    }
    return "tmdb:$media:${tmdbId.removePrefix("tmdb:")}"
}

/**
 * Every id the titles in Continue Watching may go by in a recommendation row: their own ids, and
 * the TMDB id ([tmdbIdFor], which may look it up) as Because you watched names its titles. TMDB
 * ids are kept with their media type ([tmdbExclusionKey]); other ids (IMDb, addon ids) as they are.
 */
internal suspend fun continueWatchingTitleIds(
    items: List<ContinueWatchingItem>,
    tmdbIdFor: suspend (id: String, type: String) -> String?
): Set<String> {
    val ids = LinkedHashSet<String>()
    items.map { it.titleIdAndType() }.distinct().forEach { (id, type) ->
        ids += if (id.startsWith("tmdb:")) tmdbExclusionKey(id, type) else id
        tmdbIdFor(id, type)?.takeIf { it.isNotBlank() }?.let { ids += tmdbExclusionKey(it, type) }
    }
    return ids
}

private fun MetaPreview.isExcludedBy(excludedIds: Set<String>): Boolean {
    val ownIdMatches = if (id.startsWith("tmdb:")) {
        tmdbExclusionKey(id, rawType.ifBlank { type.toApiString() }) in excludedIds
    } else {
        id in excludedIds
    }
    return ownIdMatches || imdbId?.let { it in excludedIds } == true
}

/**
 * [rows] without the titles in [excludedIds] (by id, a TMDB id only with the same media type, or
 * IMDb id), dropping a row left empty.
 */
internal fun withoutTitles(rows: List<CatalogRow>, excludedIds: Set<String>): List<CatalogRow> {
    if (excludedIds.isEmpty()) return rows
    return rows.mapNotNull { row ->
        val kept = row.items.filterNot { item -> item.isExcludedBy(excludedIds) }
        when {
            kept.isEmpty() -> null
            kept.size == row.items.size -> row
            else -> row.copy(items = kept)
        }
    }
}
