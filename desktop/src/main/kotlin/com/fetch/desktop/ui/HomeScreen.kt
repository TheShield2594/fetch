package com.fetch.desktop.ui

import kotlinx.datetime.toKotlinLocalDate
import com.fetch.desktop.home.homeNewEpisodes
import com.fetch.desktop.home.homeWatchlist
import com.fetch.desktop.home.isChart
import com.fetch.desktop.home.spotlight
import com.fetch.tv.core.home.SpotlightRules
import com.fetch.desktop.poster.withCustomPosterUrls
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.parental.toPreview
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.data.givesStreams
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.Screen
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.episodeTag
import com.fetch.tv.data.history.remainingLabel
import com.fetch.desktop.poster.posterPatternFor
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.coroutines.delay

/**
 * Home, laid out like the TV app: a hero with the highlighted title's backdrop, then the catalog
 * rows. Hovering a poster puts it in the hero.
 */
@Composable
fun HomeScreen(state: AppState) {
    when {
        state.addonsLoading && state.continueWatching.isEmpty() -> CenteredProgress()
        state.rows.isEmpty() && state.servers.rows.isEmpty() && state.continueWatching.isEmpty() && state.collections.collections.isEmpty() -> EmptyState(
            title = "Nothing to show yet",
            body = "Install an addon with catalogs in Settings › Content & Discovery › Addons."
        )
        else -> HomeContent(state)
    }
}

/** What the hero is showing: a catalog title, or a Continue Watching entry with its resume line. */
private sealed interface HeroSubject {
    val backdrop: String?

    data class Title(val preview: MetaPreview) : HeroSubject {
        override val backdrop: String? get() = preview.backdropUrl
    }

    data class Resume(val entry: ProgressEntry) : HeroSubject {
        override val backdrop: String? get() = entry.backdrop ?: entry.poster
    }
}

@Composable
private fun HomeContent(state: AppState) {
    val settings = state.settings
    val layout = settings.layout
    val kids = state.kidsHome
    val continueWatching = if (settings.showContinueWatching) state.continueWatching else emptyList()
    val homeRows = state.homeRows
    val pins = layout.pinnedHomeRows
    // Layout › Hero catalogs: the hero cycles through their titles (the TV's hero carousel).
    // With none picked, it walks through the Spotlight, which leads Home while Continue Watching is
    // empty (as on TV, where focus moves along the row instead).
    val spotlight = state.spotlight(continueWatching.isEmpty())
    val carousel = state.heroCarousel().ifEmpty { spotlight }
    var carouselIndex by remember { mutableStateOf(0) }
    // Continue Watching leads, as on TV; otherwise the first title with a backdrop, until the
    // pointer picks another.
    val fallback: HeroSubject? = carousel.takeIf { it.isNotEmpty() }?.let { HeroSubject.Title(it[carouselIndex % it.size]) }
        ?: continueWatching.firstOrNull()?.let { HeroSubject.Resume(it) }
        ?: (
            homeRows.sortedBy { row -> pins.indexOf(row.ordered.tvKey).takeIf { it >= 0 } ?: Int.MAX_VALUE }.flatMap { it.items }.let { titles ->
                titles.firstOrNull { it.background != null } ?: titles.firstOrNull()
            }
            )?.let { HeroSubject.Title(it) }
    var hovered by remember { mutableStateOf<HeroSubject?>(null) }
    var featured by remember { mutableStateOf<HeroSubject?>(null) }
    // A collection folder pointed at: its hero video plays behind the hero, as on TV.
    var heroFolder by remember { mutableStateOf<com.fetch.tv.domain.model.CollectionFolder?>(null) }
    LaunchedEffect(hovered) { heroFolder = null }
    // A short pause before the hero follows the pointer, so sweeping across a row doesn't
    // load every backdrop on the way.
    LaunchedEffect(hovered) {
        val next = hovered ?: return@LaunchedEffect
        delay(220)
        featured = next
    }
    // Pointing at the hero, or being on its buttons with the keyboard, holds it: Play must not
    // turn into another title's under the pointer, or lose focus.
    val heroPointer = remember { MutableInteractionSource() }
    val heroPointed by heroPointer.collectIsHoveredAsState()
    var heroHasFocus by remember { mutableStateOf(false) }
    val heroHeld = heroPointed || (heroHasFocus && KeyboardFocus.visible)
    // The carousel moves on every 10 seconds the pointer leaves it alone; not with Reduce motion on.
    val still = settings.appearance.reduceMotion
    LaunchedEffect(carousel.map { it.id }, hovered, still, heroHeld) {
        if (carousel.size < 2 || still || heroHeld) return@LaunchedEffect
        while (true) {
            delay(SpotlightRules.ADVANCE_MS)
            // On from the title showing, when it is one of these.
            val showing = (featured as? HeroSubject.Title)?.let { t -> carousel.indexOfFirst { it.id == t.preview.id } }?.takeIf { it >= 0 }
            featured = null
            carouselIndex = ((showing ?: carouselIndex) + 1) % carousel.size
        }
    }
    // Ready tonight: ask the addons in the background about a few titles while Home is up.
    LaunchedEffect(continueWatching.map { it.contentId to it.videoId }) {
        if (!kids) state.homeExtras.checkReady(continueWatching, state.readyWatchlist())
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { state.homeExtras.stopReadyCheck() } }
    // A removed Continue Watching entry mustn't linger in the hero.
    val hero = featured?.takeUnless { it is HeroSubject.Resume && continueWatching.none { e -> e.contentId == it.entry.contentId } }
        ?: fallback
    val listState = state.homeListState
    // "Because you watched": TMDB's picks for the titles finished last, after Continue Watching.
    val finished = state.progress.finished
    LaunchedEffect(finished.take(2).map { it.contentId }, settings.tmdb, settings.tmdbApiKey) {
        state.tmdb.refreshBecauseYouWatched(finished)
    }
    // The YouTube row's subscriptions, fetched again when older than ten minutes.
    LaunchedEffect(settings.youtube.homeRowEnabled, state.youtube.signedIn) { state.youtube.onHomeVisible() }
    LaunchedEffect(state.liveTv.shown, settings.layout.liveTv) {
        while (true) {
            state.liveTv.refreshLiveNow()
            delay(60_000)
        }
    }
    val baseActions = remember(state) {
        ContinueWatchingActions(
            onPlay = { state.openContinueWatching(it, play = true) },
            onDetails = { state.openContinueWatching(it, play = false) },
            onStartOver = state::startFromBeginning,
            onRemove = state::removeFromContinueWatching,
            onToggleQueue = state::toggleQueued,
            isQueued = { state.extras.isQueued(it.videoId) }
        )
    }
    val cwActions = state.withHomeShuffle(baseActions)
    // A kids Home has no hero; Layout can turn it off for everyone.
    val showHero = layout.heroEnabled && !kids
    val heroTitle = (hero as? HeroSubject.Title)?.preview?.let(state.homeExtras::enrichedForHome)
    // Layout › Continue Watching, and a kids Home's bigger cards.
    val cwStyle = ContinueWatchingStyle(
        card = layout.continueWatchingCardStyle,
        episodeThumbnails = layout.episodeThumbnailsInContinueWatching,
        blurNextUp = layout.blurContinueWatchingNextUp,
        posterPattern = layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.CONTINUE_WATCHING),
        art = state.homeExtras::artFor,
        requestArt = state.homeExtras::requestArt,
        scale = if (kids) com.fetch.desktop.home.HomeLayout.KIDS_CARD_SCALE else 1f
    )
    val cardStyle = LocalCardStyle.current.let { if (kids) it.copy(scale = com.fetch.desktop.home.HomeLayout.KIDS_CARD_SCALE) else it }

    androidx.compose.runtime.CompositionLocalProvider(LocalContinueWatchingStyle provides cwStyle, LocalCardStyle provides cardStyle) {
    // Home opens with focus on the hero's first button, as on the TV, so the arrow keys start from
    // somewhere. Nothing shows until a key is pressed (see KeyboardFocus). Once per visit to
    // Home, when the hero first arrives (after the catalogs): a card that changes the hero later,
    // such as a Continue Watching card turning it into a Resume hero, keeps its own focus.
    val heroFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var heroFocused by remember { mutableStateOf(false) }
    val heroReady = showHero && hero != null
    // First-run setup over Home keeps the focus until it's done. Coming back, the card it was on has it.
    val place = LocalPagePlace.current
    val cameBack = remember(place) { place?.wanted != null }
    LaunchedEffect(heroReady, FirstRunState.covering) {
        if (!heroReady || heroFocused || FirstRunState.covering || cameBack) return@LaunchedEffect
        if (place?.hasFocus == true) return@LaunchedEffect
        withFrameNanos { }
        runCatching { heroFocus.requestFocus() }
        heroFocused = true
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val heroHeight = (maxHeight * 0.56f).coerceIn(340.dp, 600.dp)
        if (showHero) {
            // "Fullscreen hero backdrop" fills the window behind Home instead of its top half.
            val backdropHeight = if (layout.fullScreenHeroBackdrop) maxHeight else heroHeight + 120.dp
            Backdrop(heroTitle?.backdropUrl ?: hero?.backdrop, height = backdropHeight)
            if (heroFolder?.heroVideoUrl.isNullOrBlank()) HeroTrailer(state, heroTitle, backdropHeight)
            else FolderHeroVideo(state, heroFolder, backdropHeight)
        }
        ScrollbarBox(listState, Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = 48.dp),
                verticalArrangement = Arrangement.spacedBy(36.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                if (!showHero) item(key = "top") { Spacer(Modifier.height(24.dp)) }
                if (showHero) item(key = "hero") {
                    // Nothing that can play yet (no addon that plays, no media server): the hero
                    // says so instead of offering a red Play that would fail.
                    val playback = if (state.activeAddons.any { it.givesStreams() } || state.servers.enabled.isNotEmpty()) {
                        null
                    } else {
                        PlaybackBlocked(onSetUp = { state.navigate(Screen.Settings(SettingsPage.ADDONS)) })
                    }
                    Box(Modifier.hoverable(heroPointer).onFocusChanged { heroHasFocus = it.hasFocus }) { when (hero) {
                        is HeroSubject.Title -> Hero(
                            item = heroTitle ?: hero.preview,
                            height = heroHeight,
                            onPlay = { state.navigate(Screen.Detail(hero.preview, autoPlay = hero.preview.type != ContentType.SERIES)) },
                            onDetails = { state.navigate(Screen.Detail(hero.preview)) },
                            blocked = playback,
                            mdbListRatings = state.mdbListRatings.forHero(hero.preview.imdbId ?: hero.preview.id, hero.preview.apiType)
                                ?.takeIf { layout.homeRatings.showRatings },
                            mdbListOrder = settings.mdblist.enabledOrder(),
                            showRatings = layout.homeRatings.showRatings,
                            fullReleaseDate = layout.showFullReleaseDate,
                            first = Modifier.focusRequester(heroFocus)
                        )
                        is HeroSubject.Resume -> ResumeHero(
                            entry = hero.entry,
                            height = heroHeight,
                            onPlay = { cwActions.onPlay(hero.entry) },
                            onDetails = { cwActions.onDetails(hero.entry) },
                            // A fresh last link plays without any source, so Resume stays.
                            blocked = playback?.takeIf { state.reusableLink(hero.entry.videoId) == null },
                            first = Modifier.focusRequester(heroFocus)
                        )
                        null -> Spacer(Modifier.height(heroHeight))
                    } }
                }
                if (continueWatching.isNotEmpty()) {
                    item(key = "continue-watching") {
                        ContinueWatchingRow(
                            continueWatching, cwActions, onHover = { hovered = HeroSubject.Resume(it) },
                            isReady = state.readyDot()
                        )
                    }
                }
                // "Spotlight": nothing to resume, so a few featured titles lead instead, always as wide cards.
                if (spotlight.isNotEmpty()) {
                    item(key = "spotlight") {
                        androidx.compose.runtime.CompositionLocalProvider(LocalCardStyle provides cardStyle.copy(landscape = true)) {
                            MediaRowView(
                                title = tr("Spotlight"),
                                subtitle = null,
                                items = spotlight.withCustomPosterUrls(layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.HOME)),
                                loading = false,
                                error = null,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = { hovered = HeroSubject.Title(it) },
                                showLabels = settings.showPosterLabels
                            )
                        }
                    }
                }
                // "Ready tonight": watchlist movies that start at once (not on a kids Home).
                val readyMovies = state.readyTonight()
                if (readyMovies.isNotEmpty()) {
                    item(key = "ready-tonight") {
                        ReadyTonightRow(
                            readyMovies,
                            onHoverTitle = { hovered = HeroSubject.Title(it) },
                            onOpenMovie = { state.navigate(Screen.Detail(it)) }
                        )
                    }
                }
                // "Separate Upcoming row": Next Up episodes that haven't aired, soonest first (not on a kids Home).
                val upcoming = if (settings.showContinueWatching && !kids) state.upcoming else emptyList()
                if (upcoming.isNotEmpty()) {
                    item(key = "upcoming") {
                        ContinueWatchingRow(upcoming, cwActions, onHover = { hovered = HeroSubject.Resume(it) }, title = tr("Upcoming"))
                    }
                }
                // "Approved titles only" on a kids profile: its approved titles come first.
                if (kids) {
                    val (movies, shows) = com.fetch.desktop.parental.approvedTitleRows(state.kidsRules, state.titleLists)
                    listOf("Movies" to movies, "Shows" to shows).filter { it.second.isNotEmpty() }.forEach { (title, titles) ->
                        item(key = "approved-$title") {
                            MediaRowView(
                                title = tr(title),
                                subtitle = null,
                                items = titles.map { it.toPreview() },
                                loading = false,
                                error = null,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = {},
                                showLabels = settings.showPosterLabels
                            )
                        }
                    }
                }
                // The games on live channels now and coming up (not on a kids Home), your watchlist and new episodes.
                val liveNow = state.liveTv.shown && !kids && state.liveTv.liveNow.let { it.onNow.isNotEmpty() || it.upcoming.isNotEmpty() || it.league != null }
                val watchlist = state.homeWatchlist()
                val newEpisodes = state.homeNewEpisodes()
                // "YouTube subscriptions" (Settings › YouTube), after Continue Watching as on TV.
                if (state.youtube.homeRowShown && !kids) {
                    item(key = "youtube") { YouTubeHomeRow(state) }
                }
                // Collections pinned to the top, Because you watched, then the catalogs, the other
                // collections and the built-in rows in the Home catalogs order, then your servers' rows
                // (see HomeLayout).
                val becauseYouWatched = state.tmdb.becauseYouWatched
                val catalogByKey = homeRows.associateBy { it.key }
                val collectionById = state.collections.collections.associateBy { it.id }
                val serverFilterById = state.serverFilterRows.associateBy { it.row.id }
                val serverByKey = state.servers.rows.associateBy { it.key }
                val rowRefs = com.fetch.desktop.home.HomeLayout.rows(
                    catalogs = homeRows.map { it.key },
                    collections = state.collections.collections.filter { it.folders.isNotEmpty() }
                        .map { com.fetch.desktop.home.HomeLayout.Collection(it.id, it.pinToTop) },
                    becauseYouWatched = becauseYouWatched.map { it.seed.contentId },
                    serverFilters = state.serverFilterRows.map { it.row.id },
                    servers = state.servers.rows.map { it.key },
                    order = layout.homeOrder,
                    pins = pins,
                    hidden = settings.disabledCatalogs.toSet(),
                    // Catalogs arrive in their order (homeRows); the saved order only places the other rows.
                    followAddonsOrder = true,
                    kids = kids,
                    // A synced order names catalogs by the TV's keys.
                    aliases = homeRows.filter { it.filter == null }.associate { it.tvKey() to it.key },
                    builtIns = listOfNotNull(
                        com.fetch.desktop.home.HomeLayout.LIVE_NOW.takeIf { liveNow },
                        com.fetch.desktop.home.HomeLayout.WATCHLIST.takeIf { watchlist.isNotEmpty() },
                        com.fetch.desktop.home.HomeLayout.NEW_EPISODES.takeIf { newEpisodes.isNotEmpty() }
                    )
                )
                val showAddonNames = settings.showAddonName && !kids
                items(rowRefs, key = { it.key }) { ref ->
                    when (ref) {
                        is com.fetch.desktop.home.HomeRowRef.BuiltIn -> when (ref.key) {
                            com.fetch.desktop.home.HomeLayout.LIVE_NOW -> LiveNowRow(state)
                            com.fetch.desktop.home.HomeLayout.WATCHLIST -> MediaRowView(
                                title = tr("Watchlist"),
                                subtitle = null,
                                items = watchlist.withCustomPosterUrls(layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.HOME)),
                                loading = false,
                                error = null,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = { hovered = HeroSubject.Title(it) },
                                showLabels = settings.showPosterLabels
                            )
                            else -> ContinueWatchingRow(
                                newEpisodes, cwActions, onHover = { hovered = HeroSubject.Resume(it) }, title = tr("New episodes"),
                                badge = { it.airedBadge() }
                            )
                        }
                        is com.fetch.desktop.home.HomeRowRef.Collection -> collectionById[ref.id]?.let { collection ->
                            CollectionRowView(collection, onOpen = { state.navigate(Screen.Folder(collection.id, it.id)) }, onHover = { heroFolder = it })
                        }
                        is com.fetch.desktop.home.HomeRowRef.BecauseYouWatched -> becauseYouWatched.getOrNull(ref.index)?.let { row ->
                            MediaRowView(
                                title = tr("Because you watched %1\$s", row.seed.name),
                                subtitle = null,
                                items = row.items.filter { state.allowed(it) && state.titleVisibility.onHome(it) && !(settings.hideUnreleased && com.fetch.desktop.isUnreleased(it)) },
                                loading = false,
                                error = null,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = { hovered = HeroSubject.Title(it) },
                                showLabels = settings.showPosterLabels
                            )
                        }
                        is com.fetch.desktop.home.HomeRowRef.Catalog -> catalogByKey[ref.key]?.let { row ->
                            val chart = state.isChart(row.ordered.tvKey)
                            CatalogRowView(
                                state.homeRowItems(row).let { if (chart) it.copy(items = com.fetch.tv.data.home.HomeChartMemory.topTen(it.items)) else it },
                                ranked = chart,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = {
                                    hovered = HeroSubject.Title(it)
                                    // MDBList's ratings for the whole row in one request, before the hero needs them.
                                    state.mdbListRatings.prefetch(row.items.map { p -> (p.imdbId ?: p.id) to p.apiType })
                                },
                                title = state.homeRowTitle(row),
                                subtitle = row.addon.displayName.takeIf { showAddonNames },
                                showLabels = settings.showPosterLabels,
                                onSeeAll = { state.openSeeAll(row, state.homeRowTitle(row)) }
                            )
                        }
                        // Filter rows over your server libraries.
                        is com.fetch.desktop.home.HomeRowRef.ServerFilter -> serverFilterById[ref.id]?.let { view ->
                            MediaRowView(
                                title = view.row.title,
                                subtitle = null,
                                items = view.items.filter(state::allowed),
                                loading = view.loading,
                                error = view.error,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = { hovered = HeroSubject.Title(it) },
                                showLabels = settings.showPosterLabels
                            )
                        }
                        // Your Jellyfin, Emby and Plex libraries.
                        is com.fetch.desktop.home.HomeRowRef.Server -> serverByKey[ref.rowKey]?.let { row ->
                            MediaRowView(
                                title = row.title,
                                subtitle = row.subtitle.takeIf { showAddonNames },
                                items = row.items.filter(state::allowed),
                                loading = row.loading,
                                error = row.error,
                                onOpen = { state.navigate(Screen.Detail(it)) },
                                onHover = { hovered = HeroSubject.Title(it) },
                                showLabels = settings.showPosterLabels
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

/** Why the hero can't offer Play, and what fixes it. */
class PlaybackBlocked(val onSetUp: () -> Unit)

/**
 * In place of the red Play when nothing can play yet: a neutral, disabled pill that says why,
 * then "Set up playback", the desktop's version of the TV's "Set up addons" recovery. Red is for
 * an action that works.
 */
@Composable
private fun CantPlayYet(blocked: PlaybackBlocked, first: Modifier = Modifier) {
    PrimaryButton("Can't play yet", onClick = {}, enabled = false, icon = null, detail = tr("Fetch has nowhere to play from"))
    // The disabled pill can't take focus, so Home's first focus is the way to fix it.
    SecondaryButton("Set up playback", onClick = blocked.onSetUp, modifier = first)
}

/** The hero for a Continue Watching entry: "Resume S2 E5" with the time left and a progress line. */
@Composable
private fun ResumeHero(
    entry: ProgressEntry,
    height: Dp,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    blocked: PlaybackBlocked? = null,
    /** On the hero's first button: where Home puts focus when it opens. */
    first: Modifier = Modifier
) {
    Box(Modifier.fillMaxWidth().height(height)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.align(Alignment.BottomStart)
                .padding(start = PageGutter, end = PageGutter, bottom = 8.dp)
                .widthIn(max = 760.dp)
        ) {
            TitleArt(entry.name, entry.logo)
            val line = listOfNotNull(episodeTag(entry.season, entry.episode), entry.episodeTitle).joinToString(" · ")
            if (line.isNotEmpty()) FactsLine(facts = listOf(line), imdbRating = null)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp).arrowKeyRow()) {
                val upcoming = com.fetch.tv.data.history.WatchHistory.isUpcoming(entry, java.time.LocalDate.now().toKotlinLocalDate())
                if (upcoming) {
                    PrimaryButton("Details", onClick = onDetails, icon = FetchIcons.Info, detail = entry.nextUpBadge(), modifier = first)
                } else if (blocked != null) {
                    CantPlayYet(blocked, first)
                } else {
                    PrimaryButton(entry.playLabel(), onClick = onPlay, detail = remainingLabel(entry) ?: entry.nextUpBadge().takeIf { entry.upNext }, modifier = first)
                }
                if (!upcoming) SecondaryButton("Details", onClick = onDetails, icon = FetchIcons.Info)
            }
            if (!entry.upNext) ProgressBar(entry.fraction(), Modifier.width(360.dp))
        }
    }
}

/** The highlighted title's backdrop, faded into the page on the left and at the bottom. */
@Composable
fun Backdrop(url: String?, height: Dp, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(height)) {
        Crossfade(targetState = url, animationSpec = tween(450), label = "backdrop") { target ->
            if (target != null) {
                AsyncImage(
                    model = target,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        val background = MaterialTheme.colorScheme.background
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to background,
                    0.30f to background.copy(alpha = 0.85f),
                    0.65f to background.copy(alpha = 0.15f),
                    1f to Color.Transparent
                )
            )
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.25f),
                    0.55f to Color.Transparent,
                    1f to background
                )
            )
        )
    }
}

@Composable
private fun Hero(
    item: MetaPreview,
    height: Dp,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    /** MDBList's ratings with "Use ratings on Home's hero" on: the first three, in place of the IMDb badge, as on TV. */
    mdbListRatings: com.fetch.tv.domain.model.MDBListRatings? = null,
    mdbListOrder: List<String> = emptyList(),
    /** Layout › Overall Ratings on Home. */
    showRatings: Boolean = true,
    /** Layout › Show full release date. */
    fullReleaseDate: Boolean = false,
    /** Set when nothing can play yet: the hero shows why, and the way to fix it, in place of Play. */
    blocked: PlaybackBlocked? = null,
    /** On the hero's first button: where Home puts focus when it opens. */
    first: Modifier = Modifier
) {
    Box(Modifier.fillMaxWidth().height(height)) {
        // By title: more details for the same one arrive in place, and its buttons keep the focus.
        Crossfade(targetState = item.id, animationSpec = tween(300), label = "hero", modifier = Modifier.align(Alignment.BottomStart)) { id ->
            val held = remember { arrayOf(item) }
            if (id == item.id) held[0] = item
            val shown = held[0]
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(start = PageGutter, end = PageGutter, bottom = 8.dp).widthIn(max = 760.dp)
            ) {
                TitleArt(shown.name, shown.logo)
                FactsLine(
                    facts = listOfNotNull(
                        shown.genres.take(2).joinToString(", ").takeIf { it.isNotBlank() },
                        releaseLabel(shown, fullReleaseDate),
                        shown.runtime
                    ),
                    imdbRating = shown.imdbRating.takeIf { showRatings && (mdbListRatings == null || shown != item) }
                )
                if (shown == item) mdbListRatings?.let { MdbListRatingsRow(it, mdbListOrder, maxItems = 3) }
                shown.description?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyLarge,
                        color = FetchPalette.TextPrimary.copy(alpha = 0.9f),
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 6.dp).arrowKeyRow()) {
                    if (shown.type == ContentType.SERIES) {
                        PrimaryButton("Episodes", onClick = onDetails, modifier = first)
                    } else if (blocked != null) {
                        CantPlayYet(blocked, first)
                        SecondaryButton("More info", onClick = onDetails, icon = FetchIcons.Info)
                    } else {
                        PrimaryButton("Play", onClick = onPlay, modifier = first)
                        SecondaryButton("More info", onClick = onDetails, icon = FetchIcons.Info)
                    }
                }
            }
        }
    }
}

/** The title's logo when the addon has one, otherwise its name set large. */
@Composable
fun TitleArt(name: String, logo: String?, maxLogoHeight: Dp = 120.dp, fontSize: Int = 52) {
    var logoFailed by remember(logo) { mutableStateOf(false) }
    if (logo != null && !logoFailed) {
        AsyncImage(
            model = logo,
            contentDescription = name,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            onError = { logoFailed = true },
            modifier = Modifier.heightIn(max = maxLogoHeight).widthIn(max = 480.dp)
        )
    } else {
        // The TV's title-card voice (TypeScale.displayLarge): set as written, Medium, tracked in
        // a little, rather than shouted in uppercase ExtraBold.
        Text(
            name,
            fontSize = fontSize.sp,
            lineHeight = (fontSize * 1.08).sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = (-1).sp,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CenteredProgress() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = FetchPalette.Accent)
    }
}
