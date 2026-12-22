@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.ui.theme.FetchTheme

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import com.fetch.tv.ui.theme.FetchMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.fetch.tv.BuildConfig
import com.fetch.tv.R
import com.fetch.tv.domain.settings.SettingsCatalogRow
import com.fetch.tv.domain.settings.SettingsGroup
import com.fetch.tv.domain.model.ExperienceMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.fetch.tv.data.local.PlayerSettings
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.fetch.tv.ui.util.dpadRepeatThrottle
import com.fetch.tv.ui.components.rememberSkeletonShimmer
import com.fetch.tv.ui.components.skeletonShimmer
import androidx.compose.ui.semantics.clearAndSetSemantics

internal data class SettingsSectionSpec(
    val category: SettingsCategory,
    val title: String,
    val icon: ImageVector? = null,
    @param:RawRes val rawIconRes: Int? = null
)

private const val SETTINGS_DETAIL_FOCUS_DELAY_MS = 120L
// The rail gets the same treatment as the options pane: bring the item into view, then keep
// asking for a short while as it settles.
private const val SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS = 200L

/**
 * Stands for "no attempt handed focus to the rail container". Attempts are numbered from one, so
 * this has to sit outside that range: at zero it matches the number the counter starts on, and the
 * first time the rail takes focus the mark reads as set and the restoration is skipped.
 */
private const val NO_RAIL_FALLBACK = -1L
private const val SETTINGS_TAB_FOCUS_SELECT_DELAY_MS = 140L
/** The pane's fade in when the page changes (#897), from the motion tokens' enter duration. */
private val SETTINGS_DETAIL_ANIM_IN_DURATION_MS = FetchMotion.tokens.durations.enter

// The focus window has two parts: SETTINGS_DETAIL_FOCUS_DELAY_MS before the first request, then
// this long retrying once per frame, so a category has both added together before focus falls
// back to a directional move. This part is taken from the enter animation so the two cannot
// drift apart, and is timed rather than counted in frames since a frame count assumes a
// refresh rate. The worst case wait before the fallback is SETTINGS_DETAIL_FOCUS_DELAY_MS plus
// this window, not this window alone.
private val SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS = SETTINGS_DETAIL_ANIM_IN_DURATION_MS

// How long a search result keeps looking for its row before settling for the page's first option.
// Longer than the window above, since a page that lists rows lazily has to be paged through first.
private const val SETTINGS_ROW_TARGET_WINDOW_MS = 1_000L

// Frames a page gets to compose and register the row before, with no lazy page searching for it,
// the row is taken to be missing.
private const val SETTINGS_ROW_TARGET_SETTLE_FRAMES = 3

private sealed interface ExperienceModeLoadState {
    data object Loading : ExperienceModeLoadState
    data class Loaded(val mode: ExperienceMode?) : ExperienceModeLoadState
}

/** A page's icon: a vector, or for a brand mark, a raw SVG. */
internal data class SettingsPageIcon(val icon: ImageVector? = null, @param:RawRes val rawIconRes: Int? = null)

/** The icon [category]'s rail entry and its preview-panel hero (#898) show. */
internal fun settingsPageIcon(category: SettingsCategory): SettingsPageIcon {
    if (category.page == null) return SettingsPageIcon(Icons.Default.Search)
    category.playbackPage?.let { return SettingsPageIcon(it.icon) }
    return when (category) {
        SettingsCategory.ACCOUNT -> SettingsPageIcon(Icons.Default.Person)
        SettingsCategory.PROFILES -> SettingsPageIcon(Icons.Default.People)
        SettingsCategory.CHECK_EVERYTHING -> SettingsPageIcon(Icons.Default.CheckCircle)
        SettingsCategory.PHONE -> SettingsPageIcon(Icons.Rounded.PhoneAndroid)
        SettingsCategory.APPEARANCE -> SettingsPageIcon(Icons.Default.Palette)
        SettingsCategory.LAYOUT -> SettingsPageIcon(Icons.Default.GridView)
        SettingsCategory.ADDONS -> SettingsPageIcon(Icons.Default.Extension)
        SettingsCategory.MEDIA_SERVERS -> SettingsPageIcon(Icons.Default.Explore)
        SettingsCategory.LIVE_TV -> SettingsPageIcon(Icons.Default.LiveTv)
        SettingsCategory.CUSTOMISE_HOME -> SettingsPageIcon(Icons.Default.Dashboard)
        SettingsCategory.PLAYBACK -> SettingsPageIcon(Icons.Rounded.PlayArrow)
        SettingsCategory.TRACKING -> SettingsPageIcon(Icons.Default.Sync)
        SettingsCategory.YOUTUBE -> SettingsPageIcon(rawIconRes = R.raw.youtube_logo)
        SettingsCategory.TMDB -> SettingsPageIcon(rawIconRes = R.raw.mdblist_tmdb)
        SettingsCategory.MDBLIST -> SettingsPageIcon(rawIconRes = R.raw.mdblist_logo)
        SettingsCategory.ANIME_SKIP -> SettingsPageIcon(Icons.Default.FastForward)
        SettingsCategory.ADVANCED -> SettingsPageIcon(Icons.Default.Build)
        SettingsCategory.ABOUT -> SettingsPageIcon(Icons.Default.Info)
        SettingsCategory.DEBUG -> SettingsPageIcon(Icons.Default.BugReport)
        // Each playback page is covered above.
        else -> error("No rail entry for $category")
    }
}

/** The icon the rail shows for [entry]: its page's, or while it stands for a hub of [hubPages], the hub's. */
internal fun settingsRailIcon(entry: SettingsCategory, hubPages: List<SettingsCategory>): SettingsPageIcon =
    if (hubPages.size >= 2 && entry.hub != null) SettingsPageIcon(Icons.Default.Star) else settingsPageIcon(entry)

@Composable
private fun settingsSectionSpec(category: SettingsCategory): SettingsSectionSpec {
    val icon = settingsPageIcon(category)
    val page = category.page
        ?: return SettingsSectionSpec(category, stringResource(R.string.settings_search_title), icon.icon)
    // Names come from the shared catalogue's pages (#899), so they match the desktop app's.
    val title = stringResource(tvSettingsPageTitles.getValue(page))
    return SettingsSectionSpec(category, title, icon.icon, icon.rawIconRes)
}

/**
 * How the rail names [entry]: as its own page, or, while it stands for a hub of [hubPages], as the
 * hub the catalogue names (Metadata).
 */
@Composable
private fun settingsRailSpec(entry: SettingsCategory, hubPages: List<SettingsCategory>): SettingsSectionSpec {
    val spec = settingsSectionSpec(entry)
    val hub = entry.hub
    if (hubPages.size < 2 || hub == null) return spec
    val icon = settingsRailIcon(entry, hubPages)
    return spec.copy(title = stringResource(tvSettingsPageTitles.getValue(hub)), icon = icon.icon, rawIconRes = icon.rawIconRes)
}

/** What a hub row, or a row opening a page below its own, says about the page it opens. */
@Composable
private fun settingsPageDescription(category: SettingsCategory): String? = when (category) {
    SettingsCategory.TMDB -> stringResource(R.string.tmdb_subtitle)
    SettingsCategory.MDBLIST -> stringResource(R.string.mdblist_subtitle)
    SettingsCategory.ANIME_SKIP -> stringResource(R.string.animeskip_subtitle)
    SettingsCategory.DEBUG -> stringResource(R.string.debug_subtitle)
    else -> null
}

@Composable
private fun settingsGroupTitle(group: SettingsGroup): String = stringResource(tvSettingsGroupTitles.getValue(group))

/** Where Settings › Customise Home's entries lead. */
data class CustomiseHomeActions(
    val openCustomiseHome: () -> Unit = {},
    val addFilterRow: () -> Unit = {},
    val addFolderRow: () -> Unit = {},
    val editFilterRows: () -> Unit = {},
    val editFolders: () -> Unit = {}
)

@Composable
internal fun SettingsScreen(
    showBuiltInHeader: Boolean = true,
    /** A page to open on arrival, such as Tracking from the Library's "Connect" button. */
    openPage: SettingsCategory? = null,
    onOpenPageHandled: () -> Unit = {},
    onNavigateToAddons: () -> Unit = {},
    customiseHomeActions: CustomiseHomeActions = CustomiseHomeActions(),
    onNavigateToManageProfiles: () -> Unit = {},
    onNavigateToStats: () -> Unit = {},
    onNavigateToPhoneHub: () -> Unit = {},
    profileViewModel: ProfileSettingsViewModel = hiltViewModel(),
    experienceModeViewModel: ExperienceModeSettingsViewModel = hiltViewModel(),
    playbackViewModel: PlaybackSettingsViewModel = hiltViewModel(),
    searchViewModel: SettingsSearchViewModel = hiltViewModel(),
    changedViewModel: SettingsChangedViewModel = hiltViewModel()
) {
    val isPrimaryProfileActive by profileViewModel.isPrimaryProfileActive.collectAsStateWithLifecycle()
    val experienceModeState by remember(experienceModeViewModel) {
        experienceModeViewModel.mode.map<ExperienceMode?, ExperienceModeLoadState> {
            ExperienceModeLoadState.Loaded(it)
        }
    }.collectAsStateWithLifecycle(initialValue = ExperienceModeLoadState.Loading)
    val loadedExperienceMode = (experienceModeState as? ExperienceModeLoadState.Loaded)?.mode
    val experienceModeLoaded = experienceModeState is ExperienceModeLoadState.Loaded
    // Which playback sections the rail lists depends on the player engine, so it waits for the
    // player settings too rather than showing the defaults' sections and then changing under the user.
    val playbackSections by remember(playbackViewModel) {
        playbackViewModel.playerSettings
            .map<PlayerSettings, List<PlaybackSection>?> { visiblePlaybackSections(it) }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null)
    val loadedPlaybackSections = playbackSections

    if (!experienceModeLoaded || loadedPlaybackSections == null) {
        SettingsLoadingSkeleton()
        return
    }

    val isEssentialMode = loadedExperienceMode == ExperienceMode.ESSENTIAL

    val visibleCategories = remember(isPrimaryProfileActive, isEssentialMode, loadedPlaybackSections) {
        visibleSettingsCategories(
            isPrimaryProfile = isPrimaryProfileActive,
            isEssentialMode = isEssentialMode,
            isDebugBuild = BuildConfig.IS_DEBUG_BUILD,
            isYouTubeAvailable = true,
            playbackSections = loadedPlaybackSections
        )
    }
    // The rail lists one entry per page, except that a tab set shares one; the pane picks between
    // its pages with tabs.
    val railCategories = remember(visibleCategories) { visibleCategories.settingsRailEntries() }
    val visibleSections = railCategories.map { category ->
        settingsRailSpec(category, visibleCategories.hubPagesOf(category))
    }
    val searchIndex = remember(isEssentialMode, loadedPlaybackSections) {
        if (isEssentialMode) {
            essentialSettingsSearchRows
        } else {
            settingsSearchRows.withoutPlaybackSections(PlaybackSection.entries - loadedPlaybackSections.toSet())
        }
    }

    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    var selectedCategory by rememberSaveable {
        mutableStateOf(
            visibleSections.firstOrNull()?.category ?: SettingsCategory.APPEARANCE
        )
    }
    // The pages drilled into below the selected entry (#896): a hub's page, a page opened from a
    // row on another (Anime Skip from Player), by name. Empty for the entry's own page or hub.
    val drillIn = rememberSettingsDrillInState()
    val selectedHubPages = visibleCategories.hubPagesOf(selectedCategory)
    // Shows [page] under its rail entry: the entry selected and the levels between them opened.
    val openPageUnderEntry: (SettingsCategory) -> Unit = { page ->
        drillIn.showOnly(visibleCategories.drillInPathTo(page).map { it.name })
    }
    // Hoisted so a query typed on the phone hub can be put in the search field.
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchChangedOnly by rememberSaveable { mutableStateOf(false) }
    // Whether the rail's search field is taking typing, rather than just holding focus.
    var railSearchEditing by remember { mutableStateOf(false) }
    val changedSettings by changedViewModel.changedSettings.collectAsStateWithLifecycle()
    val previewState = remember { SettingsPreviewState() }
    val phoneSearchQuery by searchViewModel.pendingPhoneQuery.collectAsStateWithLifecycle()
    LaunchedEffect(phoneSearchQuery) {
        if (phoneSearchQuery == null) return@LaunchedEffect
        val query = searchViewModel.consumePhoneQuery() ?: return@LaunchedEffect
        searchQuery = query
        // A level left open under another entry must not stay on screen under Search.
        drillIn.showOnly(emptyList())
        selectedCategory = SettingsCategory.SEARCH
    }
    val railFocusRequesters = remember(visibleSections) {
        visibleSections.associate { it.category to FocusRequester() }
    }
    val contentFocusRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    val railContainerFocusRequester = remember { FocusRequester() }
    var pendingContentFocusCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    // The row a search result is opening its page on, until focus has gone to it or given up.
    var rowTarget by remember { mutableStateOf<SettingsRowTarget?>(null) }
    var pendingContentFocusRequestId by remember { mutableLongStateOf(0L) }
    // Saveable so it survives a trip out to one of the screens a category opens. The pane bounces
    // focus back to the rail whenever it gains focus while this is false, so a plain remember made
    // every return from those screens land on the rail rather than where the user had been.
    var allowDetailAutofocus by rememberSaveable { mutableStateOf(false) }
    var detailHasFocus by remember { mutableStateOf(false) }
    // The rail item that last had focus. Not the same as the selected category: an external
    // category such as account sign-in never becomes the selected one, and moving along the rail without
    // opening anything does not change it either. Saveable so returning from the sidebar, or from
    // a screen a category opened, comes back to the item the user left from.
    var railFocusCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val railFocusCategory = railFocusCategoryName
        ?.let { name -> SettingsCategory.entries.firstOrNull { it.name == name } }
        // The name surviving is not enough. Which categories the rail shows depends on the profile
        // and on essential mode, so the one that was left can be gone by the time it is returned
        // to. Restoring to it would spend the whole retry window on an item that is not there.
        ?.takeIf { category -> visibleSections.any { it.category == category } }
        ?: selectedCategory
    val railListState = rememberLazyListState()
    val railScope = rememberCoroutineScope()

    // The rail is a lazy list, so an item that has scrolled out of view has no attached requester
    // and cannot take focus. Bring it back into view first, then ask, retrying while it composes.
    // Without this, restoring to a scrolled out item silently failed and focus was left to the
    // geometric search, which is how coming back from the sidebar landed on the wrong item.
    var railHadFocus by remember { mutableStateOf(false) }
    var railFocusJob by remember { mutableStateOf<Job?>(null) }
    // The attempt whose fallback handed focus to the rail container, or 0. The container gaining
    // focus is what triggers a restoration, so without this the fallback asks for the same
    // unavailable item again instead of ending the attempt. Numbered rather than a flag so a
    // newer attempt cannot inherit an older one's mark.
    var railFallbackAttempt by remember { mutableLongStateOf(NO_RAIL_FALLBACK) }
    // The category an attempt is currently working towards, so that item can end the attempt when
    // it takes focus by any route. Only that item: cancelling on any other is how an earlier
    // version let the rail's own choice of child kill a restoration and drift away from the user.
    var railRestoringCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    // Identifies an attempt. Cancellation is cooperative, so a stopped attempt can still run as
    // far as its next suspension point, and without this its cleanup would clear state belonging
    // to the attempt that replaced it.
    var railFocusAttempt by remember { mutableLongStateOf(0L) }
    val focusRailCategory: (SettingsCategory) -> Unit = { category ->
        railFocusJob?.cancel()
        railFocusJob = null
        // Cleared here, not only by the attempt that set it. A cancelled attempt is forbidden from
        // clearing it once the number has moved on, and an attempt that lands straight away never
        // sets one, so without this a target could outlive every attempt behind it.
        railRestoringCategory = null
        railFocusAttempt += 1L
        val attempt = railFocusAttempt
        // Try straight away first, without a coroutine: a suspension point before the request
        // leaves a gap for the rail to settle on a child of its own, and that child then records
        // itself as the item to come back to.
        //
        // The rail's own focusRestorer covers the ordinary case, where the item being returned to
        // is still composed and is the one the rail last had focus on. This is for what it cannot
        // do: a target that is off screen and so has no node to restore to, and a target that is
        // not the child the rail last held, such as the category a Back press names. Only those
        // reach the scroll and retry below.
        val landed = railFocusRequesters[category]
            ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
        if (!landed) {
            // Set before launching, so the attempt advertises its target from the start.
            railRestoringCategory = category
            railFocusJob = railScope.launch {
                try {
                    val index = visibleSections.indexOfFirst { it.category == category }
                    // Only when it is not on screen at all. An item that is even partly on screen
                    // can usually take focus as it is, and scrollToItem would drag it to the start
                    // of the viewport and move the whole rail under the user for nothing.
                    // Visibility is not the same as having an attached requester, which is what
                    // the retry below is for.
                    if (index >= 0 && !railListState.isItemVisible(index)) {
                        // Bare runCatching on purpose: a newer scroll interrupts this one with a
                        // CancellationException while this job carries on, and the focus retry below
                        // must still run. runSuspendCatching would end the attempt there.
                        runCatching { railListState.scrollToItem(index) }
                    }
                    val deadline =
                        System.nanoTime() + SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS * 1_000_000L
                    var focused = false
                    while (!focused && attempt == railFocusAttempt && System.nanoTime() < deadline) {
                        focused = railFocusRequesters[category]
                            ?.let { runSuspendCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                        if (!focused) withFrameNanos { }
                    }
                    // Only when the rail does not already hold focus. If it does, focus is
                    // somewhere sensible in it already, and asking the container again would
                    // neither move anything nor produce the transition that clears the mark.
                    if (!focused && !railHadFocus && attempt == railFocusAttempt) {
                        val handedOver = runSuspendCatching {
                            railContainerFocusRequester.requestFocus()
                        }.getOrDefault(false)
                        if (handedOver) railFallbackAttempt = attempt
                    }
                } finally {
                    // Also on cancellation, so a stopped attempt does not leave its target or its
                    // job behind, and only if this is still the current attempt.
                    if (attempt == railFocusAttempt) {
                        railRestoringCategory = null
                        railFocusJob = null
                    }
                }
            }
        }
    }

    // Back inside the options pane returns to the category rail before it leaves settings, the
    // way back inside a row returns to the start of that row. Anything the pane declares itself,
    // such as the integrations sub sections, composes later and so is asked first.
    BackHandler(enabled = detailHasFocus) {
        // Cleared up front rather than after the request. The rail reports its own focus a frame
        // later, and until it does a second quick press would be consumed here again instead of
        // leaving settings. The result of the request is deliberately not read: either way this
        // press was the step back, and with the flag already cleared the next one carries on out.
        detailHasFocus = false
        focusRailCategory(railFocusCategory)
    }

    val focusManager = LocalFocusManager.current

    LaunchedEffect(visibleSections) {
        if (visibleSections.none { it.category == selectedCategory }) {
            selectedCategory = visibleSections.firstOrNull()?.category ?: SettingsCategory.APPEARANCE
        }
    }

    // A page another screen asked for (Library's "Connect" opens Tracking). Selected before the
    // rail is offered focus below, and named as the rail item to return to, so neither the rail's
    // first item nor Back can select another page in its place.
    LaunchedEffect(openPage) {
        val page = openPage ?: return@LaunchedEffect
        if (page in visibleCategories) {
            val entry = visibleCategories.railEntryFor(page)
            if (visibleSections.any { it.category == entry }) {
                selectedCategory = entry
                openPageUnderEntry(page)
                railFocusCategoryName = entry.name
                rowTarget = null
                allowDetailAutofocus = true
                pendingContentFocusCategory = entry
                pendingContentFocusRequestId += 1L
            }
        }
        onOpenPageHandled()
    }

    // Switching experience mode replaces the page the switch was on, taking the focused row with
    // it; ask for the new page's entry target, as entering a page does (#887).
    var lastEssentialMode by remember { mutableStateOf(isEssentialMode) }
    LaunchedEffect(isEssentialMode) {
        if (lastEssentialMode == isEssentialMode) return@LaunchedEffect
        lastEssentialMode = isEssentialMode
        allowDetailAutofocus = true
        pendingContentFocusCategory = selectedCategory
        pendingContentFocusRequestId += 1L
    }

    LaunchedEffect(Unit) {
        // Categories such as addons open a destination of their own, so Settings leaves
        // composition and comes back with nothing asking for the options pane: the rail is simply
        // the first thing able to take focus. Landing there loses the user's place for a trip they
        // did not take through the rail. The saved flag says the pane was where they were, so aim
        // for it and leave the rail to the case where it really was the last thing focused.
        if (openPage != null) {
            // The effect above sends focus to the requested page; the rail stays out of it.
        } else if (allowDetailAutofocus) {
            pendingContentFocusCategory = selectedCategory
            pendingContentFocusRequestId += 1L
        } else {
            runCatching { railContainerFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(pendingContentFocusRequestId) {
        val category = pendingContentFocusCategory ?: return@LaunchedEffect
        delay(SETTINGS_DETAIL_FOCUS_DELAY_MS)
        // Asked once per frame until the pane takes focus or the window closes, rather than
        // betting on one fixed delay. The pane is not always laid out when the delay expires,
        // and the fallback below moves by direction, which lands wherever is nearest the rail
        // row the user came from, usually the middle of the options.
        suspend fun requestWithin(windowMs: Long, requester: () -> FocusRequester?): Boolean {
            val deadline = System.nanoTime() + windowMs * 1_000_000L
            while (System.nanoTime() < deadline) {
                val requested = requester()
                    ?.let { runSuspendCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                if (requested) return true
                withFrameNanos { }
            }
            return false
        }
        // A search result goes to its row first. The page's first option is the fallback, for a
        // row the page does not show right now, such as one that only appears for another engine.
        // The target names a page, which can be one of the tabs this rail entry opens.
        val target = rowTarget?.takeIf { visibleCategories.railEntryFor(it.category) == category }
        var requested = false
        if (target != null) {
            // Ends early once the page says it has no such row. A page that composes all its rows
            // at once has registered the row within a frame or two, and only a lazy page that is
            // still paging through says it is searching, so the full window is only spent there.
            val deadline = System.nanoTime() + SETTINGS_ROW_TARGET_WINDOW_MS * 1_000_000L
            var frames = 0
            while (!requested && !target.noRow && System.nanoTime() < deadline) {
                requested = target.requester
                    ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                if (requested) break
                if (frames >= SETTINGS_ROW_TARGET_SETTLE_FRAMES && !target.searching) break
                withFrameNanos { }
                frames++
            }
        }
        if (target != null && rowTarget === target) rowTarget = null
        if (!requested) {
            requested = requestWithin(SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS.toLong()) { contentFocusRequesters[category] }
        }
        if (!requested) {
            focusManager.moveFocus(FocusDirection.Right)
        }
        pendingContentFocusCategory = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Background)
            .padding(
                // The TV safe area on every edge.
                start = FetchTheme.spacing.screen.horizontal,
                end = FetchTheme.spacing.screen.horizontal,
                top = if (showBuiltInHeader) FetchTheme.spacing.screen.vertical else 68.dp,
                bottom = FetchTheme.spacing.screen.vertical
            )
    ) {
        SettingsWorkspaceSurface(
            modifier = Modifier
                .fillMaxSize()
        ) {

            val onSectionClick: (SettingsSectionSpec) -> Unit = { section ->
                allowDetailAutofocus = true
                if (selectedCategory != section.category) drillIn.showOnly(emptyList())
                selectedCategory = section.category
                pendingContentFocusCategory = section.category
                pendingContentFocusRequestId += 1L
            }

            var focusedTabCategory by remember { mutableStateOf<SettingsCategory?>(null) }
            var lastRailFocusChangeMs by remember { mutableLongStateOf(0L) }
            val selectFocusedTab: (SettingsCategory) -> Unit = { category ->
                if (selectedCategory != category) {
                    allowDetailAutofocus = false
                    rowTarget = null
                    drillIn.showOnly(emptyList())
                    selectedCategory = category
                }
            }

            LaunchedEffect(focusedTabCategory) {
                val category = focusedTabCategory ?: return@LaunchedEffect
                val now = android.os.SystemClock.uptimeMillis()
                val msSinceLast = now - lastRailFocusChangeMs
                lastRailFocusChangeMs = now
                if (msSinceLast > SETTINGS_TAB_FOCUS_SELECT_DELAY_MS) {
                    selectFocusedTab(category)
                } else {
                    delay(SETTINGS_TAB_FOCUS_SELECT_DELAY_MS)
                    selectFocusedTab(category)
                }
            }

        Row(
            // Paces held keys like every other list. Gate-only: the rail and pane keep their own
            // Left/Right handling and focus restoration.
            modifier = Modifier.fillMaxSize().dpadRepeatThrottle(moveFocusOnRepeat = false),
            horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
        ) {
            Box(
                modifier = Modifier
                    .width(FetchTheme.sizes.settings.railWidth)
                    .fillMaxHeight()
            ) {
                LazyColumn(
                    state = railListState,
                    modifier = Modifier
                        .focusRequester(railContainerFocusRequester)
                        // Lets the rail resolve its own focus enter to the item that was on it when
                        // it last lost focus. Without this the enter is resolved by stepping on from
                        // whatever holds focus, which lands an item further along and drags the rail
                        // with it. It agrees with focusRailCategory rather than competing with it:
                        // both name the item the rail was left on. It cannot restore an item that is
                        // no longer composed, which is what the retry there is for.
                        .focusRestorer()
                        .fillMaxSize()
                        .onFocusChanged { state ->
                            val justGainedFocus = !railHadFocus && state.hasFocus
                            railHadFocus = state.hasFocus
                            if (justGainedFocus) {
                                if (railFallbackAttempt == railFocusAttempt) {
                                    railFallbackAttempt = NO_RAIL_FALLBACK
                                } else {
                                    focusRailCategory(railFocusCategory)
                                }
                            }
                        }
                        .onPreviewKeyEvent { event ->
                            // The user moving is the one signal that is unambiguously theirs,
                            // unlike a focus change, which the rail also produces on its own.
                            // Stop a restoration still retrying.
                            // Typing in the search field keeps its arrows for the text.
                            if (railSearchEditing) return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown && event.key.isDirection()) {
                                // Retired by number as well as cancelled. The loops check the
                                // attempt number rather than isActive, so bumping it is what
                                // actually stops them; the cancel is just the quicker of the
                                // two.
                                railFocusAttempt += 1L
                                railFocusJob?.cancel()
                                railFocusJob = null
                                railRestoringCategory = null
                            }
                            val toDetailKey = if (isRtl) Key.DirectionLeft else Key.DirectionRight
                            if (event.type == KeyEventType.KeyDown && event.key == toDetailKey) {
                                val pendingSection = focusedTabCategory
                                    ?.takeIf { it != selectedCategory || !allowDetailAutofocus }
                                    ?.let { category -> visibleSections.firstOrNull { it.category == category } }
                                if (pendingSection != null) {
                                    rowTarget = null
                                    onSectionClick(pendingSection)
                                    true
                                } else {
                                    allowDetailAutofocus = true
                                    false
                                }
                            } else {
                                false
                            }
                        },
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm, Alignment.CenterVertically)
                ) {
                    itemsIndexed(
                        items = visibleSections,
                        key = { _, section -> section.category }
                    ) { index, section ->
                        Column {
                            if (railCategories.startsNewGroup(index)) {
                                section.category.group?.let { group ->
                                    SettingsRailHeading(
                                        text = settingsGroupTitle(group),
                                        first = index == railCategories.indexOfFirst { it.group != null }
                                    )
                                }
                            }
                            val onRailItemFocused = {
                                val restoringTo = railRestoringCategory
                                if (section.category == restoringTo) {
                                    // Cleared here rather than waiting for the attempt to
                                    // reach its next suspension point. The attempt is left
                                    // running: it ends on its own once the request lands, and
                                    // a directional press stops it early.
                                    railRestoringCategory = null
                                    railFocusCategoryName = section.category.name
                                } else if (restoringTo == null) {
                                    railFocusCategoryName = section.category.name
                                }
                                focusedTabCategory = section.category
                            }
                            // Search leads the rail as a field (#899): its results show in the pane.
                            if (section.category == SettingsCategory.SEARCH) {
                                SettingsRailSearchField(
                                    query = searchQuery,
                                    onQueryChange = { searchQuery = it },
                                    onFocused = onRailItemFocused,
                                    onEditingChange = { railSearchEditing = it },
                                    onImeAction = {
                                        rowTarget = null
                                        onSectionClick(section)
                                    },
                                    focusRequester = railFocusRequesters[section.category],
                                    modifier = Modifier.padding(bottom = FetchTheme.spacing.sm)
                                )
                            } else SettingsRailButton(
                                onFocused = onRailItemFocused,
                                title = section.title,
                                icon = section.icon,
                                rawIconRes = section.rawIconRes,
                                isSelected = selectedCategory == section.category,
                                focusRequester = railFocusRequesters[section.category],
                                onClick = {
                                    rowTarget = null
                                    onSectionClick(section)
                                },
                                suppressSelectedVisual = railHadFocus
                                    && focusedTabCategory != null
                                    && focusedTabCategory != section.category
                            )
                        }
                    }
                }
                SettingsVerticalScrollIndicators(state = railListState)
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .onKeyEvent { event ->
                        val toRailKey = if (isRtl) Key.DirectionRight else Key.DirectionLeft
                        if (event.type == KeyEventType.KeyDown && event.key == toRailKey) {
                            val movedLeft = focusManager.moveFocus(if (isRtl) FocusDirection.Right else FocusDirection.Left)
                            if (!movedLeft) {
                                allowDetailAutofocus = false
                                focusRailCategory(railFocusCategory)
                            }
                            true
                        } else {
                            false
                        }
                    }
                    .onFocusChanged { state ->
                        detailHasFocus = state.hasFocus
                        if (state.hasFocus && !allowDetailAutofocus) {
                            focusRailCategory(railFocusCategory)
                        }
                    }
            ) {
                val entrySection = visibleSections.firstOrNull { it.category == selectedCategory }
                val entryTitle = entrySection?.title.orEmpty()
                // The hero wears the rail entry's own icon.
                val entryIcon = settingsRailIcon(selectedCategory, selectedHubPages)
                // The panel beside the list (#898): the focused row in full, or the page's hero.
                SettingsPreviewLayout(
                    state = previewState,
                    panel = { panelModifier ->
                        SettingsPreviewPanel(
                            state = previewState,
                            paneFocused = detailHasFocus,
                            entryTitle = entryTitle,
                            entryIcon = entryIcon.icon,
                            entryRawIcon = entryIcon.rawIconRes,
                            tracked = changedViewModel.trackedSettings,
                            changed = changedSettings,
                            modifier = panelModifier
                        )
                    }
                ) {
                CompositionLocalProvider(
                    // Offered to the levels of this entry; each level keeps it only for its own page.
                    LocalSettingsRowTarget provides rowTarget?.takeIf {
                        visibleCategories.railEntryFor(it.category) == selectedCategory
                    },
                    LocalSettingsPaneFocused provides detailHasFocus,
                    LocalSettingsPreview provides previewState
                ) {
                    // Keyed so each entry starts at its top rather than at the last one's scroll position.
                    key(selectedCategory) {
                    SettingsPaneFade(selectedCategory) {
                    SettingsDrillInHost(
                        state = drillIn,
                        rootTitle = entryTitle,
                        titleFor = { name ->
                            SettingsCategory.entries.firstOrNull { it.name == name }
                                ?.let { settingsSectionSpec(it).title }
                                ?: name
                        },
                        // The rail entry's requester, given to whichever level is showing, and only
                        // when the pane was entered on purpose; otherwise moving along the rail
                        // would pull focus in.
                        entryFocusRequester = if (allowDetailAutofocus) contentFocusRequesters[selectedCategory] else null
                    ) { key, levelFocusRequester ->
                        val page = key?.let { name -> SettingsCategory.entries.firstOrNull { it.name == name } }
                            ?: selectedCategory.takeIf { selectedHubPages.isEmpty() }
                        if (page == null) {
                            SettingsHubContent(
                                title = entryTitle,
                                pages = selectedHubPages,
                                initialFocusRequester = levelFocusRequester
                            )
                        } else CompositionLocalProvider(
                            LocalSettingsRowTarget provides LocalSettingsRowTarget.current?.takeIf { it.category == page },
                            LocalSettingsChildPages provides visibleCategories.childPagesOf(page),
                            LocalSettingsPreviewPage provides page
                        ) {
                    SettingsPageContent(
                        page = page,
                        pageFocusRequester = levelFocusRequester,
                        isEssentialMode = isEssentialMode,
                        experienceModeViewModel = experienceModeViewModel,
                        visibleCategories = visibleCategories,
                        searchIndex = searchIndex,
                        searchQuery = searchQuery,
                        searchChangedOnly = searchChangedOnly,
                        onSearchChangedOnlyChange = { searchChangedOnly = it },
                        changedSettings = changedSettings,
                        onOpenSearchResult = { result ->
                            // A result can be on a page below its rail entry: open the entry and the
                            // levels down to that page.
                            val entry = visibleCategories.railEntryFor(result.category)
                            visibleSections.firstOrNull { it.category == entry }?.let { section ->
                                rowTarget = SettingsRowTarget(result.category, result.title)
                                onSectionClick(section)
                                openPageUnderEntry(result.category)
                            }
                        },
                        onOpenPage = { target ->
                            val entry = visibleCategories.railEntryFor(target)
                            visibleSections.firstOrNull { it.category == entry }?.let { section ->
                                onSectionClick(section)
                                openPageUnderEntry(target)
                            }
                        },
                        onNavigateToManageProfiles = onNavigateToManageProfiles,
                        onNavigateToStats = onNavigateToStats,
                        onNavigateToAddons = onNavigateToAddons,
                        customiseHomeActions = customiseHomeActions,
                        onNavigateToPhoneHub = onNavigateToPhoneHub
                    )
                        }
                    }
                    }
                    }
                }
                }
            }
            }
        }
    }
}

/**
 * A hub's page (#896): one drill-in row per page it holds, each with what the page is for. The row
 * opens the page in the pane, under a breadcrumb back to the hub.
 */
@Composable
private fun SettingsHubContent(
    title: String,
    pages: List<SettingsCategory>,
    initialFocusRequester: FocusRequester?
) {
    SettingsPage(
        title = title,
        subtitle = stringResource(R.string.settings_hub_subtitle),
        initialFocusRequester = initialFocusRequester
    ) {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            pages.forEach { page ->
                val spec = settingsSectionSpec(page)
                SettingsDrillInRow(
                    key = page.name,
                    title = spec.title,
                    summary = null,
                    subtitle = settingsPageDescription(page),
                    icon = spec.icon,
                    rawIconRes = spec.rawIconRes
                )
            }
        }
    }
}

/**
 * Rows on a page that open the pages below it ([SettingsCategory.parentPage]), such as Anime Skip
 * from Player. Pages place these where they belong among their own rows.
 */
@Composable
internal fun SettingsChildPageRows(modifier: Modifier = Modifier) {
    LocalSettingsChildPages.current.forEach { child ->
        val spec = settingsSectionSpec(child)
        SettingsDrillInRow(
            key = child.name,
            title = spec.title,
            summary = null,
            subtitle = settingsPageDescription(child),
            icon = spec.icon,
            rawIconRes = spec.rawIconRes,
            modifier = modifier
        )
    }
}

/**
 * Fades a page in as it replaces the last one (#897), so moving along the rail, which selects on
 * focus, no longer flashes whole pages in and out. Only the new page is drawn, so the old one never
 * holds focus or rows a search is looking for, and only its alpha changes, so focus can land on it
 * at once. Reduce motion shows it straight away.
 */
@Composable
private fun SettingsPaneFade(page: SettingsCategory, content: @Composable () -> Unit) {
    val fullMotion = FetchTheme.fullMotion
    val alpha = remember(page) { Animatable(if (fullMotion) 0f else 1f) }
    LaunchedEffect(page) {
        alpha.animateTo(1f, tween(SETTINGS_DETAIL_ANIM_IN_DURATION_MS, easing = FetchMotion.tokens.easings.out))
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha.value }
    ) {
        content()
    }
}

@Composable
private fun SettingsPageContent(
    page: SettingsCategory,
    pageFocusRequester: FocusRequester?,
    isEssentialMode: Boolean,
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    visibleCategories: List<SettingsCategory>,
    searchIndex: Map<SettingsCategory, List<SettingsCatalogRow>>,
    searchQuery: String,
    searchChangedOnly: Boolean,
    onSearchChangedOnlyChange: (Boolean) -> Unit,
    changedSettings: Set<SettingsSearchKey>,
    onOpenSearchResult: (SettingsSearchEntry) -> Unit,
    /** Opens another Settings page, as a row's next step (Check everything → Account). */
    onOpenPage: (SettingsCategory) -> Unit,
    onNavigateToManageProfiles: () -> Unit,
    onNavigateToStats: () -> Unit,
    onNavigateToAddons: () -> Unit,
    customiseHomeActions: CustomiseHomeActions,
    onNavigateToPhoneHub: () -> Unit
) {
    val playbackPage = page.playbackPage
    if (playbackPage != null) {
        PlaybackSettingsContent(
            initialFocusRequester = pageFocusRequester,
            page = playbackPage
        )
        return
    }
    when (page) {
        SettingsCategory.PROFILES -> ProfileSettingsContent(
            onManageProfiles = onNavigateToManageProfiles,
            onOpenStats = onNavigateToStats,
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.CHECK_EVERYTHING -> CheckEverythingContent(
            onNavigateToAddons = onNavigateToAddons,
            // Account is the main profile's page: another profile is told to switch instead.
            onOpenAccount = if (SettingsCategory.ACCOUNT in visibleCategories) {
                { onOpenPage(SettingsCategory.ACCOUNT) }
            } else {
                null
            },
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.PHONE -> com.fetch.tv.ui.screens.phone.PhoneHubSettingsContent(
            onOpen = onNavigateToPhoneHub,
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.APPEARANCE -> ThemeSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        SettingsCategory.LAYOUT -> LayoutSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        // Essential mode's single playback page; advanced mode has the PlaybackPage pages above.
        SettingsCategory.PLAYBACK -> EssentialPlaybackSettingsContent(
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.ADVANCED -> if (isEssentialMode) {
            EssentialAdvancedSettingsContent(
                experienceModeViewModel = experienceModeViewModel,
                initialFocusRequester = pageFocusRequester
            )
        } else {
            AdvancedSettingsContent(
                initialFocusRequester = pageFocusRequester,
                experienceModeViewModel = experienceModeViewModel
            )
        }
        SettingsCategory.SEARCH -> SettingsSearchContent(
            visibleCategories = visibleCategories,
            index = searchIndex,
            query = searchQuery,
            changedOnly = searchChangedOnly,
            onChangedOnlyChange = onSearchChangedOnlyChange,
            changedSettings = changedSettings,
            pageTitle = { settingsSectionSpec(it).title },
            groupTitle = { settingsGroupTitle(it) },
            onOpen = onOpenSearchResult,
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.TRACKING -> TrackingSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        SettingsCategory.YOUTUBE -> YouTubeSettingsContent(initialFocusRequester = pageFocusRequester)
        SettingsCategory.TMDB -> TmdbSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        SettingsCategory.MDBLIST -> MDBListSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        SettingsCategory.ANIME_SKIP -> AnimeSkipSettingsContent(initialFocusRequester = pageFocusRequester)
        SettingsCategory.ABOUT -> AboutSettingsContent(
            initialFocusRequester = pageFocusRequester,
            essentialMode = isEssentialMode
        )
        SettingsCategory.ADDONS -> AddonsSettingsContent(
            onNavigateToAddons = onNavigateToAddons,
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.CUSTOMISE_HOME -> CustomiseHomeSettingsContent(
            onOpenCustomiseHome = customiseHomeActions.openCustomiseHome,
            onAddCatalogRow = onNavigateToAddons,
            onAddFilterRow = customiseHomeActions.addFilterRow,
            onAddFolderRow = customiseHomeActions.addFolderRow,
            onEditFilterRows = customiseHomeActions.editFilterRows,
            onEditFolders = customiseHomeActions.editFolders,
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.MEDIA_SERVERS -> ContentDiscoverySettingsContent(
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.LIVE_TV -> LiveTvSettingsContent(initialFocusRequester = pageFocusRequester)
        SettingsCategory.ACCOUNT -> AccountSettingsInline(
            initialFocusRequester = pageFocusRequester
        )
        SettingsCategory.DEBUG -> DebugSettingsContent(initialFocusRequester = pageFocusRequester)
        else -> Unit
    }
}

@Composable
private fun EssentialAdvancedSettingsContent(
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    initialFocusRequester: FocusRequester?
) {
    var showConfirmation by remember { mutableStateOf(false) }

    SettingsPage(
        title = stringResource(R.string.settings_advanced),
        subtitle = stringResource(R.string.experience_mode_switch_to_advanced_header_subtitle)
    ) {
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.experience_mode_switch_to_advanced),
                subtitle = stringResource(R.string.experience_mode_switch_to_advanced_subtitle),
                value = stringResource(R.string.experience_mode_essential),
                onClick = { showConfirmation = true },
                modifier = if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                }
            )
        }
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            ConfirmExitToggleRow()
        }
    }

    if (showConfirmation) {
        ExperienceModeConfirmationDialog(
            targetMode = ExperienceMode.ADVANCED,
            onConfirm = { experienceModeViewModel.setMode(ExperienceMode.ADVANCED) },
            onDismiss = { showConfirmation = false }
        )
    }
}

@Composable
private fun AccountSettingsInline(
    initialFocusRequester: FocusRequester?
) {
    com.fetch.tv.ui.screens.account.AccountSettingsContent(initialFocusRequester = initialFocusRequester)
}

/**
 * Whether the item at [index] is on screen at all. Used to decide whether the rail has to be
 * scrolled before an item can be reached, not whether the item can take focus: being listed here
 * does not promise an attached requester, which is what the retry after the scroll is for.
 */
private fun LazyListState.isItemVisible(index: Int): Boolean =
    layoutInfo.visibleItemsInfo.any { it.index == index }

/** Whether [this] is one of the directional keys, so a press of it means the user is moving. */
private fun Key.isDirection(): Boolean =
    this == Key.DirectionUp ||
        this == Key.DirectionDown ||
        this == Key.DirectionLeft ||
        this == Key.DirectionRight

/**
 * The rail and a page's rows as placeholder shapes, while the experience mode and player settings
 * load (#897), so Settings opens on its layout rather than on an empty screen. Laid out like the
 * real screen (safe area, workspace inset, rail width) so nothing jumps when it arrives, and drawn
 * with the app's skeleton shimmer, which holds still under Reduce motion.
 */
@Composable
private fun SettingsLoadingSkeleton() {
    val shimmer = rememberSkeletonShimmer()
    val shape = RoundedCornerShape(SettingsPillRadius)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FetchTheme.colors.Background)
            .padding(
                horizontal = FetchTheme.spacing.screen.horizontal,
                vertical = FetchTheme.spacing.screen.vertical
            )
            .clearAndSetSemantics { }
    ) {
        SettingsWorkspaceSurface(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(FetchTheme.spacing.lg)
            ) {
                Column(
                    modifier = Modifier.width(FetchTheme.sizes.settings.railWidth),
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.sm)
                ) {
                    repeat(SETTINGS_SKELETON_RAIL_ITEMS) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(SettingsRailItemHeight)
                                .clip(shape)
                                .skeletonShimmer(shimmer)
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FetchTheme.spacing.md)
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(SETTINGS_SKELETON_TITLE_FRACTION)
                            .height(FetchTheme.spacing.xl)
                            .clip(shape)
                            .skeletonShimmer(shimmer)
                    )
                    repeat(SETTINGS_SKELETON_ROWS) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(SettingsRowMinHeight)
                                .clip(shape)
                                .skeletonShimmer(shimmer)
                        )
                    }
                }
            }
        }
    }
}

/** The pages opened from rows on the page showing, for [SettingsChildPageRows]. */
internal val LocalSettingsChildPages = compositionLocalOf<List<SettingsCategory>> { emptyList() }

private const val SETTINGS_SKELETON_RAIL_ITEMS = 8
private const val SETTINGS_SKELETON_ROWS = 6
private const val SETTINGS_SKELETON_TITLE_FRACTION = 0.4f
