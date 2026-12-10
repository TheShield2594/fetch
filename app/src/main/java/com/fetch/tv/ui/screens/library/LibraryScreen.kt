package com.fetch.tv.ui.screens.library

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.fetch.tv.R
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.localizedTitle
import com.fetch.tv.ui.components.BrowseDefaults
import com.fetch.tv.ui.components.EmptyScreenState
import com.fetch.tv.ui.components.FetchButton
import com.fetch.tv.ui.components.FetchButtonStyle
import com.fetch.tv.ui.components.FetchDialog
import com.fetch.tv.ui.components.FetchFilterChip
import com.fetch.tv.ui.components.FetchFilterOption
import com.fetch.tv.ui.components.GridContentCard
import com.fetch.tv.ui.components.PosterGridSkeleton
import com.fetch.tv.ui.components.StateAction
import com.fetch.tv.ui.components.browseGridFastScroll
import com.fetch.tv.ui.components.browseGridItemMotion
import com.fetch.tv.ui.components.browseItemKey
import com.fetch.tv.ui.components.focusSafeHorizontalScroll
import com.fetch.tv.ui.components.restoreBrowseFocus
import com.fetch.tv.ui.screens.detail.requestFocusAfterFrames
import com.fetch.tv.ui.screens.home.ContinueWatchingItem
import com.fetch.tv.ui.screens.home.HeroBackdropState
import com.fetch.tv.ui.theme.FetchStatusTones
import com.fetch.tv.ui.theme.FetchTheme
import com.fetch.tv.ui.util.localizedContentType
import com.fetch.tv.ui.util.localizedGenreLabel
import kotlinx.coroutines.launch

@Composable
private fun localizedTypeLabel(key: String): String = when (key.lowercase()) {
    LibraryTypeTab.ALL_KEY -> stringResource(R.string.library_type_all)
    else -> localizedContentType(key)
}

/**
 * The Library: the profile's own titles. Watchlist, Lists (the source's other lists as tiles, one
 * opened in place), In progress and History. Upcoming opens the calendar from the header. Media
 * servers have their own page in the sidebar; Stats lives under Settings › Profiles.
 */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String?) -> Unit,
    onNavigateToSearch: () -> Unit = {},
    // Where "Connect Trakt" / "Connect Simkl" lands: the account page, not the Settings root.
    onNavigateToTrackingSettings: () -> Unit = {},
    // The website's calendar, which the TV reads from it.
    onNavigateToCalendar: () -> Unit = {},
    /** OK on an In progress card: resumes it the way Continue Watching does (#856). */
    onResume: (ContinueWatchingItem) -> Unit = { item ->
        val progress = (item as ContinueWatchingItem.InProgress).progress
        onNavigateToDetail(progress.contentId, progress.contentType, progress.addonBaseUrl)
    },
    /** Play/Pause on a saved title: starts its Best match without the detail page (#856, #812). */
    onPlayTitle: (id: String, type: String, addonBaseUrl: String?) -> Unit = { _, _, _ -> }
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // The ids the Watched filter reads, so the ticks and the filter can't disagree (#849).
    val watchedMovieIds = uiState.watchedMovieIds
    val watchedSeriesIds = uiState.watchedSeriesIds
    var showDeleteConfirm by remember(uiState.showManageDialog) { mutableStateOf(false) }
    var expandedPicker by remember { mutableStateOf<String?>(null) }
    // The Genre picker leaves the row when no genre is left to offer; an open panel goes with it,
    // or Back would stay blocked behind a panel that is no longer there.
    LaunchedEffect(expandedPicker, uiState.availableGenres.isEmpty()) {
        if (expandedPicker == "genre" && uiState.availableGenres.isEmpty()) expandedPicker = null
    }
    var selectedTab by rememberSaveable { mutableStateOf(LibraryTab.WATCHLIST) }
    // Upcoming and Stats open their own pages, so they are not tabs (#855).
    val tabs = LibraryTab.entries.filter { !it.opensPage }
    val tab = selectedTab

    // The Lists tab shows its lists as tiles until one is opened; Back closes it again.
    var openedListKey by rememberSaveable { mutableStateOf<String?>(null) }
    val openedList = openedListKey?.let { key -> uiState.scopedListTabs.firstOrNull { it.key == key } }
    LaunchedEffect(tab, openedListKey, uiState.scopedListTabs) {
        // A list deleted or renamed away under it closes, rather than showing an empty grid.
        if (tab != LibraryTab.LISTS || (openedListKey != null && openedList == null && uiState.scopedListTabs.isNotEmpty())) {
            openedListKey = null
        }
    }
    // The opened list is the one the grid shows: after the process is recreated the view model
    // may have picked another list for the scope, so it follows the restored key.
    LaunchedEffect(openedList?.key, uiState.selectedListKey) {
        val key = openedList?.key ?: return@LaunchedEffect
        if (uiState.selectedListKey != key) viewModel.onSelectListTab(key)
    }
    val showingTiles = tab == LibraryTab.LISTS && openedList == null
    // The saved-titles grid: the watchlist, or the list opened on the Lists tab.
    val savedGrid = tab == LibraryTab.WATCHLIST || (tab == LibraryTab.LISTS && openedList != null)

    // The activity tabs are collected only while shown (the flows stop 5 s after the last
    // collector), so the Watchlist grid doesn't keep the full watch history decoded behind it.
    val historyMonths = if (tab == LibraryTab.HISTORY) {
        viewModel.historyMonths.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val inProgressItems = if (tab == LibraryTab.IN_PROGRESS) {
        viewModel.inProgressItems.collectAsStateWithLifecycle().value
    } else {
        null
    }

    // Every card and tile on screen has one focus key and one requester: "type:id" for saved
    // titles, "progress:" / "history:" for activity cards, "list:" for list tiles.
    val savedKeys = remember(uiState.visibleItems) { uiState.visibleItems.map { browseItemKey(it.type, it.id) } }
    val activityKeys = remember(tab, historyMonths, inProgressItems) {
        when (tab) {
            LibraryTab.HISTORY -> historyMonths.orEmpty().flatMap { month -> month.items.map(::historyFocusKey) }
            LibraryTab.IN_PROGRESS -> inProgressItems.orEmpty().map(::inProgressFocusKey)
            else -> emptyList()
        }
    }
    val tileKeys = remember(uiState.listTiles) { uiState.listTiles.map(::listTileFocusKey) }
    val shownKeys = when {
        savedGrid -> savedKeys
        showingTiles -> tileKeys
        else -> activityKeys
    }
    val focusRequesters = remember(shownKeys) { shownKeys.associateWith { FocusRequester() } }
    val savedIndexByKey = remember(savedKeys) { savedKeys.withIndex().associate { (index, key) -> key to index } }

    val primaryFocusRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var pendingPrimaryFocus by remember { mutableStateOf(true) }
    var lastFocusedKey by rememberSaveable { mutableStateOf<String?>(null) }

    // Multi-select (#653): OK toggles cards, the bar under the grid acts on them, Back ends it.
    // Not over the list tiles, which are lists rather than titles.
    var selection by remember { mutableStateOf(LibrarySelectionState()) }
    fun dispatchSelection(action: LibrarySelectionAction) {
        selection = reduceLibrarySelection(selection, action)
    }
    val selectionKeys = if (showingTiles) emptyList() else shownKeys
    val selectionBarFocusRequester = remember { FocusRequester() }
    var pendingBulkRemoveConfirm by remember { mutableStateOf(false) }
    var showBulkListPicker by remember { mutableStateOf(false) }
    var selectionBarHeightPx by remember { mutableIntStateOf(0) }
    val newEpisodeBadges by viewModel.newEpisodeBadges.collectAsStateWithLifecycle()
    val progressByContentId by viewModel.progressByContentId.collectAsStateWithLifecycle()
    val quickPlayAllowed by viewModel.quickPlayAllowed.collectAsStateWithLifecycle()
    val readyFallbackLabel = stringResource(R.string.library_card_ready)
    fun readyChip(labels: List<String>?): String? = labels?.let { libraryReadyChipText(it, readyFallbackLabel) }
    fun resumeInProgress(item: LibraryActivityItem): Boolean {
        val progress = item.resume ?: return false
        onResume(ContinueWatchingItem.InProgress(progress))
        return true
    }
    val newEpisodeLabel = stringResource(R.string.cw_new_episode_short)
    val newSeasonLabel = stringResource(R.string.cw_new_season)
    fun badgeLabel(badge: LibraryNewEpisodeBadge?): Pair<String, Boolean>? = when (badge) {
        null -> null
        LibraryNewEpisodeBadge.NEW_EPISODE -> newEpisodeLabel to false
        LibraryNewEpisodeBadge.NEW_SEASON -> newSeasonLabel to true
    }
    val scope = rememberCoroutineScope()
    // The Select button: starts choosing on the card last focused here (else the first), or ends it.
    fun toggleSelectionMode() {
        if (selection.active) {
            dispatchSelection(LibrarySelectionAction.Exit)
            return
        }
        dispatchSelection(LibrarySelectionAction.Enter)
        val target = lastFocusedKey?.takeIf { it in selectionKeys } ?: selectionKeys.firstOrNull() ?: return
        scope.launch {
            // The header sits above the grid (#850), so a card's index is its grid index.
            savedIndexByKey[target]?.takeIf { savedGrid }?.let { runSuspendCatching { gridState.scrollToItem(it) } }
            focusRequesters[target]?.requestFocusAfterFrames(frames = 1)
        }
    }
    LaunchedEffect(tab, openedListKey) { dispatchSelection(LibrarySelectionAction.Exit) }
    LaunchedEffect(selectionKeys) { dispatchSelection(LibrarySelectionAction.Retain(selectionKeys.toSet())) }
    val density = LocalDensity.current

    // Watchlist and Lists share the grid; the view model shows the tab's lists in it.
    LaunchedEffect(tab) {
        tab.listScope?.let(viewModel::onSelectListScope)
    }

    // A sync no longer takes the screen (#846): the header stays, so focus stays where it is and
    // isn't sent back to the tab when the sync starts or ends.
    // An opened list the view model hasn't switched to yet counts as loading, so the grid's count
    // and fade wait for that list's titles.
    val openedListPending = openedList != null && uiState.selectedListKey != openedList.key
    val savedGridLoading = (uiState.isLoading && tab.listScope != null) || openedListPending
    val activityLoading = (tab == LibraryTab.IN_PROGRESS && inProgressItems == null) ||
        (tab == LibraryTab.HISTORY && historyMonths == null)

    // The grid's content fades in when the tab or opened list changes and as the first load
    // replaces the skeleton, keeping the header still (#853). Not under reduced motion or on a
    // low-RAM device. A new view starts at its top; coming back from a title keeps its place.
    val fadeContent = FetchTheme.fullMotion && !FetchTheme.lowRamDevice
    val contentAlpha = remember { Animatable(1f) }
    val contentFade = remember(contentAlpha) { Modifier.graphicsLayer { alpha = contentAlpha.value } }
    suspend fun fadeContentIn() {
        if (!fadeContent) return
        contentAlpha.snapTo(0f)
        contentAlpha.animateTo(1f, com.fetch.tv.ui.theme.FetchMotion.enterTween())
    }
    var shownView by remember { mutableStateOf(tab to openedListKey) }
    // Set by Back on an opened list: the tile it came from, which focus goes back to.
    var pendingFocusKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tab, openedListKey) {
        if (shownView != tab to openedListKey) {
            shownView = tab to openedListKey
            // Back to the tiles scrolls to the list it came from, not to the top.
            if (pendingFocusKey == null) runSuspendCatching { gridState.scrollToItem(0) }
            fadeContentIn()
        }
    }
    val contentLoading = savedGridLoading || activityLoading
    var sawLoading by remember { mutableStateOf(false) }
    LaunchedEffect(contentLoading) {
        if (contentLoading) {
            sawLoading = true
        } else if (sawLoading) {
            sawLoading = false
            fadeContentIn()
        }
    }

    LaunchedEffect(uiState.isLoading, uiState.sourceMode, uiState.listTabs.size) {
        if (uiState.isLoading && pendingPrimaryFocus) {
            // Opening the Library during its first sync: the tabs are up, so start on the
            // selected one; a title to come back to is restored once the grid has it.
            primaryFocusRequester.requestFocusAfterFrames(frames = 0)
            if (lastFocusedKey == null) pendingPrimaryFocus = false
        }
        if (!uiState.isLoading && pendingPrimaryFocus) {
            // Only the saved grid restores here; the other views restore through focusRestorer
            // once their items have loaded.
            val restoreKey = lastFocusedKey
            val restoreIndex = restoreKey?.takeIf { savedGrid }?.let { savedIndexByKey[it] }
            val restoreRequester = restoreKey?.let { focusRequesters[it] }
            // requestFocus() reports false while the target is not laid out yet, so each try
            // waits for the next frame rather than a fixed delay.
            val focused = restoreIndex != null && restoreRequester != null &&
                gridState.restoreBrowseFocus(restoreIndex, restoreRequester)
            if (!focused) primaryFocusRequester.requestFocusAfterFrames(frames = 0)
            pendingPrimaryFocus = false
        }
    }

    // The browse Back ladder (#850): scrolled, back to the top and the first card; from the top
    // rows, to the tab row; then the Library leaves.
    var gridHasFocus by remember { mutableStateOf(false) }
    com.fetch.tv.ui.components.BrowseBackHandler(
        gridState = gridState,
        gridHasFocus = gridHasFocus,
        enabled = expandedPicker == null && openedList == null,
        onFocusFirstCard = { shownKeys.firstOrNull()?.let { focusRequesters[it] }?.requestFocusAfterFrames(frames = 1) == true },
        onFocusHeader = { primaryFocusRequester.requestFocusAfterFrames(frames = 0) }
    )

    // An opened list: Back goes back to the tiles, on the list it came from. The tile's requester
    // exists only once the tiles are composed again, so focus waits for the new map.
    androidx.activity.compose.BackHandler(enabled = openedList != null && expandedPicker == null && !selection.active) {
        val closing = openedList ?: return@BackHandler
        val tileKey = "list:${closing.key}"
        openedListKey = null
        lastFocusedKey = tileKey
        pendingFocusKey = tileKey
    }
    LaunchedEffect(focusRequesters, pendingFocusKey) {
        val key = pendingFocusKey ?: return@LaunchedEffect
        if (!showingTiles) return@LaunchedEffect
        pendingFocusKey = null
        // A tile far down isn't composed, so it is scrolled to before focus moves; a list that
        // is gone leaves focus on the tabs.
        val index = tileKeys.indexOf(key)
        val requester = focusRequesters[key]
        val focused = requester != null && gridState.restoreBrowseFocus(index, requester)
        if (!focused) primaryFocusRequester.requestFocusAfterFrames(frames = 0)
    }

    // Declared last, so while choosing titles Back ends selection first.
    androidx.activity.compose.BackHandler(enabled = selection.active) {
        dispatchSelection(LibrarySelectionAction.Exit)
        pendingBulkRemoveConfirm = false
        showBulkListPicker = false
        val anchor = lastFocusedKey?.takeIf { it in selectionKeys }
        scope.launch {
            if (anchor?.let { focusRequesters[it] }?.requestFocusAfterFrames(frames = 1) != true) {
                primaryFocusRequester.requestFocusAfterFrames(frames = 0)
            }
        }
    }

    // Only a sort picked here moves focus, once: not a later filter, tab, removal or sync that
    // changes the first title, and not the version the view model already had on arrival.
    var handledSortVersion by remember { mutableStateOf(uiState.sortSelectionVersion) }
    val firstSavedKey = savedKeys.firstOrNull()
    LaunchedEffect(uiState.sortSelectionVersion, firstSavedKey) {
        if (uiState.sortSelectionVersion <= handledSortVersion) return@LaunchedEffect
        val targetKey = firstSavedKey ?: return@LaunchedEffect
        handledSortVersion = uiState.sortSelectionVersion
        runSuspendCatching { gridState.scrollToItem(0) }
        // A new sort starts on its first title, by the browse screens' one restore step (#850).
        focusRequesters[targetKey]?.let { requester -> gridState.restoreBrowseFocus(0, requester) }
    }

    val collapsed = com.fetch.tv.ui.components.rememberBrowseHeaderCollapsed(gridState)
    val sourceName = when (uiState.sourceMode) {
        LibrarySourceMode.TRAKT -> stringResource(R.string.trakt_name)
        LibrarySourceMode.SIMKL -> stringResource(R.string.simkl_name)
        LibrarySourceMode.MDBLIST -> stringResource(R.string.mdblist_name)
        LibrarySourceMode.FETCH_WEBSITE -> stringResource(R.string.website_name)
        LibrarySourceMode.LOCAL -> stringResource(R.string.library_source_local)
    }
    // "12 titles · Trakt" on a saved grid, with the list's name in front when one is opened; the
    // activity tabs are named by their tab already, so they show the count alone (#854).
    val shownCount = when {
        savedGridLoading -> null
        savedGrid -> uiState.visibleItems.size
        tab == LibraryTab.IN_PROGRESS -> inProgressItems?.size
        tab == LibraryTab.HISTORY -> historyMonths?.sumOf { it.items.size }
        else -> null
    }
    val countText = shownCount?.let { pluralStringResource(R.plurals.library_title_count, it, it) }
    val summary = when {
        showingTiles -> sourceName
        tab == LibraryTab.IN_PROGRESS || tab == LibraryTab.HISTORY -> countText
        openedList != null -> listOfNotNull(openedList.localizedTitle(), countText, sourceName).joinToString(" · ")
        countText == null -> sourceName
        else -> "$countText · $sourceName"
    }
    val canSelect = !showingTiles && selectionKeys.isNotEmpty()

    com.fetch.tv.ui.components.BrowseScaffold(
        gridState = gridState,
        title = stringResource(R.string.library_title),
        collapsed = collapsed,
        layoutKey = tab,
        tabsDescription = stringResource(R.string.library_tabs_description),
        // The page's actions ride in the tab row itself, after the tabs, so they scroll with them
        // instead of taking width from them: a tab is never pushed under the title. Select sits
        // here on every tab, in one place, rather than in the filter row on some of them.
        tabs = {
            tabs.forEach { option ->
                com.fetch.tv.ui.components.BrowseTab(
                    label = libraryTabLabel(option),
                    selected = option == tab,
                    selectedFocusRequester = primaryFocusRequester,
                    onClick = {
                        expandedPicker = null
                        if (option == tab && openedList != null) openedListKey = null
                        selectedTab = option
                    }
                )
            }
            if (canSelect || selection.active) {
                LibrarySelectButton(
                    active = selection.active,
                    enabled = canSelect,
                    onClick = {
                        expandedPicker = null
                        toggleSelectionMode()
                    }
                )
            }
            LibraryActionsRow(
                pending = uiState.pendingOperation,
                isSyncing = uiState.isSyncing,
                // Lists are managed from the Lists tab, not over the watchlist.
                showManageLists = tab == LibraryTab.LISTS && uiState.listManagement != null && uiState.isTrackingAuthenticated,
                showRefresh = tab.listScope != null && uiState.sourceMode != LibrarySourceMode.LOCAL && uiState.isTrackingAuthenticated,
                onManageLists = {
                    expandedPicker = null
                    viewModel.onOpenManageLists()
                },
                onUpcoming = {
                    expandedPicker = null
                    onNavigateToCalendar()
                },
                onRefresh = viewModel::onRefresh
            )
        },
        filters = if (savedGrid) {
            @Composable {
                LibraryFiltersRow(
                    uiState = uiState,
                    upFocusRequester = primaryFocusRequester,
                    expandedPicker = expandedPicker,
                    onExpandedChange = { picker, shouldExpand ->
                        expandedPicker = if (shouldExpand) picker else null
                    },
                    onSelectType = { type ->
                        viewModel.onSelectTypeTab(type)
                        expandedPicker = null
                    },
                    onSelectSort = { sort ->
                        viewModel.onSelectSortOption(sort)
                        expandedPicker = null
                    },
                    onSelectWatchedFilter = { filter ->
                        viewModel.onSelectWatchedFilter(filter)
                        expandedPicker = null
                    },
                    onSelectGenre = { key ->
                        viewModel.onSelectGenre(key)
                        expandedPicker = null
                    },
                    onToggleReady = {
                        expandedPicker = null
                        viewModel.onToggleReadyOnly()
                    }
                )
            }
        } else {
            null
        },
        summary = summary
    ) { gridViewport ->
        val posterCardStyle = com.fetch.tv.ui.components.rememberBrowseCardStyle(
            preferredWidthDp = uiState.posterCardWidthDp,
            cornerRadiusDp = uiState.posterCardCornerRadiusDp,
            gridViewport = gridViewport
        )

        if (savedGridLoading) {
            // Only the saved grids wait for the provider's first sync; the header, the other tabs
            // and the filters stay usable, so nothing here needs to hold focus (#846, #850).
            Column(
                modifier = Modifier.padding(start = FetchTheme.spacing.screen.horizontal, top = BrowseDefaults.gridTopPadding),
                verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
            ) {
                Text(
                    text = stringResource(R.string.library_syncing_library),
                    style = MaterialTheme.typography.bodyMedium,
                    color = FetchTheme.colors.TextSecondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                PosterGridSkeleton(cardWidth = posterCardStyle.width, cardHeight = posterCardStyle.height)
            }
            return@BrowseScaffold
        }

        val globalLandscape = com.fetch.tv.ui.components.LocalLandscapePosterMode.current
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = if (globalLandscape) posterCardStyle.height else posterCardStyle.width),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .onFocusChanged { gridHasFocus = it.hasFocus }
                .focusRestorer {
                    // Nothing to come back to: the grid's first card. The header sits outside the
                    // grid (#850), so falling back to the tab row would bounce focus out again.
                    lastFocusedKey?.let { focusRequesters[it] } ?: FocusRequester.Default
                }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    // Observed, not consumed: clears an error banner that has been up long enough to read.
                    if (native.action == AndroidKeyEvent.ACTION_DOWN && uiState.transientMessageDismissible) {
                        viewModel.onDismissReadError()
                    }
                    // While choosing titles, Menu jumps to the actions bar from anywhere in the grid.
                    if (selection.active && native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        if (native.action == AndroidKeyEvent.ACTION_DOWN) {
                            runCatching { selectionBarFocusRequester.requestFocus() }
                        }
                        return@onPreviewKeyEvent true
                    }
                    false
                }
                // Held Up / Down: the browse screens' one fast scroll, landing in the same column (#850).
                .browseGridFastScroll(
                    gridState = gridState,
                    focusedKey = { lastFocusedKey },
                    requesterFor = { key -> (key as? String)?.let(focusRequesters::get) }
                ),
            // The last row scrolls clear of the selection bar.
            contentPadding = BrowseDefaults.gridPadding(
                extraBottom = if (selection.active) with(density) { selectionBarHeightPx.toDp() } else Dp.Hairline
            ),
            horizontalArrangement = Arrangement.spacedBy(BrowseDefaults.columnGap),
            verticalArrangement = Arrangement.spacedBy(BrowseDefaults.rowGap)
        ) {
            when {
                showingTiles -> {
                    if (uiState.listTiles.isEmpty() && uiState.refreshFailed) {
                        // A failed sync with no lists cached isn't "no lists yet" (#850).
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            com.fetch.tv.ui.components.ErrorState(
                                message = stringResource(R.string.library_error_refresh_failed),
                                onRetry = viewModel::onRefresh,
                                modifier = Modifier.height(LibraryEmptyStateHeight)
                            )
                        }
                    } else if (uiState.listTiles.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            val canManage = uiState.listManagement != null && uiState.isTrackingAuthenticated
                            EmptyScreenState(
                                title = stringResource(R.string.library_lists_empty_title),
                                subtitle = stringResource(R.string.library_lists_empty_subtitle),
                                icon = Icons.Default.BookmarkBorder,
                                height = LibraryEmptyStateHeight,
                                modifier = Modifier.padding(bottom = FetchTheme.spacing.xxl),
                                action = if (canManage) {
                                    StateAction(stringResource(R.string.library_manage_lists), viewModel::onOpenManageLists)
                                } else {
                                    StateAction(stringResource(R.string.library_action_search_titles), onNavigateToSearch)
                                }
                            )
                        }
                    }
                    libraryListTilesContent(
                        tiles = uiState.listTiles,
                        posterCardStyle = posterCardStyle,
                        focusRequesterFor = focusRequesters::get,
                        onFocused = { key -> lastFocusedKey = key },
                        onOpen = { tile ->
                            lastFocusedKey = listTileFocusKey(tile)
                            viewModel.onSelectListTab(tile.list.key)
                            openedListKey = tile.list.key
                        },
                        cardModifier = contentFade
                    )
                }

                savedGrid -> {
                    savedGridEmptyState(
                        uiState = uiState,
                        onRetry = viewModel::onRefresh,
                        onClearFilters = {
                            expandedPicker = null
                            viewModel.onClearFilters()
                        },
                        onNavigateToSearch = onNavigateToSearch,
                        onNavigateToTrackingSettings = onNavigateToTrackingSettings
                    )
                    items(uiState.visibleItems, key = { browseItemKey(it.type, it.id) }) { item ->
                        val focusKey = browseItemKey(item.type, item.id)
                        val isSeries = com.fetch.tv.ui.util.isSeriesContentType(item.type)
                        val preview = remember(item) { item.toMetaPreview().copy(posterShape = PosterShape.POSTER) }
                        val badge = badgeLabel(newEpisodeBadges.badgeFor(item.id, item.imdbId).takeIf { isSeries })
                        GridContentCard(
                            item = preview,
                            modifier = browseGridItemMotion().then(contentFade),
                            progress = progressByContentId[item.id] ?: item.imdbId?.let { progressByContentId[it] },
                            readyLabel = readyChip(libraryEntryReadyLabels(item, uiState.readyBestMatchLabels)),
                            onPlay = if (selection.active || !quickPlayAllowed) null else ({
                                lastFocusedKey = focusKey
                                HeroBackdropState.update(viewModel.getCachedBackdrop(item.id, item.type))
                                onPlayTitle(item.id, item.type, item.addonBaseUrl)
                            }),
                            posterCardStyle = posterCardStyle,
                            isWatched = item.isWatchedIn(watchedMovieIds, watchedSeriesIds),
                            focusRequester = focusRequesters[focusKey],
                            showLabel = true,
                            selected = if (selection.active) selection.isSelected(focusKey) else null,
                            newEpisodeBadge = badge?.first,
                            newEpisodeBadgeIsSeason = badge?.second == true,
                            onFocused = {
                                lastFocusedKey = focusKey
                                viewModel.prefetchMetaOnFocus(item.id, item.type)
                            },
                            onClick = {
                                lastFocusedKey = focusKey
                                if (selection.active) {
                                    dispatchSelection(LibrarySelectionAction.Toggle(focusKey))
                                    return@GridContentCard
                                }
                                HeroBackdropState.update(viewModel.getCachedBackdrop(item.id, item.type))
                                onNavigateToDetail(item.id, item.type, item.addonBaseUrl)
                            },
                            onLongPress = if (selection.active) null else ({
                                lastFocusedKey = focusKey
                                viewModel.posterOptions.show(preview, item.addonBaseUrl)
                            })
                        )
                    }
                }

                else -> {
                    val actions = LibraryActivityCardActions(
                        focusRequesterFor = focusRequesters::get,
                        onFocused = { key, item ->
                            lastFocusedKey = key
                            viewModel.prefetchMetaOnFocus(item.id, item.type)
                        },
                        onClick = { key, item ->
                            lastFocusedKey = key
                            if (selection.active) {
                                dispatchSelection(LibrarySelectionAction.Toggle(key))
                                return@LibraryActivityCardActions
                            }
                            // In progress resumes at once, as Continue Watching does; the options menu
                            // keeps Go to details (#856).
                            if (tab == LibraryTab.IN_PROGRESS && resumeInProgress(item)) return@LibraryActivityCardActions
                            HeroBackdropState.update(viewModel.getCachedBackdrop(item.id, item.type))
                            onNavigateToDetail(item.id, item.type, item.addonBaseUrl)
                        },
                        onLongPress = { key, preview, item ->
                            lastFocusedKey = key
                            viewModel.posterOptions.show(preview, item.addonBaseUrl)
                        },
                        isWatched = { item ->
                            com.fetch.tv.ui.util.isTitleWatched(item.id, item.type, watchedMovieIds, watchedSeriesIds)
                        },
                        selectedFor = { key -> if (selection.active) selection.isSelected(key) else null },
                        newEpisodeBadgeFor = { item -> badgeLabel(newEpisodeBadges.badgeFor(item.id).takeIf { item.isSeries }) },
                        progressFor = { item ->
                            // History cards show a bar only for a title started again since.
                            if (tab == LibraryTab.IN_PROGRESS) item.progressPercent?.let { it / 100f } else progressByContentId[item.id]
                        },
                        readyLabelFor = { item -> readyChip(libraryActivityReadyLabels(item, uiState.readyBestMatchLabels)) },
                        onPlay = if (!quickPlayAllowed) null else ({ key, item ->
                            lastFocusedKey = key
                            if (!(tab == LibraryTab.IN_PROGRESS && resumeInProgress(item))) {
                                HeroBackdropState.update(viewModel.getCachedBackdrop(item.id, item.type))
                                onPlayTitle(item.id, item.type, item.addonBaseUrl)
                            }
                        }),
                        cardModifier = contentFade
                    )
                    if (tab == LibraryTab.HISTORY) {
                        libraryHistoryContent(historyMonths, posterCardStyle, actions, onNavigateToSearch)
                    } else {
                        libraryInProgressContent(inProgressItems, posterCardStyle, actions, onNavigateToSearch)
                    }
                }
            }

            item(span = { GridItemSpan(maxLineSpan) }) { Spacer(modifier = Modifier.height(FetchTheme.spacing.sm)) }
        }
    }

    if (uiState.showManageDialog && uiState.listManagement != null) {
        ManageListsDialog(
            capabilities = requireNotNull(uiState.listManagement),
            tabs = uiState.listTabs,
            selectedKey = uiState.manageSelectedListKey,
            errorMessage = uiState.errorMessage,
            pending = uiState.pendingOperation,
            onSelect = viewModel::onSelectManageList,
            onCreate = viewModel::onStartCreateList,
            onEdit = viewModel::onStartEditList,
            onMoveUp = viewModel::onMoveSelectedListUp,
            onMoveDown = viewModel::onMoveSelectedListDown,
            onDelete = { showDeleteConfirm = true },
            onDismiss = viewModel::onCloseManageLists
        )
    }

    if (showDeleteConfirm && uiState.showManageDialog) {
        ConfirmDeleteDialog(
            listTitle = uiState.listTabs.firstOrNull { it.key == uiState.manageSelectedListKey }?.localizedTitle(),
            sourceMode = uiState.sourceMode,
            pending = uiState.pendingOperation,
            onConfirm = {
                showDeleteConfirm = false
                viewModel.onDeleteSelectedList()
            },
            onCancel = { showDeleteConfirm = false }
        )
    }

    val listEditor = uiState.listEditorState
    if (listEditor != null && uiState.showManageDialog && uiState.listManagement != null) {
        ListEditorDialog(
            capabilities = requireNotNull(uiState.listManagement),
            state = listEditor,
            pending = uiState.pendingOperation,
            onNameChanged = viewModel::onUpdateEditorName,
            onDescriptionChanged = viewModel::onUpdateEditorDescription,
            onPrivacyChanged = viewModel::onUpdateEditorPrivacy,
            onSave = viewModel::onSubmitEditor,
            onCancel = viewModel::onCancelEditor
        )
    }

    if (selection.active) {
        LibrarySelectionOverlay(
            tab = tab,
            selection = selection,
            uiState = uiState,
            selectionKeys = selectionKeys,
            historyMonths = historyMonths,
            inProgressItems = inProgressItems,
            anchorKey = lastFocusedKey,
            barFocusRequester = selectionBarFocusRequester,
            requesterFor = focusRequesters::get,
            fallbackFocusRequester = primaryFocusRequester,
            showRemoveConfirm = pendingBulkRemoveConfirm,
            onShowRemoveConfirm = { pendingBulkRemoveConfirm = it },
            showListPicker = showBulkListPicker,
            onShowListPicker = { showBulkListPicker = it },
            onBarHeightChanged = { selectionBarHeightPx = it },
            onExit = { dispatchSelection(LibrarySelectionAction.Exit) },
            onSelectAll = { dispatchSelection(LibrarySelectionAction.SelectAll(selectionKeys)) },
            onClear = { dispatchSelection(LibrarySelectionAction.Clear) },
            exitFocusScope = scope,
            onBulkAction = viewModel::onBulkAction
        )
    }

    val transientMessage = uiState.transientMessage
    if (!transientMessage.isNullOrBlank()) {
        // At the bottom, clear of the tab row and filters, and above the selection bar while
        // that is open (#849).
        val selectionBarHeight = if (selection.active) with(density) { selectionBarHeightPx.toDp() } else Dp.Hairline
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = selectionBarHeight),
            contentAlignment = androidx.compose.ui.Alignment.BottomCenter
        ) {
            Text(
                text = transientMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = if (uiState.transientMessageIsError) FetchStatusTones.errorText else FetchTheme.colors.TextPrimary,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(bottom = FetchTheme.spacing.xl)
                    .background(FetchTheme.colors.BackgroundElevated, RoundedCornerShape(FetchTheme.radii.sm))
                    .padding(horizontal = FetchTheme.spacing.lg, vertical = FetchTheme.spacing.md)
            )
        }
    }

    val posterOptionsState by viewModel.posterOptions.state.collectAsStateWithLifecycle()
    com.fetch.tv.ui.components.posteroptions.PosterOptionsHost(
        state = posterOptionsState,
        controller = viewModel.posterOptions,
        onNavigateToDetail = { id, type, addonBaseUrl ->
            // Go to details from the options menu hands over the backdrop too (#847).
            HeroBackdropState.update(viewModel.getCachedBackdrop(id, type))
            onNavigateToDetail(id, type, addonBaseUrl.takeIf { it.isNotBlank() })
        },
        extraActions = { target ->
            // "Play" beside Go to details, the menu's way to the Play/Pause shortcut (#856).
            if (quickPlayAllowed) {
                val addonBaseUrl = posterOptionsState.addonBaseUrl
                LibraryMenuButton(
                    text = stringResource(R.string.hero_play),
                    onClick = {
                        viewModel.posterOptions.dismiss()
                        val progress = inProgressItems?.firstOrNull { it.id == target.id }
                        if (tab == LibraryTab.IN_PROGRESS && progress != null && resumeInProgress(progress)) return@LibraryMenuButton
                        HeroBackdropState.update(viewModel.getCachedBackdrop(target.id, target.apiType))
                        onPlayTitle(target.id, target.apiType, addonBaseUrl.takeIf { it.isNotBlank() })
                    }
                )
            }
        }
    )
}

/**
 * What an empty saved grid says: a failed load isn't an empty library (#850), filters that hide
 * everything offer to clear them (#327), a signed-out provider offers to connect.
 */
private fun androidx.compose.foundation.lazy.grid.LazyGridScope.savedGridEmptyState(
    uiState: LibraryUiState,
    onRetry: () -> Unit,
    onClearFilters: () -> Unit,
    onNavigateToSearch: () -> Unit,
    onNavigateToTrackingSettings: () -> Unit
) {
    if (uiState.visibleItems.isNotEmpty()) return
    item(span = { GridItemSpan(maxLineSpan) }) {
        when {
            uiState.refreshFailed -> com.fetch.tv.ui.components.ErrorState(
                message = stringResource(R.string.library_error_refresh_failed),
                onRetry = onRetry,
                modifier = Modifier.height(LibraryEmptyStateHeight)
            )
            uiState.filtersHideAllItems -> EmptyScreenState(
                title = stringResource(R.string.library_empty_filtered_title),
                subtitle = stringResource(R.string.library_empty_filtered_subtitle),
                icon = Icons.Default.BookmarkBorder,
                height = LibraryEmptyStateHeight,
                modifier = Modifier.padding(bottom = FetchTheme.spacing.xxl),
                action = StateAction(stringResource(R.string.library_action_clear_filters), onClearFilters)
            )
            else -> {
                val typeKey = uiState.selectedTypeTab?.key?.lowercase()
                val selectedTypeLabel = when (typeKey) {
                    "movie" -> stringResource(R.string.library_empty_type_movies)
                    "series", "tv" -> stringResource(R.string.library_empty_type_series)
                    null, LibraryTypeTab.ALL_KEY -> stringResource(R.string.library_empty_type_items)
                    else -> localizedTypeLabel(typeKey).lowercase()
                }
                val mode = uiState.sourceMode
                val signedOut = !uiState.isTrackingAuthenticated &&
                    (mode == LibrarySourceMode.TRAKT || mode == LibrarySourceMode.SIMKL)
                val title = when {
                    signedOut && mode == LibrarySourceMode.TRAKT -> stringResource(R.string.library_empty_trakt_not_auth_title)
                    signedOut -> stringResource(R.string.library_empty_simkl_not_auth_title)
                    mode == LibrarySourceMode.SIMKL -> stringResource(R.string.library_empty_simkl_title, selectedTypeLabel)
                    mode == LibrarySourceMode.LOCAL -> stringResource(R.string.library_empty_local_title, selectedTypeLabel)
                    else -> stringResource(R.string.library_empty_trakt_title, selectedTypeLabel)
                }
                val subtitle = when {
                    signedOut && mode == LibrarySourceMode.TRAKT -> stringResource(R.string.library_empty_trakt_not_auth_subtitle)
                    signedOut -> stringResource(R.string.library_empty_simkl_not_auth_subtitle)
                    mode == LibrarySourceMode.SIMKL -> stringResource(R.string.library_empty_simkl_subtitle)
                    mode == LibrarySourceMode.LOCAL -> stringResource(R.string.library_empty_local_subtitle)
                    else -> stringResource(R.string.library_empty_trakt_subtitle)
                }
                EmptyScreenState(
                    title = title,
                    subtitle = subtitle,
                    icon = Icons.Default.BookmarkBorder,
                    height = LibraryEmptyStateHeight,
                    modifier = Modifier.padding(bottom = FetchTheme.spacing.xxl),
                    action = if (signedOut) {
                        val providerName = stringResource(
                            if (mode == LibrarySourceMode.SIMKL) R.string.simkl_name else R.string.trakt_name
                        )
                        StateAction(stringResource(R.string.library_action_connect_provider, providerName), onNavigateToTrackingSettings)
                    } else {
                        StateAction(stringResource(R.string.library_action_search_titles), onNavigateToSearch)
                    }
                )
            }
        }
    }
}

/** A Library section's name in the header's pill tabs (#850). */
@Composable
private fun libraryTabLabel(tab: LibraryTab): String = when (tab) {
    LibraryTab.WATCHLIST -> stringResource(R.string.library_tab_watchlist)
    LibraryTab.LISTS -> stringResource(R.string.library_tab_lists)
    LibraryTab.IN_PROGRESS -> stringResource(R.string.library_tab_in_progress)
    LibraryTab.HISTORY -> stringResource(R.string.library_tab_history)
    LibraryTab.UPCOMING -> stringResource(R.string.library_tab_upcoming)
    LibraryTab.STATS -> stringResource(R.string.library_open_stats)
}

/**
 * A header action as an icon that shows its name while focused, so the header's tabs fit beside
 * the actions instead of scrolling under them. [showLabel] keeps the name in view when it carries
 * state ("Syncing…", "Done"). Always names itself to TalkBack.
 */
@Composable
internal fun LibraryCompactButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    showLabel: Boolean = false
) {
    var focused by remember { mutableStateOf(false) }
    FetchButton(
        onClick = onClick,
        enabled = enabled,
        selected = selected,
        // The icon already says what the button does; a check in front of it would be noise.
        showSelectedCheck = false,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = label }
    ) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
        // The name appears in one frame, not by growing the button: these sit in rows that scroll
        // to the focused button, and a width animating under that scroll made the row jitter.
        if (focused || showLabel) {
            Spacer(modifier = Modifier.width(FetchTheme.spacing.sm))
            Text(label, maxLines = 1)
        }
    }
}

/** An extra entry in the Library's options menu, full width like the menu's own (#856). */
@Composable
private fun LibraryMenuButton(text: String, onClick: () -> Unit) {
    FetchButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(text)
    }
}

/**
 * The saved grid's filters, one short row (audit C3): Type, Sort, Show and Genre, then Ready to
 * play as a toggle of its own while anything is ready. The list itself is picked from the Lists
 * tab's tiles and selection from the header, so neither takes room here.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LibraryFiltersRow(
    uiState: LibraryUiState,
    upFocusRequester: FocusRequester,
    expandedPicker: String?,
    onExpandedChange: (String, Boolean) -> Unit,
    onSelectType: (LibraryTypeTab) -> Unit,
    onSelectSort: (LibrarySortOption) -> Unit,
    onSelectWatchedFilter: (LibraryWatchedFilter) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onToggleReady: () -> Unit
) {
    val allLabel = stringResource(R.string.library_type_all)
    val selectedTypeTab = uiState.selectedTypeTab
    val selectedTypeLabel = selectedTypeTab?.let {
        if (it.key == LibraryTypeTab.ALL_KEY) allLabel else localizedTypeLabel(it.key)
    } ?: allLabel
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusSafeHorizontalScroll(fadeEdges = true),
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        LibraryDropdownPicker(
            upFocusRequester = upFocusRequester,
            title = stringResource(R.string.library_filter_type),
            value = selectedTypeLabel,
            selectedValue = selectedTypeTab?.key,
            expanded = expandedPicker == "type",
            active = selectedTypeTab != null && selectedTypeTab.key != LibraryTypeTab.ALL_KEY,
            options = uiState.availableTypeTabs.map { LibraryOption(localizedTypeLabel(it.key), it.key, it.count) },
            onExpandedChange = { onExpandedChange("type", it) },
            onSelect = { option -> uiState.availableTypeTabs.firstOrNull { it.key == option.value }?.let(onSelectType) }
        )

        if (uiState.availableSortOptions.isNotEmpty()) {
            LibraryDropdownPicker(
                upFocusRequester = upFocusRequester,
                title = stringResource(R.string.library_filter_sort),
                value = stringResource(uiState.selectedSortOption.labelResId),
                selectedValue = uiState.selectedSortOption.key,
                expanded = expandedPicker == "sort",
                options = uiState.availableSortOptions.map { LibraryOption(stringResource(it.labelResId), it.key) },
                onExpandedChange = { onExpandedChange("sort", it) },
                onSelect = { option -> uiState.availableSortOptions.firstOrNull { it.key == option.value }?.let(onSelectSort) }
            )
        }

        LibraryDropdownPicker(
            upFocusRequester = upFocusRequester,
            title = stringResource(R.string.library_filter_watched),
            value = stringResource(uiState.selectedWatchedFilter.labelResId),
            selectedValue = uiState.selectedWatchedFilter.key,
            active = uiState.selectedWatchedFilter != LibraryWatchedFilter.ALL,
            expanded = expandedPicker == "watched",
            options = LibraryWatchedFilter.entries.map { LibraryOption(stringResource(it.labelResId), it.key) },
            onExpandedChange = { onExpandedChange("watched", it) },
            onSelect = { option -> LibraryWatchedFilter.entries.firstOrNull { it.key == option.value }?.let(onSelectWatchedFilter) }
        )

        if (uiState.availableGenres.isNotEmpty()) {
            val selectedGenre = uiState.selectedGenre
            LibraryDropdownPicker(
                upFocusRequester = upFocusRequester,
                title = stringResource(R.string.library_filter_genre),
                value = selectedGenre?.let { localizedGenreLabel(it) } ?: allLabel,
                selectedValue = selectedGenre ?: LibraryTypeTab.ALL_KEY,
                expanded = expandedPicker == "genre",
                active = selectedGenre != null,
                options = listOf(LibraryOption(allLabel, LibraryTypeTab.ALL_KEY)) + uiState.availableGenres.map {
                    LibraryOption(localizedGenreLabel(it.label), it.key, it.count)
                },
                onExpandedChange = { onExpandedChange("genre", it) },
                onSelect = { option -> onSelectGenre(if (option.value == LibraryTypeTab.ALL_KEY) null else option.value) }
            )
        }

        if (libraryReadyToggleShown(anythingReady = uiState.readyBestMatchKeys.isNotEmpty(), readyOnly = uiState.readyOnly)) {
            LibraryReadyChip(
                active = uiState.readyOnly,
                onClick = onToggleReady,
                modifier = Modifier.focusProperties { up = upFocusRequester }
            )
        }
    }
}

/**
 * Ready to play: one press shows only the titles whose Best match is saved and fresh, so Play
 * starts them at once; lit while on. Its own chip rather than a choice under Show, since it is
 * the Library's quickest answer to "what can I watch right now".
 */
@Composable
private fun LibraryReadyChip(
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    com.fetch.tv.ui.components.FetchChipSurface(
        selected = active,
        onClick = onClick,
        modifier = modifier
    ) { contentColor ->
        Row(
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.xs)
        ) {
            // The cards' ready dot, so the chip and the "● 4K DV" chips it keeps read as one thing.
            Box(
                modifier = Modifier
                    .size(FetchTheme.spacing.sm)
                    .background(com.fetch.tv.ui.theme.FetchContentColors.readyDot, androidx.compose.foundation.shape.CircleShape)
            )
            Text(
                text = stringResource(R.string.library_watched_filter_ready),
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}

/**
 * A Library filter: the shared [FetchFilterChip] (#851), whose choices open in a panel under it,
 * as on Discover and See all. Closing it puts focus back on the filter.
 */
@Composable
private fun LibraryDropdownPicker(
    modifier: Modifier = Modifier,
    upFocusRequester: FocusRequester? = null,
    title: String,
    value: String,
    selectedValue: String?,
    active: Boolean = false,
    expanded: Boolean,
    options: List<LibraryOption>,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (LibraryOption) -> Unit
) {
    FetchFilterChip(
        title = title,
        value = value,
        active = active,
        expanded = expanded,
        options = options.map { option ->
            FetchFilterOption(
                key = option.value,
                label = option.label,
                selected = option.value == selectedValue,
                count = option.count
            )
        },
        onExpandedChange = onExpandedChange,
        onSelect = { chosen -> options.firstOrNull { it.value == chosen.key }?.let(onSelect) },
        modifier = modifier,
        upFocusRequester = upFocusRequester
    )
}

private data class LibraryOption(
    val label: String,
    val value: String,
    /** How many titles the choice keeps, shown after it in the panel. */
    val count: Int? = null
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LibraryActionsRow(
    pending: Boolean,
    isSyncing: Boolean,
    showManageLists: Boolean,
    showRefresh: Boolean,
    onManageLists: () -> Unit,
    onUpcoming: () -> Unit,
    onRefresh: () -> Unit
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        if (showManageLists) {
            // Stays enabled through a sync, as Sync does, so focus on it isn't dropped when one
            // starts; a press while busy does nothing.
            FetchButton(
                onClick = { if (!pending && !isSyncing) onManageLists() }
            ) {
                Text(stringResource(R.string.library_manage_lists))
            }
        }
        // Upcoming opens the calendar page; Sync stays last.
        LibraryCompactButton(Icons.Default.CalendarMonth, stringResource(R.string.library_tab_upcoming), onUpcoming)
        if (showRefresh) {
            // Stays enabled while syncing so it keeps focus; the "Syncing…" label is the state cue
            // and a press during a sync does nothing.
            LibraryCompactButton(
                icon = Icons.Default.Sync,
                label = if (isSyncing) stringResource(R.string.library_syncing_btn) else stringResource(R.string.library_sync_btn),
                onClick = { if (!pending && !isSyncing) onRefresh() },
                showLabel = isSyncing
            )
        }
    }
}


@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ConfirmDeleteDialog(
    listTitle: String?,
    sourceMode: LibrarySourceMode,
    pending: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    val cancelFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { cancelFocusRequester.requestFocus() }
    }
    // Name the service the list is really deleted from; this used to say Trakt for every provider.
    val providerName = when (sourceMode) {
        LibrarySourceMode.TRAKT -> stringResource(R.string.trakt_name)
        LibrarySourceMode.SIMKL -> stringResource(R.string.simkl_name)
        LibrarySourceMode.MDBLIST -> stringResource(R.string.mdblist_name)
        LibrarySourceMode.FETCH_WEBSITE -> stringResource(R.string.website_name)
        LibrarySourceMode.LOCAL -> null
    }
    FetchDialog(
        onDismiss = onCancel,
        title = if (listTitle != null) {
            stringResource(R.string.library_delete_title_named, listTitle)
        } else {
            stringResource(R.string.library_delete_title)
        },
        subtitle = if (providerName != null) {
            stringResource(R.string.library_delete_subtitle_provider, providerName)
        } else {
            stringResource(R.string.library_delete_subtitle_local)
        },
        width = 420.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
        ) {
            // Cancel first and focused, so one stray OK press can't delete the list.
            FetchButton(
                onClick = onCancel,
                enabled = !pending,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(cancelFocusRequester)
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            FetchButton(
                onClick = onConfirm,
                enabled = !pending,
                modifier = Modifier.weight(1f),
                style = FetchButtonStyle.Destructive
            ) {
                Text(stringResource(R.string.library_list_delete))
            }
        }
    }
}
