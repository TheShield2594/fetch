package com.fetch.desktop.ui

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.fetch.desktop.accessibility.ScreenReader
import com.fetch.desktop.i18n.tr
import com.fetch.desktop.poster.withCustomPosterUrls
import com.fetch.desktop.poster.posterPatternFor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.focusable
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.fetch.desktop.badges.StreamBadgesState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.fetch.desktop.AppState
import com.fetch.desktop.SourcesState
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.remainingLabel
import com.fetch.desktop.player.ExternalPlayer
import com.fetch.tv.core.streams.SpecLine
import com.fetch.tv.core.streams.ranking.RankedStream
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.MetaCompany
import com.fetch.desktop.Screen
import com.fetch.desktop.tmdb.TmdbEntityKind
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.delay

/**
 * A title's page, laid out like the TV detail page: backdrop, title art, facts, a Play button
 * that names the best source, the best match and a way into every source, then episodes for a
 * series and the cast.
 */
@Composable
fun DetailScreen(state: AppState, preview: MetaPreview) {
    val meta = state.detailMeta
    val isSeries = preview.type == ContentType.SERIES ||
        (meta?.videos?.any { it.season != null } == true && preview.type != ContentType.MOVIE)
    val listState = rememberLazyListState()
    // "Mark as watched on…", while its dialog is open.
    var watchedOn by remember { mutableStateOf<WatchedOnRequest?>(null) }

    // A rating limit blocks the title, as on TV.
    if (!state.detailLoading && !state.allowed(meta, preview)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(tr("Not available on %1\$s", state.profile.name), style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(
                    if (state.titleLists.isHidden(preview.id, meta?.imdbId ?: preview.imdbId, preview.apiType)) tr("A parent hid this title from this profile.")
                    else tr("This title is rated above the limit set for this profile."),
                    color = FetchPalette.TextSecondary
                )
                if (state.canGoBack) SecondaryButton("Back", onClick = state::back, icon = FetchIcons.Back)
            }
        }
        return
    }

    val extras = rememberTitleExtras(state, meta, preview)
    CompositionLocalProvider(LocalStreamBadges provides state.badges, LocalDetailLayout provides state.settings.layout) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        TrailerAutoplay(state, meta?.trailerYtIds?.firstOrNull() ?: preview.trailerYtIds.firstOrNull(), meta?.name ?: preview.name)
        val heroMinHeight = maxHeight * 0.5f
        // Opened from More; the dialog lives here so it outlasts the menu that opened it.
        var shuffleOpen by remember(preview.id) { mutableStateOf(false) }
        if (shuffleOpen && meta != null) {
            EpisodeShuffleDialog(state, preview, meta, onDismiss = { shuffleOpen = false })
        }
        Backdrop(meta?.background ?: preview.backdropUrl, height = maxHeight * 0.85f)
        ScrollbarBox(listState, Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = 24.dp, bottom = 56.dp),
                verticalArrangement = Arrangement.spacedBy(32.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item(key = "back") {
                    if (state.canGoBack) {
                        CircleIconButton(
                            FetchIcons.Back,
                            "Back",
                            onClick = state::back,
                            modifier = Modifier.padding(horizontal = PageGutter)
                        )
                    }
                }
                item(key = "hero") {
                    Hero(
                        preview = preview,
                        meta = meta,
                        sources = state.sources,
                        isSeries = isSeries,
                        onPlay = state::playBest,
                        onAllSources = { state.sourcesPanelOpen = true },
                        onTrailer = { ytId -> state.playTrailer(ytId, meta?.name ?: preview.name) },
                        resume = state.sources?.videoId?.let(state::resumeEntry),
                        onStartOver = state::startOverDetail,
                        inLibrary = state.isInLibrary(preview.id),
                        onToggleLibrary = { state.toggleLibrary(preview, meta) },
                        onManageLists = { state.manageLists(preview) },
                        watched = state.isTitleWatched(preview, meta?.videos.orEmpty()),
                        tmdbRating = state.tmdb.tmdbRating?.takeIf { state.tmdb.extrasFor == meta?.id },
                        mdbListRatings = state.mdbListRatings.forTitle(meta?.imdbId ?: preview.imdbId ?: preview.id, preview.apiType),
                        mdbListOrder = state.settings.mdblist.enabledOrder(),
                        onToggleWatched = { on ->
                            if (isSeries) state.setWatched(preview, meta?.videos.orEmpty().filter { (it.season ?: 0) > 0 && com.fetch.desktop.isAired(it) }, on)
                            else state.setWatched(preview, emptyList(), on)
                        },
                        onWatchedOn = if (isSeries) null else {
                            {
                                watchedOn = WatchedOnRequest(
                                    title = tr("When did you watch %1\$s?", meta?.name ?: preview.name),
                                    releaseDateAvailable = com.fetch.tv.core.util.releaseWatchedAt(meta?.released ?: preview.released, System.currentTimeMillis()) != null,
                                    isSeason = false
                                ) { choice -> state.setWatched(preview, emptyList(), true, whenWatched = choice) }
                            }
                        },
                        minHeight = heroMinHeight,
                        extraMore = listOfNotNull(
                            queueMenuItem(state, preview, state.sources?.takeIf { it.preview.id == preview.id }?.video),
                            shuffleMenuItem(state, meta) { shuffleOpen = true },
                            ContextMenuItem(tr("Not interested")) { state.hideTitle(preview) }
                                .takeUnless { state.titleVisibility.isNotInterested(preview) }
                        )
                    )
                }
                item(key = "sources") {
                    SourcesSummary(
                        sources = state.sources,
                        loadingMeta = state.detailLoading,
                        onPlay = state::play,
                        onAllSources = { state.sourcesPanelOpen = true },
                        menu = { sourceMenu(state, it) },
                        onFind = { state.sources?.let { s -> state.loadSources(s.preview, s.video) } }
                    )
                }
                if (isSeries && !state.detailLoading) {
                    item(key = "episodes") {
                        val videos = meta?.videos.orEmpty()
                        if (videos.isEmpty()) {
                            Note(tr("No episode list from your addons."))
                        } else {
                            Episodes(
                                videos = videos,
                                selectedId = state.sources?.videoId,
                                onPick = {
                                    state.loadSources(preview, it)
                                    state.sourcesPanelOpen = true
                                },
                                watched = state::isWatched,
                                progress = { id -> state.resumeEntry(id)?.let { e -> if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else e.remotePercent?.div(100f) } },
                                menu = { video ->
                                    val watched = state.isWatched(video.id)
                                    val season = videos.filter { it.season == video.season && com.fetch.desktop.isAired(it) }
                                    buildList {
                                        add(ContextMenuItem(tr("Play")) {
                                            state.loadSources(preview, video)
                                            state.playBest()
                                        })
                                        add(ContextMenuItem(tr("Choose source")) {
                                            state.loadSources(preview, video)
                                            state.sourcesPanelOpen = true
                                        })
                                        queueMenuItem(state, preview, video)?.let(::add)
                                        add(ContextMenuItem(if (watched) tr("Mark as unwatched") else tr("Mark as watched")) { state.setWatched(preview, listOf(video), !watched) })
                                        if (!watched) {
                                            add(ContextMenuItem(tr("Mark as watched on…")) {
                                                watchedOn = WatchedOnRequest(
                                                    title = tr("When did you watch S%1\$s E%2\$s?", video.season ?: 0, video.episode ?: 0),
                                                    releaseDateAvailable = com.fetch.tv.core.util.releaseWatchedAt(video.released, System.currentTimeMillis()) != null,
                                                    isSeason = false
                                                ) { choice -> state.setWatched(preview, listOf(video), true, whenWatched = choice) }
                                            })
                                        }
                                        val before = com.fetch.tv.data.history.WatchHistory.episodesBefore(videos, video)
                                        if (before.any { !state.isWatched(it.id) }) {
                                            add(ContextMenuItem(tr("Mark previous episodes as watched")) { state.setWatched(preview, before, true) })
                                        }
                                        if (video.season != null && video.season != 0) {
                                            val seasonWatched = season.isNotEmpty() && season.all { state.isWatched(it.id) }
                                            add(ContextMenuItem(if (seasonWatched) "Mark season ${video.season} as unwatched" else "Mark season ${video.season} as watched") {
                                                state.setWatched(preview, season, !seasonWatched)
                                            })
                                            if (!seasonWatched) {
                                                add(ContextMenuItem("Mark season ${video.season} as watched on…") {
                                                    watchedOn = WatchedOnRequest(
                                                        title = tr("When did you watch season %1\$s?", video.season),
                                                        releaseDateAvailable = true,
                                                        isSeason = true
                                                    ) { choice -> state.setWatched(preview, season, true, whenWatched = choice) }
                                                })
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
                // The IMDb ratings grid, as on TV (Layout › Episode Ratings).
                if (isSeries && meta != null && !state.detailLoading) {
                    item(key = "ratings") { EpisodeRatingsSection(state, meta) }
                }
                val cast = meta?.castMembers.orEmpty()
                if (cast.isNotEmpty()) {
                    item(key = "cast") { Cast(cast, onOpen = state::openPerson) }
                }
                val tmdbExtras = state.tmdb.takeIf { it.extrasFor == meta?.id }
                tmdbExtras?.collection?.let { collection ->
                    item(key = "collection") {
                        MediaRowView(
                            title = collection.name,
                            subtitle = tr("Collection"),
                            items = collection.parts.filter(state::allowed).withCustomPosterUrls(state.settings.layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.DETAILS)),
                            loading = false,
                            error = null,
                            onOpen = { state.navigate(Screen.Detail(it)) },
                            showLabels = state.settings.showPosterLabels
                        )
                    }
                }
                // More like this from Settings › Tracking's source (TMDB's otherwise).
                titleExtras(state, extras, tmdbExtras?.moreLikeThis?.withCustomPosterUrls(state.settings.layout.posterPatternFor(com.fetch.desktop.poster.CustomPosterScreen.DETAILS)))
                val companies = meta?.networks.orEmpty().map { it to TmdbEntityKind.NETWORK } +
                    meta?.productionCompanies.orEmpty().map { it to TmdbEntityKind.COMPANY }
                if (companies.any { it.first.tmdbId != null }) {
                    item(key = "companies") { Companies(companies.filter { it.first.tmdbId != null }.distinctBy { it.first.tmdbId to it.second }) { c, k -> state.openEntity(c, k) } }
                }
                // Trakt comments for the title or the episode picked, as on TV.
                if (!state.detailLoading && state.settings.tracking.showComments) {
                    item(key = "comments") { TraktCommentsSection(state, preview, meta, isSeries) }
                }
            }
        }

        SourcesLayer(state)
        // Play pressed while the addons answer: the TV's fetching panel.
        val waiting = state.sources?.takeIf { state.extras.autoPlayWaiting && !state.sourcesPanelOpen && state.playerSession == null }
        if (waiting != null) {
            PanelLayer(onDismiss = state::back, passKeys = true) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).clickAway(), contentAlignment = Alignment.Center) {
                    FetchingPanel(
                        sources = waiting,
                        deadlineMs = state.extras.autoPlayDeadlineMs,
                        onPlayNow = state::playBestSoFar,
                        onShowAllSources = state::showAllSourcesNow,
                        modifier = Modifier.padding(32.dp)
                    )
                }
            }
        }
        AnnounceSources(state.sources)
    }
    watchedOn?.let { request -> WatchedOnDialog(request, onDismiss = { watchedOn = null }) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
/** The stream badges to draw on source cards. */
val LocalStreamBadges = staticCompositionLocalOf<StreamBadgesState?> { null }

@Composable
private fun Hero(
    preview: MetaPreview,
    meta: Meta?,
    sources: SourcesState?,
    isSeries: Boolean,
    onPlay: () -> Unit,
    onAllSources: () -> Unit,
    onTrailer: (String) -> Unit,
    resume: ProgressEntry?,
    onStartOver: () -> Unit,
    inLibrary: Boolean,
    onToggleLibrary: () -> Unit,
    onManageLists: () -> Unit,
    watched: Boolean,
    onToggleWatched: (Boolean) -> Unit,
    /** "Watched on…" beside "Mark watched", for an unwatched film; null leaves it out. */
    onWatchedOn: (() -> Unit)? = null,
    tmdbRating: Float?,
    minHeight: Dp,
    /** MDBList's ratings (Settings › MDBList), in [mdbListOrder]; they replace the addon's IMDb badge, as on TV. */
    mdbListRatings: com.fetch.tv.domain.model.MDBListRatings? = null,
    mdbListOrder: List<String> = emptyList(),
    /** More entries from outside the hero (queue, shuffle), listed after its own in More. */
    extraMore: List<ContextMenuItem> = emptyList()
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom),
        modifier = Modifier
            .padding(horizontal = PageGutter)
            .widthIn(max = 900.dp)
            .fillMaxWidth()
            .heightIn(min = minHeight)
    ) {
        TitleArt(meta?.name ?: preview.name, meta?.logo ?: preview.logo, maxLogoHeight = 140.dp, fontSize = 60)
        val layout = LocalDetailLayout.current
        // Layout › Overall Ratings: off hides the standard and TMDB ratings (MDBList's keep their own setting).
        val showRatings = layout.homeRatings.showRatings
        FactsLine(
            facts = listOfNotNull(
                (meta?.genres ?: preview.genres).take(3).joinToString(", ").takeIf { it.isNotBlank() },
                detailReleaseLabel(meta, preview, isSeries, layout.showFullReleaseDate)
            ),
            imdbRating = (meta?.imdbRating ?: preview.imdbRating).takeIf { mdbListRatings == null && showRatings }
        )
        mdbListRatings?.let { MdbListRatingsRow(it, mdbListOrder) }
        // TMDB's own rating beside IMDb's, and who made it, as on the TV detail page.
        val credit = when {
            isSeries -> meta?.castMembers?.filter { it.character == "Creator" }?.map { it.name }?.takeIf { it.isNotEmpty() }?.let { "Created by ${it.take(3).joinToString(", ")}" }
            else -> meta?.director?.takeIf { it.isNotEmpty() }?.let { "Directed by ${it.take(3).joinToString(", ")}" }
        }
        if (tmdbRating != null || credit != null || meta?.status != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                tmdbRating?.takeIf { showRatings }?.let { SpecChip("TMDB %.1f".format(java.util.Locale.ROOT, it)) }
                meta?.status?.takeIf { isSeries }?.let { SpecChip(it) }
                credit?.let { Text(it, color = FetchPalette.TextSecondary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        val ageRating = meta?.ageRating ?: preview.ageRating
        val second = listOfNotNull(meta?.runtime ?: preview.runtime, (meta?.language ?: preview.language)?.uppercase()?.take(12))
        if (ageRating != null || second.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ageRating?.let { SpecChip(it) }
                second.forEach { Text(it, color = FetchPalette.TextSecondary, fontSize = 16.sp) }
            }
        }
        (meta?.description ?: preview.description)?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 26.sp,
                color = FetchPalette.TextPrimary.copy(alpha = 0.92f),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
        // Wraps on a narrow window instead of clipping the last buttons.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 8.dp)
        ) {
            val best = sources?.best
            // "Resume S2 E5" with the time left when this episode or movie was started, as on TV.
            val verb = if (resume != null) "Resume" else "Play"
            val playLabel = listOfNotNull(verb, sources?.episodeTag).joinToString(" ")
            val specs = when {
                sources == null -> if (isSeries) "Pick an episode" else "Loading…"
                sources.idle -> "Best match"
                sources.loading && best != null -> listOfNotNull("Best so far", best.specText()).joinToString(" · ")
                sources.loading -> "Finding the best source…"
                best != null -> best.specText() ?: best.stream.addonName
                else -> "No playable source"
            }
            val detail = listOfNotNull(resume?.let(::remainingLabel), specs).joinToString(" · ")
            PrimaryButton(
                text = playLabel,
                detail = detail,
                onClick = onPlay,
                enabled = sources != null && (sources.loading || sources.idle || sources.ranked.isNotEmpty())
            )
            SecondaryButton(
                if (inLibrary) "In library" else "Add to library",
                onClick = onToggleLibrary,
                icon = if (inLibrary) FetchIcons.Check else FetchIcons.Add
            )
            // Everything past Play and the library in one More, as on TV: the row was up to eight
            // peers, and the two that matter were lost among them.
            val trailer = meta?.trailerYtIds?.firstOrNull() ?: preview.trailerYtIds.firstOrNull()
            val more = buildList {
                if (resume != null && sources != null) add(ContextMenuItem(tr("Start over"), onStartOver))
                if (sources != null && sources.ranked.isNotEmpty()) add(ContextMenuItem(tr("All sources"), onAllSources))
                add(ContextMenuItem(tr("Lists"), onManageLists))
                if (!isSeries || meta?.videos?.any { (it.season ?: 0) > 0 } == true) {
                    val label = if (watched) "Mark unwatched" else if (isSeries) "Mark all watched" else "Mark watched"
                    add(ContextMenuItem(tr(label)) { onToggleWatched(!watched) })
                }
                if (!watched && onWatchedOn != null) add(ContextMenuItem(tr("Watched on…"), onWatchedOn))
                if (trailer != null && layout.detailTrailerButton) add(ContextMenuItem(tr("Play trailer")) { onTrailer(trailer) })
                addAll(extraMore)
            }
            if (more.isNotEmpty()) {
                var moreOpen by remember { mutableStateOf(false) }
                Box {
                    SecondaryButton("More", onClick = { moreOpen = true }, icon = FetchIcons.More)
                    ActionsDropdown(more, expanded = moreOpen, onDismiss = { moreOpen = false })
                }
            }
        }
    }
}

private fun RankedStream.specText(): String? =
    SpecLine.of(labels = descriptor.summaryLabels(), isCached = descriptor.isDebridCached, cachedLabel = "Cached")?.text

/** The best match and a card into every source, as on the TV detail page. */
@Composable
private fun SourcesSummary(
    sources: SourcesState?,
    loadingMeta: Boolean,
    onPlay: (RankedStream) -> Unit,
    onAllSources: () -> Unit,
    menu: @Composable (RankedStream) -> List<ContextMenuItem>,
    onFind: () -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(horizontal = PageGutter)) {
        Text(tr("Sources"), style = MaterialTheme.typography.titleLarge)
        when {
            loadingMeta -> LoadingLine(tr("Loading details…"))
            sources == null -> Text(tr("Pick an episode below to see its sources."), color = FetchPalette.TextMuted)
            sources.idle -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Your addons are asked when you press Play."), color = FetchPalette.TextMuted)
                SecondaryButton("Find sources", onClick = onFind, icon = FetchIcons.Search)
            }
            // Sources arrive as each addon answers, ranked as they come.
            sources.loading && sources.ranked.isEmpty() -> FetchingProgressLine(sources)
            sources.ranked.isEmpty() -> Text(
                tr("No sources found. Install a stream addon on the Addons page."),
                color = FetchPalette.TextMuted
            )
            else -> Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.widthIn(max = 1200.dp)) {
                val best = sources.best
                if (best != null) {
                    SourceCard(
                        best, isBest = true, onPlay = { onPlay(best) }, menu = menu(best), modifier = Modifier.weight(1.7f)
                    )
                }
                SummaryCard(
                    title = "All sources",
                    body = buildString {
                        append("${sources.ranked.size} found")
                        val ruledOut = sources.ranked.count { !it.isEligible }
                        if (ruledOut > 0) append(" · $ruledOut ruled out")
                    },
                    onClick = onAllSources,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        if (sources != null && sources.loading && sources.ranked.isNotEmpty()) FetchingProgressLine(sources)
        sources?.failedAddons?.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = FetchPalette.Error)
        }
    }
}

@Composable
private fun LoadingLine(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), color = FetchPalette.Accent, strokeWidth = 2.dp)
        Text(text, color = FetchPalette.TextSecondary)
    }
}

@Composable
private fun SummaryCard(title: String, body: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(14.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        modifier = modifier
            .heightIn(min = 150.dp)
            .clip(shape)
            .background(FetchPalette.Surface.copy(alpha = 0.92f))
            .border(if (hovered) 2.dp else 1.dp, if (hovered) Color.White else FetchPalette.SurfaceHigh, shape)
            .fetchClickable(interaction, shape, onClick = onClick)
            .padding(24.dp)
    ) {
        Text(tr(title), style = MaterialTheme.typography.titleLarge)
        Text(body, color = FetchPalette.TextSecondary, fontSize = 16.sp)
    }
}

/** One source: who sent it, its parsed specs as chips and the release name. */
@Composable
private fun SourceCard(
    ranked: RankedStream,
    isBest: Boolean,
    onPlay: () -> Unit,
    menu: List<ContextMenuItem> = emptyList(),
    modifier: Modifier = Modifier
) {
    val stream = ranked.stream
    val playable = ExternalPlayer.canPlay(stream)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(14.dp)
    ActionsMenuArea(items = { menu }) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .remembersFocus()
            .clip(shape)
            .background(FetchPalette.Surface.copy(alpha = 0.92f))
            .border(
                if (hovered && playable) 2.dp else 1.dp,
                if (hovered && playable) Color.White else FetchPalette.SurfaceHigh,
                shape
            )
            .fetchFocusRing(interaction, shape)
            .hoverable(interaction)
            // An unplayable one still takes the keyboard, for its menu.
            .focusable(enabled = !playable, interactionSource = interaction)
            // A ruled-out source still plays when picked by hand; only unplayable links are disabled.
            .clickable(enabled = playable, interactionSource = interaction, indication = null, role = Role.Button, onClick = onPlay)
            .then(if (playable) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
            .padding(horizontal = 24.dp, vertical = 20.dp)
    ) {
        val overline = "BEST MATCH".takeIf { isBest }
        if (overline != null) Text(overline, style = OverlineStyle, color = FetchPalette.AccentText)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stream.addonName.ifBlank { "Source" },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (hovered && playable) {
                Icon(FetchIcons.Play, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
        SpecChips(ranked)
        // Fusion badges from Settings › Stream Selection › Stream badges, as on TV.
        LocalStreamBadges.current?.let { badges ->
            val matched = badges.badgesFor(stream)
            val size = stream.behaviorHints?.videoSize?.takeIf { badges.showFileSizeBadges && matched.isNotEmpty() }
            if (matched.isNotEmpty()) StreamBadgeRow(matched, fileSizeBytes = size)
        }
        val release = stream.behaviorHints?.filename ?: stream.title ?: stream.description ?: stream.name
        release?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = FetchPalette.TextMuted
            )
        }
        val notes = listOfNotNull(
            ranked.exclusion?.let { "Not auto-played: ${it.name.lowercase().replace('_', ' ')}" },
            if (!playable) "Torrent only, not playable here" else null
        )
        if (notes.isNotEmpty()) {
            Text(notes.joinToString(SpecLine.SEPARATOR), style = MaterialTheme.typography.labelSmall, color = FetchPalette.TextMuted)
        }
    }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpecChips(ranked: RankedStream) {
    val labels = ranked.descriptor.summaryLabels()
    val cached = ranked.descriptor.isDebridCached
    if (labels.isEmpty() && !cached) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEach { SpecChip(it) }
        if (cached) SpecChip("Cached", filled = true)
    }
}

/** The full list, sliding in from the right over a dimmed page. Not over the player, where the page itself isn't seen. */
@Composable
private fun SourcesLayer(state: AppState) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = state.sourcesPanelOpen && state.playerSession == null
    if (state.playerSession != null || (!visible.currentState && !visible.targetState)) return
    val slide = rememberTransition(visible)
    val close = { state.sourcesPanelOpen = false }
    PanelLayer(onDismiss = close, open = visible.targetState, passKeys = true) {
        slide.AnimatedVisibility({ it }, enter = fadeIn(), exit = fadeOut()) {
            // Layout › Episode Options Overlay: the episode's artwork, blurred or not, behind its sources.
            val artwork = state.sources?.video?.thumbnail?.takeIf { !state.settings.layout.blurUnwatchedEpisodes || state.isWatched(state.sources?.videoId.orEmpty()) }
            if (artwork != null && state.settings.layout.episodeOptionsOverlay != com.fetch.tv.domain.model.EpisodeOptionsOverlayStyle.NONE) {
                EpisodeOptionsScrim(state.settings.layout.episodeOptionsOverlay, artwork, onClick = close)
            } else {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickAway(close))
            }
        }
        slide.AnimatedVisibility(
            { it },
            enter = if (FetchPalette.ReduceMotion) fadeIn() else slideInHorizontally { it } + fadeIn(),
            exit = if (FetchPalette.ReduceMotion) fadeOut() else slideOutHorizontally { it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            state.sources?.let { sources ->
                SourcesPanel(
                    sources = sources,
                    onPlay = state::play,
                    onClose = close,
                    menu = { sourceMenu(state, it) },
                    modifier = Modifier.width(560.dp).fillMaxHeight()
                )
            }
        }
    }
}

/** Says when the addons are being asked, and what came of it. Not each answer: that is a lot of talking. */
@Composable
private fun AnnounceSources(sources: SourcesState?) {
    val said = when {
        sources == null || sources.idle -> null
        sources.loading -> tr("Asking your addons…")
        sources.ranked.isEmpty() -> tr("No sources found")
        sources.ranked.size == 1 -> tr("1 source found")
        else -> tr("%1\$s sources found", sources.ranked.size)
    }
    // Sources that come straight from the cache only say how many.
    LaunchedEffect(sources?.videoId, said) {
        delay(400)
        said?.let(ScreenReader::announce)
    }
}

@Composable
private fun SourcesPanel(
    sources: SourcesState,
    onPlay: (RankedStream) -> Unit,
    onClose: () -> Unit,
    menu: @Composable (RankedStream) -> List<ContextMenuItem>,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    var addonFilter by remember(sources.videoId) { mutableStateOf<String?>(null) }
    Column(
        modifier
            .background(FetchPalette.Background)
            .border(1.dp, FetchPalette.SurfaceHigh)
            // Clicks inside the panel shouldn't fall through to the scrim and close it.
            .clickAway()
            .padding(top = 24.dp, start = 24.dp, end = 12.dp)
    ) {
        Announce("${tr("All sources")}, ${sources.label}")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(tr("All sources"), style = MaterialTheme.typography.headlineSmall)
                Text(sources.label, color = FetchPalette.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            CircleIconButton(FetchIcons.Close, "Close", onClick = onClose, size = 40.dp)
        }
        Box(Modifier.height(16.dp))
        if (sources.loading) FetchingProgressLine(sources, Modifier.padding(end = 12.dp, bottom = 16.dp))
        when {
            sources.loading && sources.ranked.isEmpty() -> Unit
            sources.ranked.isEmpty() -> Text(
                tr("No sources found. Install a stream addon on the Addons page."),
                color = FetchPalette.TextMuted
            )
            else -> {
                val best = sources.best
                if (best != null) {
                    PrimaryButton(
                        text = "Play best match",
                        detail = best.specText(),
                        onClick = { onPlay(best) },
                        modifier = Modifier.padding(end = 12.dp).fillMaxWidth()
                    )
                    Box(Modifier.height(16.dp))
                }
                // Addon chips, as on the TV's Sources screen.
                val addonNames = sources.ranked.map { it.stream.addonName.ifBlank { "Source" } }.distinct()
                if (addonNames.size > 1) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(end = 12.dp, bottom = 12.dp)) {
                        item { SeasonTab(tr("All"), selected = addonFilter == null, onClick = { addonFilter = null }) }
                        items(addonNames) { name -> SeasonTab(name, selected = addonFilter == name, onClick = { addonFilter = name }) }
                    }
                }
                val shown = sources.ranked.filter { addonFilter == null || it.stream.addonName.ifBlank { "Source" } == addonFilter }
                ScrollbarBox(listState, Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(end = 14.dp, bottom = 24.dp)
                    ) {
                        sourceGroups(shown, best).forEach { (heading, group) ->
                            item(key = "h:$heading") {
                                Text(heading.uppercase(), style = OverlineStyle, color = FetchPalette.TextMuted, modifier = Modifier.padding(top = 8.dp, start = 4.dp))
                            }
                            items(group, key = { it.stream.stableKey(it.originalIndex) }) { ranked ->
                                SourceCard(
                                    ranked, isBest = ranked === best, onPlay = { onPlay(ranked) }, menu = menu(ranked)
                                )
                            }
                        }
                        if (sources.failedAddons.isNotEmpty()) {
                            item(key = "failed") {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    sources.failedAddons.forEach {
                                        Text(it, style = MaterialTheme.typography.bodySmall, color = FetchPalette.Error)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Episodes(
    videos: List<Video>,
    selectedId: String?,
    onPick: (Video) -> Unit,
    watched: (String) -> Boolean,
    progress: (String) -> Float?,
    menu: (Video) -> List<ContextMenuItem>
) {
    val seasons = videos.mapNotNull { it.season }.distinct().sorted()
    // Season 0 holds specials; start on the season of the selected episode, else the first real one.
    val selectedSeason = videos.firstOrNull { it.id == selectedId }?.season
    var season by rememberOnPage("season ${videos.map { it.id }.hashCode()}") {
        mutableStateOf(selectedSeason ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull())
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(horizontal = PageGutter)) {
        Text(tr("Episodes"), style = MaterialTheme.typography.titleLarge)
        if (seasons.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.arrowKeyRow()) {
                items(seasons) { s ->
                    SeasonTab(label = if (s == 0) tr("Specials") else tr("Season %1\$s", s), selected = s == season, onClick = { season = s })
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
            videos
                .filter { season == null || it.season == season }
                .sortedBy { it.episode ?: 0 }
                .forEach { video ->
                    key(video.id) {
                        ActionsMenuArea(items = { menu(video) }) {
                            EpisodeCard(video, selected = video.id == selectedId, watched = watched(video.id), progress = progress(video.id), onClick = { onPick(video) })
                        }
                    }
                }
        }
    }
}

@Composable
private fun SeasonTab(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        label,
        fontWeight = FontWeight.SemiBold,
        color = if (selected) Color.Black else Color.White,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(
                when {
                    selected -> Color.White
                    hovered -> Color.White.copy(alpha = 0.2f)
                    else -> Color.White.copy(alpha = 0.08f)
                }
            )
            .choice(selected, Role.Tab)
            .fetchClickable(interaction, RoundedCornerShape(50), onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp)
    )
}

@Composable
private fun EpisodeCard(video: Video, selected: Boolean, watched: Boolean, progress: Float?, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .width(300.dp)
            .remembersFocus()
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(169.dp)
                .clip(shape)
                .background(FetchPalette.SurfaceRaised)
                .then(
                    when {
                        hovered -> Modifier.border(3.dp, Color.White, shape)
                        selected -> Modifier.border(3.dp, FetchPalette.Accent, shape)
                        else -> Modifier
                    }
                )
                .fetchFocusRing(interaction, shape)
        ) {
            val layout = LocalDetailLayout.current
            if (video.thumbnail != null) {
                AsyncImage(
                    model = video.thumbnail,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    // "Blur unwatched episodes", against spoilers.
                    modifier = Modifier.fillMaxSize().then(if (layout.blurUnwatchedEpisodes && !watched) Modifier.blur(18.dp) else Modifier)
                )
            }
            if (hovered) {
                Box(
                    Modifier.align(Alignment.Center).size(52.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(FetchIcons.Play, contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
                }
            }
            if (watched) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(FetchIcons.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).readAsText(tr("Watched")))
                }
            }
            if (progress != null && progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = 0.25f))) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(4.dp).background(FetchPalette.Accent))
                }
            }
            if (!com.fetch.desktop.isAired(video)) {
                Text(
                    tr("Not aired yet"),
                    fontSize = 12.sp,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            video.rating?.takeIf { it > 0 && layout.detailRatings.showEpisodeRating(watched) }?.let {
                Text(
                    "★ %.1f".format(java.util.Locale.ROOT, it),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            video.runtime?.let {
                Text(
                    "${it}m",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            listOfNotNull(video.episode?.let { "E$it" }, video.title.takeIf { it.isNotBlank() }).joinToString(" · "),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp)
        )
        video.overview?.takeIf { it.isNotBlank() }?.let {
            Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = FetchPalette.TextMuted)
        }
    }
}

@Composable
private fun Cast(cast: List<MetaCastMember>, onOpen: (MetaCastMember) -> Unit) = PeopleRow(
    title = tr("Cast"),
    people = cast.take(30).map { member ->
        PersonCard(member.name, member.character, member.photo, onOpen = member.tmdbId?.let { { onOpen(member) } })
    }
)

/** One face in a [PeopleRow]: [note] under the name (a character, or what they are known for). Null [onOpen] has no page. */
internal class PersonCard(val name: String, val note: String?, val photo: String?, val onOpen: (() -> Unit)?)

/** A titled row of people: a title's cast, or the people a search found. */
@Composable
internal fun PeopleRow(title: String, people: List<PersonCard>) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = PageGutter))
        HoverPagedRow(arrowTop = 0.dp, cardHeight = 96.dp) { state ->
            LazyRow(
                state = state,
                contentPadding = PaddingValues(horizontal = PageGutter),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                modifier = Modifier.arrowKeyRow()
            ) {
                items(people) { person ->
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val open = person.onOpen
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.width(110.dp)
                            .then(
                                if (open != null) Modifier.fetchClickable(interaction, shape = null) { open() }
                                else Modifier
                            )
                    ) {
                        Box(
                            Modifier.size(96.dp).clip(CircleShape).background(FetchPalette.SurfaceRaised)
                                .then(if (hovered && open != null) Modifier.border(3.dp, Color.White, CircleShape) else Modifier)
                                .fetchFocusRing(interaction, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                person.name.take(1).uppercase(), style = MaterialTheme.typography.headlineSmall, color = FetchPalette.TextMuted,
                                modifier = Modifier.clearAndSetSemantics {}
                            )
                            if (person.photo != null) {
                                AsyncImage(
                                    model = person.photo,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Text(person.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        person.note?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = FetchPalette.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, color = FetchPalette.TextMuted, modifier = Modifier.padding(horizontal = PageGutter))
}

/**
 * The TV's source sections: Best match first, then by resolution, then what the rules passed
 * over. Empty sections are left out.
 */
internal fun sourceGroups(ranked: List<RankedStream>, best: RankedStream?): List<Pair<String, List<RankedStream>>> {
    val eligible = ranked.filter { it.isEligible && it !== best }
    val passed = ranked.filter { !it.isEligible }
    fun res(r: RankedStream) = r.descriptor.resolution?.label
    val byRes = eligible.groupBy { res(it) ?: "Other" }
    val order = listOf("2160p", "4K", "1440p", "1080p", "720p", "480p")
    val keys = byRes.keys.sortedWith(compareBy { k -> order.indexOfFirst { k.contains(it, ignoreCase = true) }.let { if (it < 0) 99 else it } })
    return buildList {
        if (best != null && best in ranked) add("Best match" to listOf(best))
        keys.forEach { add(it to byRes.getValue(it)) }
        if (passed.isNotEmpty()) add("Not auto-played" to passed)
    }
}

/** A source's menu ([ActionsMenuArea]): where to play it, a rule from it, its link. */
@Composable
private fun sourceMenu(state: AppState, ranked: RankedStream): List<ContextMenuItem> {
    val clipboard = LocalClipboardManager.current
    val stream = ranked.stream
    val rules = state.settings.rankingRules
    return buildList {
        if (ExternalPlayer.canPlay(stream)) {
            add(ContextMenuItem(tr("Play")) { state.play(ranked) })
            if (com.fetch.desktop.player.embedded.LibMpv.available) add(ContextMenuItem(tr("Play in the built-in player")) { state.play(ranked, builtIn = true) })
            add(ContextMenuItem(tr("Play in mpv's window")) { state.play(ranked, builtIn = false) })
        }
        val addon = stream.addonName.trim()
        if (addon.isNotEmpty() && rules.preferredAddons.none { it.equals(addon, ignoreCase = true) }) {
            add(ContextMenuItem(tr("Prefer %1\$s", addon)) {
                state.applyRankingRule({ r -> r.copy(preferredAddons = listOf(addon) + r.preferredAddons.filterNot { it.equals(addon, ignoreCase = true) }) }, "$addon now ranks first")
            })
        }
        val group = state.releaseGroupOf(stream)
        if (group != null && rules.excludedReleaseGroups.none { it.equals(group, ignoreCase = true) }) {
            add(ContextMenuItem("Never auto-play $group") {
                state.applyRankingRule({ r ->
                    r.copy(
                        excludedReleaseGroups = r.excludedReleaseGroups.filterNot { it.equals(group, ignoreCase = true) } + group,
                        preferredReleaseGroups = r.preferredReleaseGroups.filterNot { it.equals(group, ignoreCase = true) }
                    )
                }, "$group won't be auto-played")
            })
        }
        ExternalPlayer.playableUrl(stream)?.let { url -> add(ContextMenuItem(tr("Copy link")) { clipboard.setText(AnnotatedString(url)) }) }
    }
}

/** The studios and networks behind a title, as logos that open their pages (TV: company logos). */
@Composable
private fun Companies(companies: List<Pair<MetaCompany, TmdbEntityKind>>, onOpen: (MetaCompany, TmdbEntityKind) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(tr("Production"), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = PageGutter))
        HoverPagedRow(arrowTop = 0.dp) { state ->
            LazyRow(state = state, contentPadding = PaddingValues(horizontal = PageGutter), horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.arrowKeyRow()) {
                items(companies) { (company, kind) ->
                    val interaction = remember { MutableInteractionSource() }
                    val hovered by interaction.collectIsHoveredAsState()
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(72.dp.withText())
                            .widthIn(min = 120.dp, max = 220.dp)
                            .clip(shape)
                            .background(if (company.logo != null) Color.White.copy(alpha = 0.92f) else FetchPalette.SurfaceRaised)
                            .border(if (hovered) 3.dp else 0.dp, if (hovered) FetchPalette.Accent else Color.Transparent, shape)
                            .fetchClickable(interaction, shape) { onOpen(company, kind) }
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                    ) {
                        if (company.logo != null) {
                            AsyncImage(model = company.logo, contentDescription = company.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        } else {
                            Text(company.name, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
}
