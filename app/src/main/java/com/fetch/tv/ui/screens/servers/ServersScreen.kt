package com.fetch.tv.ui.screens.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fetch.tv.R
import com.fetch.tv.ui.components.BrowseDefaults
import com.fetch.tv.ui.components.BrowseScaffold
import com.fetch.tv.ui.components.rememberBrowseCardStyle
import com.fetch.tv.ui.components.rememberBrowseHeaderCollapsed
import com.fetch.tv.ui.screens.home.HeroBackdropState
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.isTitleWatched

/**
 * The connected media servers' libraries, a shelf each. In the sidebar only while a server is
 * enabled; it used to be the Library's Servers tab.
 */
@Composable
fun ServersScreen(
    viewModel: ServersViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String?) -> Unit,
    onNavigateToCatalogSeeAll: (String, String, String) -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val shelves by viewModel.shelves.collectAsStateWithLifecycle()
    val watchedMovieIds by viewModel.watchedMovieIds.collectAsStateWithLifecycle()
    val watchedSeriesIds by viewModel.watchedSeriesIds.collectAsStateWithLifecycle()
    val cardWidthDp by viewModel.cardWidthDp.collectAsStateWithLifecycle()
    val cardCornerRadiusDp by viewModel.cardCornerRadiusDp.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()

    LaunchedEffect(servers.revision) { viewModel.load() }

    // Coming back from a title lands on the card left; a first visit, on the first shelf's first.
    var focusTarget by remember {
        mutableStateOf(viewModel.focusedShelfKey?.let { key -> viewModel.focusedIndexes[key]?.let { key to it } })
    }
    LaunchedEffect(shelves) {
        if (focusTarget == null && viewModel.focusedShelfKey == null) {
            focusTarget = shelves?.firstOrNull { it.row?.items?.isNotEmpty() == true }?.let { it.key to 0 }
        }
    }

    // Back from a lower shelf goes to the top shelf's first card; from the top, the page leaves.
    // There is nothing to focus in the header here, so a focused grid alone doesn't hold Back.
    com.fetch.tv.ui.components.BrowseBackHandler(
        gridState = gridState,
        gridHasFocus = false,
        onFocusFirstCard = {
            val first = shelves?.firstOrNull { it.row?.items?.isNotEmpty() == true }?.key
            if (first != null) focusTarget = first to 0
            first != null
        },
        onFocusHeader = {}
    )

    BrowseScaffold(
        gridState = gridState,
        title = stringResource(R.string.library_source_servers),
        collapsed = rememberBrowseHeaderCollapsed(gridState)
    ) { gridViewport ->
        val cardStyle = rememberBrowseCardStyle(
            preferredWidthDp = cardWidthDp,
            cornerRadiusDp = cardCornerRadiusDp,
            gridViewport = gridViewport
        )
        LazyVerticalGrid(
            columns = GridCells.Fixed(1),
            state = gridState,
            modifier = Modifier
                .fillMaxSize(),
            contentPadding = BrowseDefaults.gridPadding(),
            verticalArrangement = Arrangement.spacedBy(BrowseDefaults.rowGap)
        ) {
            serverShelvesContent(
                shelves = shelves,
                onNavigateToSettings = onNavigateToSettings,
                onRetry = viewModel::reload,
                posterCardStyle = cardStyle,
                focusTarget = focusTarget,
                focusedIndexes = viewModel.focusedIndexes,
                onItemFocused = { shelfKey, index ->
                    val target = focusTarget
                    if (target == null || target == shelfKey to index) {
                        focusTarget = null
                        viewModel.onItemFocused(shelfKey, index)
                    }
                },
                isWatched = { item -> isTitleWatched(item.id, item.apiType, watchedMovieIds, watchedSeriesIds) },
                onItemClick = { id, type, addonBaseUrl ->
                    HeroBackdropState.update(viewModel.cachedBackdrop(id, type))
                    onNavigateToDetail(id, type, addonBaseUrl)
                },
                onSeeAll = { row -> onNavigateToCatalogSeeAll(row.catalogId, row.addonId, row.apiType) },
                onItemLongPress = { item, addonBaseUrl -> viewModel.posterOptions.show(item, addonBaseUrl) }
            )
            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(FetchTheme.spacing.sm)) }
        }
    }

    val posterOptionsState by viewModel.posterOptions.state.collectAsStateWithLifecycle()
    com.fetch.tv.ui.components.posteroptions.PosterOptionsHost(
        state = posterOptionsState,
        controller = viewModel.posterOptions,
        onNavigateToDetail = { id, type, addonBaseUrl ->
            HeroBackdropState.update(viewModel.cachedBackdrop(id, type))
            onNavigateToDetail(id, type, addonBaseUrl.takeIf { it.isNotBlank() })
        }
    )
}
