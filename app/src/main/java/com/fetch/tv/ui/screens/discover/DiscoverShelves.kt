package com.fetch.tv.ui.screens.discover

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import com.fetch.tv.ui.components.PosterCardStyle
import com.fetch.tv.ui.theme.FetchTheme
import kotlinx.coroutines.delay

/**
 * Discover's shelves (#858) over the grid while no genre or filter is set: the Trending row, which
 * uses the catalog row component Search and Home's catalogs use. (The "Because it's in your
 * library" and "New this year" shelves were filters of the titles already loaded; Home's "Because
 * you watched" and the Year filter do those jobs better. The genre tiles repeated the filter row's
 * Genre chip, which stays in view with the genre picked.)
 */
@Immutable
internal data class DiscoverShelf(
    val id: String,
    val row: CatalogRow
)

internal const val DISCOVER_SHELF_TRENDING = "trending"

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
 * The shelves for what Discover shows now: Trending; empty when [enabled] is false or it has
 * nothing. It needs no grid results, so it can show over an error or empty state (#906). With
 * Hide watched on, watched titles leave it as they leave the grid; the row itself keeps them, so
 * turning Hide watched off brings them back.
 */
@Composable
internal fun rememberDiscoverShelves(
    enabled: Boolean,
    uiState: DiscoverUiState,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet()
): List<DiscoverShelf> {
    val trendingTitle = stringResource(R.string.discover_shelf_trending)
    val type = uiState.selectedType
    val trending = uiState.trending
    val hideWatched = uiState.filters.hideWatched
    return remember(enabled, type, trending, trendingTitle, hideWatched, watchedMovieIds, watchedSeriesIds) {
        if (!enabled) return@remember emptyList()
        // The tab says the type: over an error or empty state there is no title to read it from.
        val contentType = ContentType.fromString(type)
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
        buildList {
            trending
                ?.takeIf { it.apiType.equals(type, ignoreCase = true) }
                ?.items
                ?.let { items ->
                    if (hideWatched) items.filterNot { isDiscoverItemWatched(it, watchedMovieIds, watchedSeriesIds) } else items
                }
                ?.takeIf { it.isNotEmpty() }
                ?.let { items -> add(DiscoverShelf(DISCOVER_SHELF_TRENDING, shelfRow(DISCOVER_SHELF_TRENDING, trendingTitle, items))) }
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
    onItemLongPress: (MetaPreview) -> Unit
) {
    shelves.forEach { shelf ->
        item(
            key = "discover_shelf_${shelf.id}",
            span = { GridItemSpan(maxLineSpan) },
            contentType = "discover_shelf"
        ) {
            // The grid insets its cells by the screen margin and the row pads itself by the same
            // margin, so the shelf spans the margins to line up with the cards below.
            DiscoverShelfBlock(
                shelf = shelf,
                rowModifier = Modifier.spanScreenMargins(FetchTheme.spacing.screen.horizontal),
                posterCardStyle = posterCardStyle,
                showPosterLabels = showPosterLabels,
                restoreTarget = restoreTarget,
                onRestoreHandled = onRestoreHandled,
                isWatched = isWatched,
                onItemFocused = onItemFocused,
                onItemClick = onItemClick,
                onItemLongPress = onItemLongPress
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
 * The Trending shelf over Discover's error or empty state (#906), when the grid has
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
                    // Outside the grid the row's own margin is the screen's.
                    rowModifier = Modifier,
                    posterCardStyle = posterCardStyle,
                    showPosterLabels = showPosterLabels,
                    restoreTarget = restoreTarget,
                    onRestoreHandled = onRestoreHandled,
                    isWatched = isWatched,
                    onItemFocused = onItemFocused,
                    onItemClick = onItemClick,
                    onItemLongPress = onItemLongPress
                )
            }
        }
        state()
    }
}

/** One shelf: a title row with its focus restore. */
@Composable
private fun DiscoverShelfBlock(
    shelf: DiscoverShelf,
    rowModifier: Modifier,
    posterCardStyle: PosterCardStyle,
    showPosterLabels: Boolean,
    restoreTarget: Pair<String, Int>?,
    onRestoreHandled: () -> Unit,
    isWatched: (MetaPreview) -> Boolean,
    onItemFocused: (key: String, item: MetaPreview) -> Unit,
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit
) {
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
        // Scrolls as the filters and the tabs do, not snapped to the edge.
        pinFocusToStart = false,
        onSeeAll = {},
        showSeeAll = false,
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

/** Watched as the grid's Hide watched counts it: by id, or by the IMDb id it may be stored under. */
internal fun isDiscoverItemWatched(item: MetaPreview, watchedMovieIds: Set<String>, watchedSeriesIds: Set<String>): Boolean =
    com.fetch.tv.ui.util.isTitleWatched(item.id, item.apiType, watchedMovieIds, watchedSeriesIds, item.imdbId)
