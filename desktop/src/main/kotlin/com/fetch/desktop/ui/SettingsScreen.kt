package com.fetch.desktop.ui

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import com.fetch.desktop.i18n.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.ExperiencePolicy
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.text.style.TextOverflow

/** The pages in the rail, under their group headings. Sub-pages (Addons…) open from their hub. */
private val RailPages = SettingsPage.entries.filter { it.parent == null }

/**
 * Settings, laid out like the TV app: a rail of pages grouped under Playback, Sources, Home and
 * System, and the chosen page beside it. Addons lives here, under Content & Discovery.
 */
@Composable
fun SettingsScreen(state: AppState, requestedPage: SettingsPage) {
    // Essential mode folds Playback into one page and hides some (see ExperiencePolicy).
    val mode = state.settings.experience.mode
    val essential = state.settings.experience.isEssential
    val page = ExperiencePolicy.substitute(requestedPage, mode)
    val focusManager = LocalFocusManager.current
    // Keys reach Settings through whatever in it has focus, so something always does: the
    // current page's rail entry when Settings opens, and again when a page is left behind with
    // the row that had focus (opening a sub-page, going back). No ring shows until a key is used.
    var hasFocus by remember { mutableStateOf(false) }
    val railAnchor = remember { FocusRequester() }
    LaunchedEffect(page) {
        withFrameNanos { }
        if (!hasFocus) runCatching { railAnchor.requestFocus() }
    }
    Row(
        Modifier.fillMaxSize()
            .onFocusChanged { hasFocus = it.hasFocus }
            // From the search field, Down goes into the results rather than down the rail.
            .onPreviewKeyEvent { event ->
                event.isPlainKeyDown() && event.key == Key.DirectionDown && SettingsSearchState.fieldFocused &&
                    SettingsSearchState.showingResults && runCatching { SettingsSearchState.firstResult.requestFocus() }.isSuccess
            }
            .settingsArrowKeys(focusManager)
    ) {
        val hidden = ExperiencePolicy.hiddenPages(mode)
        SettingsRail(
            hidden = hidden,
            current = page.railPage,
            anchor = railAnchor,
            onPick = {
                SettingsSearchState.query = ""
                SettingsSearchState.changedOnly = false
                state.openSection(Screen.Settings(it))
            },
            modifier = Modifier.width(260.dp).fillMaxHeight()
        )
        // Settings search shows its results in place of the page; a result lights its row up and
        // focuses it.
        val results = SettingsSearch.search(
            SettingsSearchState.query,
            mode,
            hidden,
            changedOnly = SettingsSearchState.changedOnly,
            isChanged = { isChangedFromDefault(it, state.settings) }
        )
        val highlight = SettingsSearchState.highlight?.takeIf { it.first == page }?.second
        LaunchedEffect(SettingsSearchState.highlight) {
            if (SettingsSearchState.highlight != null) {
                delay(3_000)
                SettingsSearchState.highlight = null
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            CompositionLocalProvider(LocalSettingsHighlight provides highlight) {
            when (if (SettingsSearchState.showingResults) null else page) {
                null -> {
                    val scroll = rememberScrollState()
                    ScrollbarBox(scroll, Modifier.fillMaxSize()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(28.dp),
                            modifier = Modifier.verticalScroll(scroll).padding(horizontal = PageGutter, vertical = 40.dp).widthIn(max = 880.dp).fillMaxWidth()
                        ) { SettingsSearchResults(state, results) }
                    }
                }
                // Addons keeps its own scrolling list.
                SettingsPage.ADDONS -> Column(Modifier.fillMaxSize()) {
                    // A rail page of its own (#899), so no way back to a hub.
                    SubPageHeader(tr("Addons"), onBack = null, modifier = Modifier.padding(start = PageGutter, top = 32.dp)) {
                        SecondaryButton("Refresh addons", onClick = state::refreshAddons)
                    }
                    AddonsScreen(state)
                }
                else -> {
                    // One scroll position per page (#892): another page opens at its top.
                    val scroll = remember(page) { ScrollState(0) }
                    // An editor's Save and Cancel, pinned below the page (#956).
                    val pinned = remember(page) { SettingsPinnedBar() }
                    // The bar sits below the scrolling page, not over it, so a row that takes
                    // focus is scrolled into view above the bar.
                    // The preview panel beside the page (#898).
                    SettingsPreviewLayout(state, page) {
                    Column(Modifier.fillMaxSize()) {
                        ScrollbarBox(scroll, Modifier.weight(1f).fillMaxWidth()) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(28.dp),
                                modifier = Modifier
                                    .verticalScroll(scroll)
                                    .padding(horizontal = PageGutter, vertical = 40.dp)
                                    .widthIn(max = 880.dp)
                                    .fillMaxWidth()
                            ) {
                                CompositionLocalProvider(LocalSettingsPinnedBar provides pinned) {
                                    SettingsPageContent(state, page, essential)
                                    // At the foot of every page with tuned values (#900).
                                    ResetPageButton(state, page)
                                }
                            }
                        }
                        PinnedBar(pinned)
                    }
                    }
                }
            }
            }
        }
    }
}

/** The page itself, in Settings' scrolling column. */
@Composable
private fun SettingsPageContent(state: AppState, page: SettingsPage, essential: Boolean) {
    when (page) {
        SettingsPage.PROFILES -> ProfilesSettingsPage(state)
        SettingsPage.PLAYER -> PlayerPage(state)
        SettingsPage.STREAM_SELECTION -> StreamSelectionPage(state)
        SettingsPage.UP_NEXT -> UpNextPage(state)
        SettingsPage.AUDIO -> AudioPage(state)
        SettingsPage.SUBTITLES -> SubtitlesPage(state)
        SettingsPage.VIDEO -> VideoPage(state)
        SettingsPage.SKIP_SEGMENTS -> SkipSegmentsPage(state)
        SettingsPage.METADATA -> MetadataPage(state)
        SettingsPage.HOME -> HomePage(state)
        SettingsPage.HOME_CATALOGS -> HomeCatalogsPage(state)
        SettingsPage.FILTER_ROWS -> FilterRowsPage(state)
        SettingsPage.COLLECTIONS -> CollectionsSettingsPage(state, onBack = state::back)
        SettingsPage.APPEARANCE -> AppearancePage(state)
        SettingsPage.LAYOUT -> if (essential) EssentialLayoutPage(state) else LayoutPage(state)
        SettingsPage.TRACKING -> TrackingPage(state)
        SettingsPage.IMPORT -> ImportPage(state)
        SettingsPage.CHECK_EVERYTHING -> CheckEverythingPage(state)
        SettingsPage.YOUTUBE -> YouTubeSettingsPage(state)
        SettingsPage.TMDB -> if (essential) EssentialTmdbPage(state) else TmdbPage(state)
        SettingsPage.MDBLIST -> if (essential) EssentialMdbListPage(state) else MdbListPage(state)
        SettingsPage.ACCOUNT -> AccountPage(state)
        SettingsPage.MEDIA_SERVERS -> MediaServersPage(state)
        SettingsPage.LIVE_TV -> LiveTvSettingsPage(state)
        SettingsPage.STREAM_BADGES -> StreamBadgesSettingsPage(state.badges, onBack = state::back)
        SettingsPage.PLAYBACK_BASICS -> PlaybackBasicsPage(state)
        SettingsPage.ADVANCED -> AdvancedSettingsPage(state)
        SettingsPage.ABOUT -> if (essential) EssentialAboutPage(state) else AboutPage(state)
        SettingsPage.ADDONS -> Unit
    }
}

@Composable
private fun SettingsRail(
    current: SettingsPage,
    onPick: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
    hidden: Set<SettingsPage> = emptySet(),
    /** Put on the current page's entry, which is where keyboard focus starts. */
    anchor: FocusRequester = remember { FocusRequester() }
) {
    val pages = RailPages.filter { it !in hidden }
    // Scrolls when the window is shorter than the rail.
    Column(
        modifier.background(FetchPalette.Surface.copy(alpha = 0.5f)).verticalScroll(rememberScrollState())
            .padding(top = 40.dp, bottom = 32.dp, start = 20.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(tr("Settings"), style = MaterialTheme.typography.headlineSmall, color = FetchPalette.TextPrimary, modifier = Modifier.padding(start = 12.dp, bottom = 16.dp))
        SettingsSearchField(Modifier.padding(bottom = 4.dp))
        SettingsChangedOnlyToggle(Modifier.padding(bottom = 14.dp))
        pages.forEachIndexed { index, page ->
            if (index == 0 || pages[index - 1].group != page.group) {
                Text(
                    tr(page.group).uppercase(),
                    style = OverlineStyle,
                    color = FetchPalette.TextMuted,
                    modifier = Modifier.padding(start = 12.dp, top = if (index == 0) 0.dp else 18.dp, bottom = 6.dp)
                )
            }
            RailEntry(
                tr(page.label),
                selected = page == current,
                onClick = { onPick(page) },
                modifier = if (page == current) Modifier.focusRequester(anchor) else Modifier
            )
        }
    }
}

@Composable
private fun RailEntry(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        label,
        fontSize = 16.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = when {
            // The theme's own light and dark, so Custom and Increase contrast apply (#895).
            hovered -> FetchPalette.Background
            selected -> FetchPalette.TextPrimary
            else -> FetchPalette.TextSecondary
        },
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    hovered -> FetchPalette.TextPrimary
                    selected -> FetchPalette.AccentDim
                    else -> Color.Transparent
                }
            )
            .fetchFocusRing(interaction, RoundedCornerShape(10.dp))
            .hoverable(interaction)
            .choice(selected, Role.Tab)
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    )
}

@Composable
internal fun SubPageHeader(
    title: String,
    /** Null on a page the rail opens, which has nothing to go back to. */
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** The title takes the row's free width, so [actions] sit at the end. */
    fillTitle: Boolean = false,
    actions: @Composable () -> Unit = {}
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier.settingsHighlight(settingsRowHighlighted(title))
    ) {
        if (onBack != null) CircleIconButton(FetchIcons.Back, "Back", onClick = onBack, size = 40.dp)
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            color = FetchPalette.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = fillTitle)
        )
        actions()
    }
}
