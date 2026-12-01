package com.fetch.tv.ui.screens.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.ui.screens.search.isLibraryItem
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.onFocusChanged
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.ui.components.BrowseDefaults
import kotlinx.coroutines.launch
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.ui.components.CatalogRowSection
import com.fetch.tv.ui.components.FetchChip
import com.fetch.tv.ui.components.PosterCardStyle
import com.fetch.tv.ui.components.focusSafeHorizontalScroll
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.localizedGenreLabel
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Discover's shelves (#858): rows over the grid that suggest where to start while no genre or
 * filter is set. Each title row uses the catalog row component Search and Home's catalogs use.
 */
@Immutable
internal data class DiscoverShelf(
    val id: String,
    val row: CatalogRow,
    /** The genre tiles shelf: chips, not cards. */
    val genres: List<String> = emptyList(),
    /** What the shelf's See all sets on the grid; null when it has no filter to stand for. */
    val seeAllYearRange: DiscoverYearRange? = null
)

internal const val DISCOVER_SHELF_TRENDING = "trending"
internal const val DISCOVER_SHELF_GENRES = "genres"
internal const val DISCOVER_SHELF_LIBRARY = "library"
internal const val DISCOVER_SHELF_NEW = "new"

private const val SHELF_FOCUS_PREFIX = "shelf|"

/**
 * The focus key of a shelf card, kept with the grid's focused key so Back from a title returns to
 * it. It names the title ([discoverItemKey]), not its place, so a title leaving the shelf (hidden,
 * or above the profile limit) never hands focus to its neighbour.
 */
internal fun discoverShelfFocusKey(shelfId: String, itemKey: String): String = "$SHELF_FOCUS_PREFIX$shelfId|$itemKey"

/** The shelf and title key in a [discoverShelfFocusKey], or null for a grid card's key. */
internal fun parseDiscoverShelfFocusKey(key: String?): Pair<String, String>? {
    if (key == null || !key.startsWith(SHELF_FOCUS_PREFIX)) return null
    val parts = key.removePrefix(SHELF_FOCUS_PREFIX).split('|', limit = 2)
    if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return null
    return parts[0] to parts[1]
}

/** Where a shelf focus key points now: its shelf and the title's current index, or null when gone. */
internal fun resolveDiscoverShelfFocus(key: String?, shelves: List<DiscoverShelf>): Pair<String, Int>? {
    val (shelfId, itemKey) = parseDiscoverShelfFocusKey(key) ?: return null
    val shelf = shelves.firstOrNull { it.id == shelfId } ?: return null
    val index = shelf.row.items.indexOfFirst { discoverItemKey(it) == itemKey }
    return if (index >= 0) shelfId to index else null
}

/**
 * The shelves for what Discover shows now; empty when [enabled] is false or none has titles. With
 * no grid results (an error or empty state, #906) only Trending and Genres can have any.
 */
@Composable
internal fun rememberDiscoverShelves(
    enabled: Boolean,
    uiState: DiscoverUiState,
    librarySeedGenres: Map<String, List<String>>,
    libraryIds: Set<String>,
    watchedMovieIds: Set<String>,
    watchedSeriesIds: Set<String>
): List<DiscoverShelf> {
    val trendingTitle = stringResource(R.string.discover_shelf_trending)
    val genresTitle = stringResource(R.string.discover_shelf_genres)
    val libraryTitle = stringResource(R.string.discover_shelf_because_library)
    val newTitle = stringResource(R.string.discover_shelf_new_this_year)
    val type = uiState.selectedType
    val results = uiState.results
    val trending = uiState.trending
    val seeds = librarySeedGenres[type.trim().lowercase(Locale.ROOT)].orEmpty()
    val currentYear = remember { java.time.Year.now().value }
    return remember(
        enabled, type, results, trending, seeds, libraryIds, watchedMovieIds, watchedSeriesIds,
        uiState.catalogs, currentYear, trendingTitle, genresTitle, libraryTitle, newTitle
    ) {
        if (!enabled) return@remember emptyList()
        // Over an error or empty state there is no title to read the type from: the tab says it.
        val contentType = results.firstOrNull()?.type ?: ContentType.fromString(type)
        fun shelfRow(id: String, title: String, items: List<MetaPreview>) = CatalogRow(
            addonId = "discover_shelf",
            addonName = "",
            addonBaseUrl = "",
            catalogId = "discover_shelf_$id",
            catalogName = title,
            type = contentType,
            rawType = type,
            items = items,
            hasMore = false
        )
        val isWatched: (MetaPreview) -> Boolean = { item -> isDiscoverItemWatched(item, watchedMovieIds, watchedSeriesIds) }
        buildList {
            trending
                ?.takeIf { it.items.isNotEmpty() && it.apiType.equals(type, ignoreCase = true) }
                ?.let { add(DiscoverShelf(DISCOVER_SHELF_TRENDING, shelfRow(DISCOVER_SHELF_TRENDING, trendingTitle, it.items))) }
            val genres = discoverGenres(uiState.catalogs, type)
            if (genres.isNotEmpty()) {
                add(DiscoverShelf(DISCOVER_SHELF_GENRES, shelfRow(DISCOVER_SHELF_GENRES, genresTitle, emptyList()), genres = genres))
            }
            if (results.isEmpty()) return@buildList
            discoverBecauseInLibrary(
                items = results,
                seedGenres = seeds,
                isSaved = { isLibraryItem(it, libraryIds) },
                isWatched = isWatched
            ).takeIf { it.isNotEmpty() }?.let {
                add(DiscoverShelf(DISCOVER_SHELF_LIBRARY, shelfRow(DISCOVER_SHELF_LIBRARY, libraryTitle, it)))
            }
            discoverNewThisYear(results, currentYear).takeIf { it.isNotEmpty() }?.let {
                add(
                    DiscoverShelf(
                        DISCOVER_SHELF_NEW,
                        shelfRow(DISCOVER_SHELF_NEW, newTitle, it),
                        seeAllYearRange = DiscoverYearRange(from = currentYear, to = currentYear)
                    )
                )
            }
        }
    }
}

/**
 * The shelves as full-width grid items, then the heading over the grid's cards: [shelves].size + 1
 * items, which the grid is told as its header count.
 */
internal fun LazyGridScope.discoverShelfItems(
    shelves: List<DiscoverShelf>,
    allTitlesLabel: String,
    posterCardStyle: PosterCardStyle,
    showPosterLabels: Boolean,
    /** A shelf card to give focus back to (coming back from a title), or null. */
    restoreTarget: Pair<String, Int>?,
    onRestoreHandled: () -> Unit,
    isWatched: (MetaPreview) -> Boolean,
    onItemFocused: (key: String, item: MetaPreview) -> Unit,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    onSelectGenre: (String) -> Unit,
    onSelectYearRange: (DiscoverYearRange) -> Unit
) {
    shelves.forEach { shelf ->
        item(
            key = "discover_shelf_${shelf.id}",
            span = { GridItemSpan(maxLineSpan) },
            contentType = if (shelf.genres.isNotEmpty()) "discover_genre_shelf" else "discover_shelf"
        ) {
            // The grid insets its cells by the screen margin and the row pads itself by the same
            // margin, so the shelf spans the margins to line up with the cards below.
            DiscoverShelfBlock(
                shelf = shelf,
                rowModifier = Modifier.spanScreenMargins(FetchTheme.spacing.screen.horizontal),
                genreModifier = Modifier,
                posterCardStyle = posterCardStyle,
                showPosterLabels = showPosterLabels,
                restoreTarget = restoreTarget,
                onRestoreHandled = onRestoreHandled,
                isWatched = isWatched,
                onItemFocused = onItemFocused,
                onItemClick = onItemClick,
                onItemLongPress = onItemLongPress,
                onSelectGenre = onSelectGenre,
                onSelectYearRange = onSelectYearRange
            )
        }
    }
    item(
        key = "discover_shelf_all_heading",
        span = { GridItemSpan(maxLineSpan) },
        contentType = "discover_shelf_heading"
    ) {
        Text(
            text = allTitlesLabel,
            style = MaterialTheme.typography.headlineMedium,
            color = FetchTheme.colors.TextPrimary,
            modifier = Modifier.padding(top = FetchTheme.spacing.md)
        )
    }
}

/**
 * The Trending and Genres shelves over Discover's error or empty state (#906), when the grid has
 * nothing to show but the shelves loaded on their own. [state] is the state card, below them.
 * Down from the tabs goes through the shelves to the card's action; Back from any of them goes to
 * the tabs, as the grid's ladder does from its top rows.
 */
@Composable
internal fun DiscoverShelvesOverState(
    shelves: List<DiscoverShelf>,
    posterCardStyle: PosterCardStyle,
    showPosterLabels: Boolean,
    restoreTarget: Pair<String, Int>?,
    onRestoreHandled: () -> Unit,
    isWatched: (MetaPreview) -> Boolean,
    onItemFocused: (key: String, item: MetaPreview) -> Unit,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    onSelectGenre: (String) -> Unit,
    onSelectYearRange: (DiscoverYearRange) -> Unit,
    backEnabled: Boolean,
    onFocusHeader: suspend () -> Unit,
    state: @Composable () -> Unit
) {
    var hasFocus by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    BackHandler(enabled = backEnabled && hasFocus) {
        scope.launch {
            runSuspendCatching { scrollState.scrollTo(0) }
            onFocusHeader()
        }
    }
    val margin = FetchTheme.spacing.screen.horizontal
    Column(
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { hasFocus = it.hasFocus }
            .verticalScroll(scrollState)
            .padding(top = BrowseDefaults.gridTopPadding),
        verticalArrangement = Arrangement.spacedBy(BrowseDefaults.rowGap)
    ) {
        shelves.forEach { shelf ->
            key(shelf.id) {
                DiscoverShelfBlock(
                    shelf = shelf,
                    // Outside the grid the row's own margin is the screen's; the chips take it here.
                    rowModifier = Modifier,
                    genreModifier = Modifier.padding(horizontal = margin),
                    posterCardStyle = posterCardStyle,
                    showPosterLabels = showPosterLabels,
                    restoreTarget = restoreTarget,
                    onRestoreHandled = onRestoreHandled,
                    isWatched = isWatched,
                    onItemFocused = onItemFocused,
                    onItemClick = onItemClick,
                    onItemLongPress = onItemLongPress,
                    onSelectGenre = onSelectGenre,
                    onSelectYearRange = onSelectYearRange
                )
            }
        }
        state()
    }
}

/** One shelf: the genre chips, or a title row with its focus restore. */
@Composable
private fun DiscoverShelfBlock(
    shelf: DiscoverShelf,
    rowModifier: Modifier,
    genreModifier: Modifier,
    posterCardStyle: PosterCardStyle,
    showPosterLabels: Boolean,
    restoreTarget: Pair<String, Int>?,
    onRestoreHandled: () -> Unit,
    isWatched: (MetaPreview) -> Boolean,
    onItemFocused: (key: String, item: MetaPreview) -> Unit,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit,
    onSelectGenre: (String) -> Unit,
    onSelectYearRange: (DiscoverYearRange) -> Unit
) {
    if (shelf.genres.isNotEmpty()) {
        DiscoverGenreShelf(
            title = shelf.row.catalogName,
            genres = shelf.genres,
            onSelectGenre = onSelectGenre,
            modifier = genreModifier
        )
        return
    }
    val restoreIndex = restoreTarget?.takeIf { it.first == shelf.id }?.second ?: -1
    if (restoreIndex >= 0) {
        // The row puts focus back itself; the screen's restore is done once it has.
        LaunchedEffect(restoreIndex) {
            delay(SHELF_RESTORE_SETTLE_MS)
            onRestoreHandled()
        }
    }
    CatalogRowSection(
        catalogRow = shelf.row,
        onItemClick = { id, _, _ ->
            shelf.row.items.firstOrNull { it.id == id }?.let(onItemClick)
        },
        modifier = rowModifier,
        // Scrolls as the Genres shelf, the filters and the tabs do, not snapped to the edge.
        pinFocusToStart = false,
        onSeeAll = { shelf.seeAllYearRange?.let(onSelectYearRange) },
        showSeeAll = shelf.seeAllYearRange != null,
        posterCardStyle = posterCardStyle,
        showPosterLabels = showPosterLabels,
        showAddonName = false,
        showCatalogTypeSuffix = false,
        isItemWatched = isWatched,
        onItemLongPress = { item, _ -> onItemLongPress(item) },
        focusedItemIndex = restoreIndex,
        onItemFocused = { index ->
            shelf.row.items.getOrNull(index)?.let { item ->
                onItemFocused(discoverShelfFocusKey(shelf.id, discoverItemKey(item)), item)
            }
        }
    )
}

/** Long enough for the row's own restore (a scroll and a focus request) to have run. */
private const val SHELF_RESTORE_SETTLE_MS = 500L

/** Widens a full-span grid item over the grid's side padding of [margin] on each side. */
private fun Modifier.spanScreenMargins(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    val width = constraints.maxWidth + extra * 2
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
}

/** The genre tiles (#858): OK applies the genre to the grid below, which then takes focus. */
@Composable
private fun DiscoverGenreShelf(
    title: String,
    genres: List<String>,
    onSelectGenre: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            color = FetchTheme.colors.TextPrimary
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusSafeHorizontalScroll(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
        ) {
            genres.forEach { genre ->
                FetchChip(
                    label = localizedGenreLabel(genre),
                    selected = false,
                    onClick = { onSelectGenre(genre) }
                )
            }
        }
    }
}

/** Watched as the grid's Hide watched counts it: by id, or by the IMDb id it may be stored under. */
internal fun isDiscoverItemWatched(item: MetaPreview, watchedMovieIds: Set<String>, watchedSeriesIds: Set<String>): Boolean =
    com.fetch.tv.ui.util.isTitleWatched(item.id, item.apiType, watchedMovieIds, watchedSeriesIds, item.imdbId)
