package com.fetch.tv.ui.screens.home

import android.util.Log
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.poster.CustomPosterScreen
import com.fetch.tv.core.poster.patternForScreen
import com.fetch.tv.core.poster.withCustomPosterUrls
import com.fetch.tv.core.tmdb.TmdbEnrichment
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.domain.model.FocusedPosterTrailerPlaybackTarget
import com.fetch.tv.domain.model.HomeImdbRatingsVisibility
import com.fetch.tv.domain.model.DetailImdbRatingsVisibility
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.TmdbSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class CoreLayoutPrefs(
    val kidsHome: Boolean,
    val simpleHome: Boolean = false,
    val heroSectionEnabled: Boolean,
    val posterLabelsEnabled: Boolean,
    val catalogAddonNameEnabled: Boolean,
    val catalogTypeSuffixEnabled: Boolean,
    val hideUnreleasedContent: Boolean,
    val showFullReleaseDate: Boolean
)

private data class FocusedBackdropPrefs(
    val expandEnabled: Boolean,
    val expandDelaySeconds: Int,
    val trailerEnabled: Boolean,
    val trailerMuted: Boolean,
    val trailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget
)

private data class LayoutUiPrefs(
    val kidsHome: Boolean,
    val simpleHome: Boolean = false,
    val heroSectionEnabled: Boolean,
    val posterLabelsEnabled: Boolean,
    val catalogAddonNameEnabled: Boolean,
    val catalogTypeSuffixEnabled: Boolean,
    val hideUnreleasedContent: Boolean,
    val showFullReleaseDate: Boolean,
    val modernLandscapePostersEnabled: Boolean,
    val alwaysShowLandscapeClearlogo: Boolean = false,
    val modernHeroFullScreenBackdropEnabled: Boolean,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
    val focusedBackdropExpandEnabled: Boolean,
    val focusedBackdropExpandDelaySeconds: Int,
    val focusedBackdropTrailerEnabled: Boolean,
    val focusedBackdropTrailerMuted: Boolean,
    val focusedBackdropTrailerPlaybackTarget: FocusedPosterTrailerPlaybackTarget,
    val posterCardWidthDp: Int,
    val posterCardHeightDp: Int,
    val posterCardCornerRadiusDp: Int
)

private data class ModernLayoutPrefs(
    val landscapePosters: Boolean,
    val fullScreenBackdrop: Boolean,
    val homeImdbRatingsVisibility: HomeImdbRatingsVisibility,
    val alwaysShowLandscapeClearlogo: Boolean,
    val detailImdbRatingsVisibility: DetailImdbRatingsVisibility = DetailImdbRatingsVisibility.SHOW_ALL,
)

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeLayoutPreferencesPipeline() {
    val coreLayoutPrefsFlow = combine(
        combine(
            layoutPreferenceDataStore.heroSectionEnabled,
            layoutPreferenceDataStore.posterLabelsEnabled,
            layoutPreferenceDataStore.catalogAddonNameEnabled,
            parentalControls.activeRestrictions.map { it.isKidsProfile }.distinctUntilChanged(),
            profileManager.activeProfileSimple
        ) { heroSectionEnabled, posterLabelsEnabled, catalogAddonNameEnabled, kidsHome, simple ->
            // Kids and Simple profiles get a Home of their own: no hero, and no addon names on the rows.
            val simpleHome = simple && !kidsHome
            val plainHome = kidsHome || simpleHome
            CoreLayoutPrefs(
                kidsHome = kidsHome,
                simpleHome = simpleHome,
                heroSectionEnabled = heroSectionEnabled && !plainHome,
                posterLabelsEnabled = posterLabelsEnabled,
                catalogAddonNameEnabled = catalogAddonNameEnabled && !plainHome,
                catalogTypeSuffixEnabled = true,
                hideUnreleasedContent = false,
                showFullReleaseDate = true
            )
        },
        layoutPreferenceDataStore.catalogTypeSuffixEnabled,
        layoutPreferenceDataStore.hideUnreleasedContent,
        layoutPreferenceDataStore.showFullReleaseDate
    ) { corePrefs, catalogTypeSuffixEnabled, hideUnreleasedContent, showFullReleaseDate ->
        corePrefs.copy(
            catalogTypeSuffixEnabled = catalogTypeSuffixEnabled && !corePrefs.kidsHome && !corePrefs.simpleHome,
            hideUnreleasedContent = hideUnreleasedContent,
            showFullReleaseDate = showFullReleaseDate
        )
    }

    val focusedBackdropPrefsFlow = combine(
        layoutPreferenceDataStore.focusedPosterBackdropExpandEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropExpandDelaySeconds,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerEnabled,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerMuted,
        layoutPreferenceDataStore.focusedPosterBackdropTrailerPlaybackTarget
    ) { expandEnabled, expandDelaySeconds, trailerEnabled, trailerMuted, trailerPlaybackTarget ->
        FocusedBackdropPrefs(
            expandEnabled = expandEnabled,
            expandDelaySeconds = expandDelaySeconds,
            trailerEnabled = trailerEnabled,
            trailerMuted = trailerMuted,
            trailerPlaybackTarget = trailerPlaybackTarget
        )
    }

    val modernLayoutPrefsFlow = combine(
        layoutPreferenceDataStore.modernLandscapePostersEnabled,
        layoutPreferenceDataStore.modernHeroFullScreenBackdropEnabled,
        layoutPreferenceDataStore.homeImdbRatingsVisibility,
        layoutPreferenceDataStore.alwaysShowLandscapeClearlogo,
        layoutPreferenceDataStore.detailImdbRatingsVisibility
    ) { landscapePosters, fullScreenBackdrop, homeImdbRatingsVisibility, alwaysShowLandscapeClearlogo, detailImdbRatingsVisibility ->
        ModernLayoutPrefs(
            landscapePosters = landscapePosters,
            fullScreenBackdrop = fullScreenBackdrop,
            homeImdbRatingsVisibility = homeImdbRatingsVisibility,
            alwaysShowLandscapeClearlogo = alwaysShowLandscapeClearlogo,
            detailImdbRatingsVisibility = detailImdbRatingsVisibility,
        )
    }

    val baseLayoutUiPrefsFlow = combine(
        coreLayoutPrefsFlow,
        focusedBackdropPrefsFlow,
        layoutPreferenceDataStore.posterCardWidthDp,
        layoutPreferenceDataStore.posterCardHeightDp,
        layoutPreferenceDataStore.posterCardCornerRadiusDp
    ) { corePrefs, focusedBackdropPrefs, posterCardWidthDp, posterCardHeightDp, posterCardCornerRadiusDp ->
        // Bigger cards on a kids or Simple Home, so there's less on screen and each is easier to pick.
        val cardScale = when {
            corePrefs.kidsHome -> KIDS_HOME_CARD_SCALE
            corePrefs.simpleHome -> SIMPLE_HOME_CARD_SCALE
            else -> 1f
        }
        LayoutUiPrefs(
            kidsHome = corePrefs.kidsHome,
            simpleHome = corePrefs.simpleHome,
            heroSectionEnabled = corePrefs.heroSectionEnabled,
            posterLabelsEnabled = corePrefs.posterLabelsEnabled,
            catalogAddonNameEnabled = corePrefs.catalogAddonNameEnabled,
            catalogTypeSuffixEnabled = corePrefs.catalogTypeSuffixEnabled,
            hideUnreleasedContent = corePrefs.hideUnreleasedContent,
            showFullReleaseDate = corePrefs.showFullReleaseDate,
            modernLandscapePostersEnabled = false,
            modernHeroFullScreenBackdropEnabled = true,
            homeImdbRatingsVisibility = HomeImdbRatingsVisibility.SHOW_ALL,
            focusedBackdropExpandEnabled = focusedBackdropPrefs.expandEnabled,
            focusedBackdropExpandDelaySeconds = focusedBackdropPrefs.expandDelaySeconds,
            focusedBackdropTrailerEnabled = focusedBackdropPrefs.trailerEnabled,
            focusedBackdropTrailerMuted = focusedBackdropPrefs.trailerMuted,
            focusedBackdropTrailerPlaybackTarget = focusedBackdropPrefs.trailerPlaybackTarget,
            posterCardWidthDp = (posterCardWidthDp * cardScale).toInt(),
            posterCardHeightDp = (posterCardHeightDp * cardScale).toInt(),
            posterCardCornerRadiusDp = posterCardCornerRadiusDp
        )
    }

    viewModelScope.launch {
        combine(
            baseLayoutUiPrefsFlow,
            modernLayoutPrefsFlow,
            profileManager.activeProfileId
        ) { basePrefs, modernPrefs, profileId ->
            basePrefs.copy(
                modernLandscapePostersEnabled = modernPrefs.landscapePosters,
                modernHeroFullScreenBackdropEnabled = modernPrefs.fullScreenBackdrop,
                homeImdbRatingsVisibility = modernPrefs.homeImdbRatingsVisibility,
                alwaysShowLandscapeClearlogo = modernPrefs.alwaysShowLandscapeClearlogo,
                detailImdbRatingsVisibility = modernPrefs.detailImdbRatingsVisibility,
            ) to profileId
        }
            // Keyed by profile too: the profile reset clears layoutPreferencesReady, and two
            // profiles with identical layout settings must still set it again (#809).
            .distinctUntilChanged()
            .debounce(300)
            .map { (prefs, _) -> prefs }
            .collectLatest { prefs ->
                // Modern cards carry their own title treatment, so poster labels stay off on Home.
                val effectivePosterLabelsEnabled = false
                val previousState = _uiState.value
                val shouldRefreshCatalogPresentation =
                    previousState.kidsHome != prefs.kidsHome ||
                        previousState.simpleHome != prefs.simpleHome ||
                        previousState.hideUnreleasedContent != prefs.hideUnreleasedContent ||
                        previousState.posterCardWidthDp != prefs.posterCardWidthDp ||
                        previousState.homeImdbRatingsVisibility != prefs.homeImdbRatingsVisibility
                _uiState.update {
                    it.copy(
                        layoutPreferencesReady = true,
                        kidsHome = prefs.kidsHome,
                        simpleHome = prefs.simpleHome,
                        heroSectionEnabled = prefs.heroSectionEnabled,
                        posterLabelsEnabled = effectivePosterLabelsEnabled,
                        catalogAddonNameEnabled = prefs.catalogAddonNameEnabled,
                        catalogTypeSuffixEnabled = prefs.catalogTypeSuffixEnabled,
                        hideUnreleasedContent = prefs.hideUnreleasedContent,
                        showFullReleaseDate = prefs.showFullReleaseDate,
                        modernLandscapePostersEnabled = prefs.modernLandscapePostersEnabled,
                        alwaysShowLandscapeClearlogo = prefs.alwaysShowLandscapeClearlogo,
                        modernHeroFullScreenBackdropEnabled = prefs.modernHeroFullScreenBackdropEnabled,
                        homeImdbRatingsVisibility = prefs.homeImdbRatingsVisibility,
                        detailImdbRatingsVisibility = prefs.detailImdbRatingsVisibility,
                        focusedPosterBackdropExpandEnabled = prefs.focusedBackdropExpandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = prefs.focusedBackdropExpandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = prefs.focusedBackdropTrailerEnabled,
                        focusedPosterBackdropTrailerMuted = prefs.focusedBackdropTrailerMuted,
                        focusedPosterBackdropTrailerPlaybackTarget = prefs.focusedBackdropTrailerPlaybackTarget,
                        posterCardWidthDp = prefs.posterCardWidthDp,
                        posterCardHeightDp = prefs.posterCardHeightDp,
                        posterCardCornerRadiusDp = prefs.posterCardCornerRadiusDp
                    )
                }
                if (shouldRefreshCatalogPresentation) {
                    scheduleUpdateCatalogRows()
                }
            }
    }
}

/** What Home's extra rows read besides uiState: Ready tonight, YouTube, the filter and #815's rows. */
private const val HOUR_MS = 60L * 60L * 1000L

private data class HomeExtraRowSources(
    val readyWatchlist: List<com.fetch.tv.domain.model.LibraryEntry>,
    val youTubeVideos: List<com.fetch.tv.data.youtube.YouTubeVideo>,
    val contentFilter: HomeContentFilter,
    val watchlist: List<com.fetch.tv.domain.model.LibraryEntry>,
    val chartKeys: Set<String>,
    val approvedTitlesOnly: Boolean,
    val liveNow: LiveNowGames
)

internal data class ContinueWatchingPosterInput(
    val enabled: Boolean,
    val pattern: String,
    val screens: Set<CustomPosterScreen>,
    val continueWatchingItems: List<ContinueWatchingItem>,
    val upcomingItems: List<ContinueWatchingItem>,
)

/**
 * Continue Watching's cards with the custom artwork applied. [continueWatchingItems] and
 * [upcomingItems] are the rows as shown (empty with Continue Watching turned off); the
 * `all` lists carry the same artwork whatever the switch, for rows that read the episodes
 * without being Continue Watching, as New episodes does (#815).
 */
internal data class ContinueWatchingPosterOverlay(
    val continueWatchingItems: List<ContinueWatchingItem>,
    val upcomingItems: List<ContinueWatchingItem>,
    val allContinueWatchingItems: List<ContinueWatchingItem> = continueWatchingItems,
    val allUpcomingItems: List<ContinueWatchingItem> = upcomingItems,
)

/**
 * [input] with its artwork applied by [withPosters], and Continue Watching's switch applied on
 * top: the artwork doesn't depend on whether the row shows.
 */
internal fun continueWatchingPosterOverlay(
    input: ContinueWatchingPosterInput,
    withPosters: (List<ContinueWatchingItem>, pattern: String) -> List<ContinueWatchingItem> =
        { items, pattern -> items.withCustomPosterUrls(pattern) }
): ContinueWatchingPosterOverlay {
    val pattern = patternForScreen(input.pattern, CustomPosterScreen.CONTINUE_WATCHING, input.screens)
    val continueWatching = withPosters(input.continueWatchingItems, pattern)
    val upcoming = withPosters(input.upcomingItems, pattern)
    return ContinueWatchingPosterOverlay(
        continueWatchingItems = if (input.enabled) continueWatching else emptyList(),
        upcomingItems = if (input.enabled) upcoming else emptyList(),
        allContinueWatchingItems = continueWatching,
        allUpcomingItems = upcoming,
    )
}

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeModernHomePresentationPipeline() {
    viewModelScope.launch {
        // Poster URLs are resolved only when the list or the pattern changes.
        // uiState also emits on focus and catalog updates; resolving there
        // reran placeholder replacement for every row on each scroll step.
        val posterOverlay = uiState
            .map { state ->
                ContinueWatchingPosterInput(
                    enabled = state.continueWatchingEnabled,
                    pattern = state.customPosterUrlPattern,
                    screens = state.customPosterEnabledScreens,
                    continueWatchingItems = state.continueWatchingItems,
                    upcomingItems = state.upcomingItems,
                )
            }
            .distinctUntilChanged()
            .map { input -> continueWatchingPosterOverlay(input) }
            .distinctUntilChanged()

        // The cache only emits once read; start empty so Home never waits on it.
        // Re-emitted on a timer too, so picks past their window leave Ready tonight.
        val bestMatches = bestMatchCacheDataStore.entries
            .onStart { emit(emptyMap()) }
            .combine(readinessTicks()) { entries, _ -> entries }

        combine(
            uiState,
            _currentLocaleTag,
            posterOverlay,
            bestMatches,
            combine(
                readyWatchlistCandidates,
                youTubeRow.videos,
                homeContentFilter,
                homeWatchlistEntries,
                combine(
                    layoutPreferenceDataStore.chartHomeCatalogKeys.onStart { emit(emptySet()) },
                    approvedTitlesOnlyMode.onStart { emit(false) },
                    liveNowRow.games
                ) { chartKeys, approvedOnly, liveNow -> Triple(chartKeys, approvedOnly, liveNow) }
            ) { readyWatchlist, videos, filter, watchlist, (chartKeys, approvedOnly, liveNow) ->
                HomeExtraRowSources(readyWatchlist, videos, filter, watchlist, chartKeys, approvedOnly, liveNow)
            }
        ) { state, localeTag, overlay, entries, sources ->
                val watchlist = sources.readyWatchlist
                val youTubeVideos = sources.youTubeVideos
                val contentFilter = sources.contentFilter
                val nowMs = System.currentTimeMillis()
                val readyKeys = readyBestMatchKeys(entries, nowMs)
                // New episodes reads Continue Watching's next-up cards: the followed shows and the
                // first episode of each not watched yet (#815). Re-read on each readiness tick,
                // so a card past the seven days leaves the row. It reads them whether or not the
                // Continue Watching row is turned on.
                val newEpisodes = personalRowItems(
                    items = newEpisodeItems(overlay.allContinueWatchingItems + overlay.allUpcomingItems, nowMs),
                    kidsHome = state.kidsHome,
                    approvedTitlesOnly = sources.approvedTitlesOnly
                ) { parentalControls.isAllowed(it.certificationQuery()) }
                val input = ModernHomePresentationInput(
                    homeRows = state.homeRows,
                    catalogRows = state.catalogRows,
                    becauseYouWatchedRows = state.becauseYouWatchedRows,
                    continueWatchingItems = overlay.continueWatchingItems,
                    upcomingItems = overlay.upcomingItems,
                    // Ready tonight is about sources, which a kids or Simple Home leaves out.
                    readyWatchlistMovies = if (state.plainHome) emptyList() else readyWatchlistMovies(
                        movies = watchlist,
                        readyKeys = readyKeys,
                        exceptKeys = overlay.continueWatchingItems.mapNotNull { it.bestMatchKey() }.toSet()
                    ),
                    youTubeVideos = youTubeVideos,
                    watchlistEntries = sources.watchlist,
                    newEpisodeItems = newEpisodes,
                    // Live TV is behind the parent's PIN, so a kids or Simple Home never shows games.
                    liveNow = if (state.plainHome) LiveNowGames() else sources.liveNow,
                    chartRowKeys = if (personalRowsAllowed(state.kidsHome, sources.approvedTitlesOnly)) {
                        sources.chartKeys
                    } else {
                        emptySet()
                    },
                    nowMs = nowMs,
                    kidsHome = state.kidsHome,
                    useLandscapePosters = state.modernLandscapePostersEnabled,
                    showCatalogTypeSuffix = state.catalogTypeSuffixEnabled,
                    showFullReleaseDate = state.showFullReleaseDate,
                    showImdbRatings = state.homeImdbRatingsVisibility.showRatings && !state.plainHome,
                    detailImdbRatingsVisibility = state.detailImdbRatingsVisibility,
                    localeTag = localeTag,
                    contentFilter = contentFilter,
                    watchedStatus = state.movieWatchedStatus,
                    spotlightDay = spotlightDay()
                )
                if (state.simpleHome) input.forSimpleHome() else input
            }
            // Rows compare by reference, not content: the pipeline only swaps a row list when
            // it changed (an equal rebuild keeps the old reference), so this stays cheap and
            // still lets per-item writes such as MDBList ratings reach the carousel rows.
            .distinctUntilChanged { old, new ->
                old.homeRows === new.homeRows
                    && old.becauseYouWatchedRows == new.becauseYouWatchedRows
                    && old.continueWatchingItems == new.continueWatchingItems
                    && old.upcomingItems == new.upcomingItems
                    && old.readyWatchlistMovies == new.readyWatchlistMovies
                    && old.youTubeVideos == new.youTubeVideos
                    && old.watchlistEntries == new.watchlistEntries
                    && old.newEpisodeItems == new.newEpisodeItems
                    && old.liveNow == new.liveNow
                    && old.chartRowKeys == new.chartRowKeys
                    // New episodes' "Aired today" must turn to "Aired yesterday" overnight.
                    && (old.newEpisodeItems.isEmpty() || old.nowMs / HOUR_MS == new.nowMs / HOUR_MS)
                    && old.kidsHome == new.kidsHome
                    && old.simpleHome == new.simpleHome
                    && old.useLandscapePosters == new.useLandscapePosters
                    && old.showCatalogTypeSuffix == new.showCatalogTypeSuffix
                    && old.showFullReleaseDate == new.showFullReleaseDate
                    && old.showImdbRatings == new.showImdbRatings
                    && old.detailImdbRatingsVisibility == new.detailImdbRatingsVisibility
                    && old.localeTag == new.localeTag
                    && old.contentFilter == new.contentFilter
                    && old.watchedStatus == new.watchedStatus
                    && old.spotlightDay == new.spotlightDay
                    && old.catalogRows === new.catalogRows
            }
            .debounce {
                // Use a longer debounce while catalogs are still loading to
                // avoid repeated expensive presentation builds during the
                // initial burst of catalog arrivals.
                if (catalogsLoadInProgress) 300L else 80L
            }
            .collectLatest { input ->
                publishBuiltInRowsWithContent(input.builtInRowsWithContent())
                val shouldWarmStart = _modernHomePresentation.value.rows.list.isEmpty()
                val visibleCatalogRowCount = input.catalogRows.count { it.items.isNotEmpty() }
                val warmStartCatalogRowCount = if (input.continueWatchingItems.isNotEmpty()) 2 else 3

                if (shouldWarmStart && visibleCatalogRowCount > warmStartCatalogRowCount) {
                    val warmStartPresentation = withContext(Dispatchers.Default) {
                        buildModernHomePresentation(
                            input = input,
                            cache = modernCarouselRowBuildCache,
                            context = appContext,
                            maxCatalogRows = warmStartCatalogRowCount
                        )
                    }
                    if (_modernHomePresentation.value != warmStartPresentation) {
                        _modernHomePresentation.value = warmStartPresentation
                    }
                }

                val presentation = withContext(Dispatchers.Default) {
                    buildModernHomePresentation(
                        input = input,
                        cache = modernCarouselRowBuildCache,
                        context = appContext
                    )
                }
                if (_modernHomePresentation.value != presentation) {
                    _modernHomePresentation.value = presentation
                }
            }
    }
}

/**
 * Tells the catalog side which built-in rows (#815) have titles, so a Home whose only content is
 * one of them counts as having content. Once the catalogs have settled, the rows are re-checked so
 * a load error or "No catalogs" set before the titles came in is cleared (or set again).
 */
private fun HomeViewModel.publishBuiltInRowsWithContent(withContent: Set<com.fetch.tv.domain.model.HomeBuiltInRow>) {
    if (_uiState.value.builtInRowsWithContent == withContent) return
    _uiState.update { it.copy(builtInRowsWithContent = withContent) }
    if (!_uiState.value.isLoading) scheduleUpdateCatalogRows()
}

internal fun HomeViewModel.observeExternalMetaPrefetchPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.preferExternalMetaAddonDetail
            .collectLatest { enabled ->
                externalMetaPrefetchEnabled = enabled
                if (!enabled) {
                    externalMetaPrefetchInFlightIds.clear()
                }
            }
    }
}

internal fun HomeViewModel.requestTrailerPreviewPipeline(item: MetaPreview) {
    requestTrailerPreviewPipeline(
        itemId = item.id,
        title = item.name,
        releaseInfo = item.releaseInfo,
        apiType = item.apiType,
        fallbackYtId = item.trailerYtIds.firstOrNull()
    )
}

internal fun HomeViewModel.requestTrailerPreviewPipeline(
    itemId: String,
    title: String,
    releaseInfo: String?,
    apiType: String,
    fallbackYtId: String? = null
) {
    if (startupGracePeriodActive) return
    if (ServerItemRef.isServerId(itemId)) return

    // Resolve fallbackYtId from catalog item if not provided
    val resolvedFallbackYtId = fallbackYtId ?: findCatalogItemById(itemId)?.trailerYtIds?.firstOrNull()

    // Only the focused item's lookup proceeds after the debounce; a job whose item lost focus
    // treats itself as stale.
    activeTrailerPreviewItemId = itemId

    if (trailerPreviewNegativeCache.contains(itemId)) return
    if (trailerPreviewUrlsState.containsKey(itemId)) return

    // In-flight work is keyed by the job itself, not by a loading-id set. A cancelled job can
    // sit in a blocking OkHttp call for seconds after focus moved on, and its id used to stay
    // "loading" for that long: an A -> B -> A flick hit the early return, B's job then exited as
    // stale, and nothing resolved A until focus changed again (#746). A cancelled job is never
    // active, so only a live lookup for this same item is reused.
    val inFlight = trailerPreviewJob
    if (isTrailerPreviewLookupReusable(inFlight, trailerPreviewJobItemId, itemId)) return
    inFlight?.cancel()

    trailerPreviewJobItemId = itemId
    trailerPreviewJob = viewModelScope.launch(Dispatchers.IO) {
        // Debounce: wait for focus to settle before hitting network
        delay(180)

        if (activeTrailerPreviewItemId != itemId) {
            return@launch
        }
        if (!trailerService.automaticLookupsEnabled()) return@launch

        val tmdbId = try {
            tmdbService.ensureTmdbId(itemId, apiType)
        } catch (_: Exception) {
            null
        }

        val trailerSource = trailerService.getTrailerPlaybackSource(
            title = title,
            year = extractYear(releaseInfo),
            tmdbId = tmdbId,
            type = apiType
        )

        withContext(Dispatchers.Main) {
            if (trailerSource?.videoUrl.isNullOrBlank()) {
                val fallbackSource = resolvedFallbackYtId?.let { ytId ->
                    trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                        youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                        title = title,
                        year = extractYear(releaseInfo)
                    )
                }
                if (fallbackSource?.videoUrl != null) {
                    if (trailerPreviewUrlsState[itemId] != fallbackSource.videoUrl) {
                        trailerPreviewUrlsState[itemId] = fallbackSource.videoUrl
                    }
                    val fallbackAudio = fallbackSource.audioUrl
                    if (fallbackAudio.isNullOrBlank()) {
                        trailerPreviewAudioUrlsState.remove(itemId)
                    } else if (trailerPreviewAudioUrlsState[itemId] != fallbackAudio) {
                        trailerPreviewAudioUrlsState[itemId] = fallbackAudio
                    }
                } else {
                    // While YouTube is rate limiting, a miss isn't remembered, so the
                    // trailer comes back on a later focus once the pause is over.
                    if (!trailerService.isRateLimited()) {
                        trailerPreviewNegativeCache.add(itemId)
                    }
                    trailerPreviewUrlsState.remove(itemId)
                    trailerPreviewAudioUrlsState.remove(itemId)
                }
            } else {
                val videoUrl = trailerSource.videoUrl
                if (trailerPreviewUrlsState[itemId] != videoUrl) {
                    trailerPreviewUrlsState[itemId] = videoUrl
                }
                val audioUrl = trailerSource.audioUrl
                if (audioUrl.isNullOrBlank()) {
                    trailerPreviewAudioUrlsState.remove(itemId)
                } else if (trailerPreviewAudioUrlsState[itemId] != audioUrl) {
                    trailerPreviewAudioUrlsState[itemId] = audioUrl
                }
            }
        }
    }
}

/**
 * Whether a trailer preview request for [itemId] can ride on [inFlight] instead of starting a
 * new lookup: only while that job is still active (not cancelled or finished) and was started
 * for the same item.
 */
internal fun isTrailerPreviewLookupReusable(inFlight: Job?, inFlightItemId: String?, itemId: String): Boolean =
    inFlight?.isActive == true && inFlightItemId == itemId

/**
 * What an external meta prefetch produced. A failed fetch must be distinguishable from an addon
 * that answered with nothing to add: the first is retried on the next focus, the second is not.
 * Both used to collapse to null, so one unreachable addon suppressed enrichment for the session.
 *
 * Callers own the in-flight id: they claim it before launching and release it on completion.
 */
private sealed interface ExternalMetaOutcome {
    data class Resolved(val meta: Meta) : ExternalMetaOutcome
    /**
     * The addons answered and there is nothing more to fetch: either the catalog item is already
     * sufficient, or no addon carries this item. Both are final, so neither is retried.
     */
    object Final : ExternalMetaOutcome
    object Failed : ExternalMetaOutcome
}

/**
 * Whether an external meta fetch is still outstanding. A TMDB success must not stand in for one
 * that has not resolved, and both gates ask this rather than keeping their own copy of the rule.
 */
private fun HomeViewModel.externalEnrichmentOutstanding(itemId: String): Boolean =
    externalMetaPrefetchEnabled && itemId !in prefetchedExternalMetaIds

private suspend fun HomeViewModel.fetchExternalMetaOutcome(item: MetaPreview): ExternalMetaOutcome =
    try {
        val result = metaRepository.getMetaFromAllAddons(item.apiType, item.id, item.sourceAddonBaseUrl)
            .first { it is NetworkResult.Success || it is NetworkResult.Error }
        when {
            result is NetworkResult.Success -> ExternalMetaOutcome.Resolved(result.data)
            result is NetworkResult.Error &&
                (result.code == NetworkResult.SOURCE_SUFFICIENT_CODE ||
                    result.code == NetworkResult.META_NOT_FOUND_CODE) ->
                ExternalMetaOutcome.Final
            else -> ExternalMetaOutcome.Failed
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The repository reports request failures as NetworkResult.Error, so this is the path it
        // does not promise: anything thrown outside its own per-addon handling. It used to leave
        // the launched enrichment coroutine to fail with it, which loses the focus pipeline for
        // that item. Treating it as Failed keeps the outcome exhaustive and lets the next focus
        // retry, which is what any other failure does.
        Log.w(HomeViewModel.TAG, "External meta fetch threw for ${item.id}: ${e.message}")
        ExternalMetaOutcome.Failed
    }

internal fun HomeViewModel.onItemFocusPipeline(item: MetaPreview) {
    if (startupGracePeriodActive) {
        deferredEnrichItem = item
        return
    }
    if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) {
        // Only external enrichment re-opens this gate, so a cached external result still shuts out
        // an unresolved TMDB fetch. That is unchanged from before and deliberate: TMDB is never
        // marked prefetched when an item has no TMDB match, so gating on it too would re-enter on
        // every focus and call ensureTmdbId each time. Fixing it needs a terminal marker for TMDB
        // first. The fetches below are gated per source, so re-entering issues only the external
        // request.
        if (!externalEnrichmentOutstanding(item.id)) {
            // Ensure enrichedPreviews contains this item so the UI can display
            // hero data immediately (e.g. when adjacent prefetch resolved it
            // before the user focused on it).
            if (item.id !in _enrichedPreviews.value) {
                var enriched = findCatalogItemById(item.id) ?: item
                // Preserve MDBList ratings from batch prefetch if the catalog
                // snapshot lost them (e.g. row rebuild between batch and focus).
                if (enriched.mdbListRatings == null) {
                    val existing = _enrichedPreviews.value[item.id]
                    val existingRatings = existing?.mdbListRatings
                    if (existing != null && existingRatings != null) {
                        enriched = enriched.copy(
                            mdbListRatings = existingRatings,
                            mdbListRatingOrder = existing.mdbListRatingOrder,
                            imdbRating = existingRatings.imdb?.toFloat() ?: enriched.imdbRating
                        )
                    }
                }
                addEnrichedPreview(item.id, enriched)
            }
            if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
            // Still prefetch full meta in background for instant detail screen.
            if (item.id !in backgroundMetaPrefetchedIds) {
                backgroundMetaPrefetchedIds.add(item.id)
                viewModelScope.launch {
                    metaRepository.getMetaFromAllAddons(
                        type = item.apiType,
                        id = item.id
                    ).first { it !is NetworkResult.Loading }
                }
            }
            return
        }
    }
    if (pendingTmdbEnrichItemId == item.id) return

    // Clear enriching for previous item immediately when focus moves away
    if (_enrichingItemId.value != null && _enrichingItemId.value != item.id) {
        setEnrichingItemId(null)
    }

    val tmdbEnabledForCurrentLayout = currentTmdbSettings.enabled && currentTmdbSettings.modernHomeEnabled
    val willEnrich = tmdbEnabledForCurrentLayout || externalMetaPrefetchEnabled

    pendingTmdbEnrichItemId = item.id
    tmdbEnrichFocusJob?.cancel()
    tmdbEnrichFocusJob = viewModelScope.launch(Dispatchers.IO) {
        delay(HomeViewModel.EXTERNAL_META_PREFETCH_FOCUS_DEBOUNCE_MS)
        if (pendingTmdbEnrichItemId != item.id) {
            if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
            return@launch
        }
        // Don't hide the hero if we already have enriched data for this item.
        // The enrichment can proceed in the background without visual disruption.
        val alreadyEnriched = item.id in _enrichedPreviews.value
        if (willEnrich && !alreadyEnriched) setEnrichingItemId(item.id)
        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) {
            if (!externalEnrichmentOutstanding(item.id)) {
                if (_enrichingItemId.value == item.id) setEnrichingItemId(null)
                // Still prefetch full meta in background for instant detail screen.
                if (item.id !in backgroundMetaPrefetchedIds) {
                    backgroundMetaPrefetchedIds.add(item.id)
                    launch {
                        metaRepository.getMetaFromAllAddons(
                            type = item.apiType,
                            id = item.id
                        ).first { it !is NetworkResult.Loading }
                    }
                }
                return@launch
            }
        }

        try {
            // Launch TMDB and external meta addon fetch in parallel.
            // Which sources are used depends on settings:
            // - tmdbEnabledForCurrentLayout: controls TMDB enrichment
            // - externalMetaPrefetchEnabled: controls external meta addon fetch
            val tmdbDeferred = if (tmdbEnabledForCurrentLayout && item.id !in prefetchedTmdbIds) {
                val tmdbId = runSuspendCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                if (tmdbId != null) async {
                    runSuspendCatching {
                        tmdbMetadataService.fetchEnrichment(
                            tmdbId = tmdbId,
                            contentType = item.type,
                            language = currentTmdbSettings.language
                        )
                    }.getOrNull()
                } else null
            } else null


            val externalMetaDeferred = if (externalMetaPrefetchEnabled &&
                item.id !in prefetchedExternalMetaIds &&
                externalMetaPrefetchInFlightIds.add(item.id)
            ) {
                // The id is claimed here, in the enclosing coroutine, but released when the
                // deferred completes rather than inside its body. A focus that moves on during
                // the debounce cancels this job before the body runs, and a body that never runs
                // never reaches its own finally, which would strand the id in the in-flight set
                // and block every later fetch for that item.
                async { fetchExternalMetaOutcome(item) }
                    .also { d -> d.invokeOnCompletion { externalMetaPrefetchInFlightIds.remove(item.id) } }
            } else null

            val tmdbEnrichment = tmdbDeferred?.await()
            val externalOutcome = externalMetaDeferred?.await()
            val externalMeta = (externalOutcome as? ExternalMetaOutcome.Resolved)?.meta

            if (tmdbEnrichment != null) prefetchedTmdbIds.add(item.id)
            if (externalOutcome != null && externalOutcome != ExternalMetaOutcome.Failed) {
                prefetchedExternalMetaIds.add(item.id)
            }

            // Merge results: apply external meta first (base layer), then TMDB on top
            // respecting which TMDB settings are enabled.
            if (externalMeta != null) {
                updateCatalogItemWithMeta(item.id, externalMeta)
            }
            if (tmdbEnrichment != null) {
                updateCatalogItemWithTmdb(item.id, tmdbEnrichment)
            }

            // If neither source produced anything, mark enrichment in previews
            // so UI doesn't keep showing spinner. Skip titles a merge already reached: a row
            // loaded after that merge carries raw data, and publishing it would downgrade them.
            if (tmdbEnrichment == null && externalMeta == null && item.id !in enrichmentMergedIds) {
                var preview = findCatalogItemById(item.id) ?: item
                // Preserve MDBList ratings from batch prefetch.
                if (preview.mdbListRatings == null) {
                    val existing = _enrichedPreviews.value[item.id]
                    val existingRatings = existing?.mdbListRatings
                    if (existing != null && existingRatings != null) {
                        preview = preview.copy(
                            mdbListRatings = existingRatings,
                            mdbListRatingOrder = existing.mdbListRatingOrder,
                            imdbRating = existingRatings.imdb?.toFloat() ?: preview.imdbRating
                        )
                    }
                }
                if (_enrichedPreviews.value[item.id] != preview) addEnrichedPreview(item.id, preview)
            }

            // Always prefetch full meta in background for instant detail screen loading.
            if (item.id !in backgroundMetaPrefetchedIds) {
                backgroundMetaPrefetchedIds.add(item.id)
                viewModelScope.launch {
                    metaRepository.getMetaFromAllAddons(
                        type = item.apiType,
                        id = item.id
                    ).first { it !is NetworkResult.Loading }
                }
            }

            // Warm up watch progress pipeline so detail screen reads are fast.
            viewModelScope.launch {
                watchProgressRepository.getAllEpisodeProgress(item.id.substringBefore(":")).first()
            }

        } finally {
            // Release the claim only if it is still ours: a later focus may have claimed another item.
            if (pendingTmdbEnrichItemId == item.id) pendingTmdbEnrichItemId = null
            if (_enrichingItemId.value == item.id) {
                setEnrichingItemId(null)
                // If enrichment completed but no enriched data exists for this item,
                // mark it as failed so the UI can show addon data immediately.
                if (item.id !in _enrichedPreviews.value &&
                    item.id !in prefetchedExternalMetaIds &&
                    item.id !in prefetchedTmdbIds) {
                    markEnrichmentFailed(item.id)
                }
            }
        }
    }
}

/**
 * Shares the fetch with the focused path but deliberately not its gate: an item whose TMDB fetch
 * succeeded is skipped here even when external metadata is outstanding. Adjacent prefetch is
 * opportunistic and the focused path retries anyway, so aligning the two would only add requests.
 */
internal fun HomeViewModel.preloadAdjacentItemPipeline(item: MetaPreview) {
    if (startupGracePeriodActive) return
    if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return
    if (pendingTmdbEnrichItemId == item.id || pendingAdjacentPrefetchItemId == item.id) return

    pendingAdjacentPrefetchItemId = item.id
    adjacentItemPrefetchJob?.cancel()
    adjacentItemPrefetchJob = viewModelScope.launch(Dispatchers.IO) {
        val tmdbEnabledForCurrentLayout = currentTmdbSettings.enabled && currentTmdbSettings.modernHomeEnabled
        delay(HomeViewModel.EXTERNAL_META_PREFETCH_ADJACENT_DEBOUNCE_MS)
        if (pendingAdjacentPrefetchItemId != item.id) return@launch

        if (item.id in prefetchedTmdbIds || item.id in prefetchedExternalMetaIds) return@launch

        try {
            // Launch TMDB and external meta addon fetch in parallel (same as focused pipeline).
            val tmdbDeferred = if (tmdbEnabledForCurrentLayout) {
                val tmdbId = runSuspendCatching { tmdbService.ensureTmdbId(item.id, item.apiType) }.getOrNull()
                if (tmdbId != null) async {
                    runSuspendCatching {
                        tmdbMetadataService.fetchEnrichment(
                            tmdbId = tmdbId,
                            contentType = item.type,
                            language = currentTmdbSettings.language
                        )
                    }.getOrNull()
                } else null
            } else null

            val externalMetaDeferred = if (externalMetaPrefetchEnabled &&
                item.id !in prefetchedExternalMetaIds &&
                externalMetaPrefetchInFlightIds.add(item.id)
            ) {
                // The id is claimed here, in the enclosing coroutine, but released when the
                // deferred completes rather than inside its body. A focus that moves on during
                // the debounce cancels this job before the body runs, and a body that never runs
                // never reaches its own finally, which would strand the id in the in-flight set
                // and block every later fetch for that item.
                async { fetchExternalMetaOutcome(item) }
                    .also { d -> d.invokeOnCompletion { externalMetaPrefetchInFlightIds.remove(item.id) } }
            } else null

            val tmdbEnrichment = tmdbDeferred?.await()
            val externalOutcome = externalMetaDeferred?.await()
            val externalMeta = (externalOutcome as? ExternalMetaOutcome.Resolved)?.meta

            if (tmdbEnrichment != null) prefetchedTmdbIds.add(item.id)
            if (externalOutcome != null && externalOutcome != ExternalMetaOutcome.Failed) {
                prefetchedExternalMetaIds.add(item.id)
            }

            if (externalMeta != null) {
                updateCatalogItemWithMeta(item.id, externalMeta)
            }
            if (tmdbEnrichment != null) {
                updateCatalogItemWithTmdb(item.id, tmdbEnrichment)
            }

            // MDBList ratings are handled by batch row prefetch
            // (see HomeViewModelMdbListBatchPrefetch.kt).

            if (tmdbEnrichment == null && externalMeta == null) {
                addEnrichedPreview(item.id, item)
            }

            // Background prefetch for detail screen cache.
            if (item.id !in backgroundMetaPrefetchedIds) {
                backgroundMetaPrefetchedIds.add(item.id)
                viewModelScope.launch {
                    metaRepository.getMetaFromAllAddons(
                        type = item.apiType,
                        id = item.id
                    ).first { it !is NetworkResult.Loading }
                }
            }

        } finally {
            if (pendingAdjacentPrefetchItemId == item.id) {
                pendingAdjacentPrefetchItemId = null
            }
        }
    }
}

private fun HomeViewModel.updateCatalogItemWithTmdb(itemId: String, enrichment: TmdbEnrichment) {
    enrichmentMergedIds.add(itemId)
    fun mergeItem(currentItem: MetaPreview): MetaPreview {
        var merged = currentItem
        if (currentTmdbSettings.useBasicInfo) {
            merged = merged.copy(
                name = enrichment.localizedTitle ?: merged.name,
                description = enrichment.description ?: merged.description,
                genres = if (enrichment.genres.isNotEmpty()) enrichment.genres else merged.genres
            )
        }
        if (currentTmdbSettings.useArtwork) {
            merged = merged.copy(
                background = enrichment.backdrop ?: merged.background,
                logo = enrichment.logo ?: merged.logo
            )
        }
        if (currentTmdbSettings.useDetails) {
            merged = merged.copy(
                runtime = enrichment.runtimeMinutes?.toString() ?: merged.runtime,
                ageRating = enrichment.ageRating ?: merged.ageRating,
                status = enrichment.status ?: merged.status
            )
        }
        return merged
    }

    updateIndexedCatalogItem(itemId, ::mergeItem)
    clearEnrichmentFailure(itemId)

    findCatalogItemById(itemId)?.let { enriched ->
        addEnrichedPreview(itemId, enriched)
    }
}

/** Applies a batch of MDBList ratings in one state update (TheShield2594/fetch#823). */
internal fun HomeViewModel.updateCatalogItemsMdbListRatings(
    ratingsById: Map<String, com.fetch.tv.domain.model.MDBListRatings>
) {
    if (ratingsById.isEmpty()) return
    val order = currentMdbListSettings.ratingOrder
    fun mergeItem(currentItem: MetaPreview): MetaPreview {
        val ratings = ratingsById[currentItem.id] ?: return currentItem
        return currentItem.copy(
            mdbListRatings = ratings,
            mdbListRatingOrder = order,
            imdbRating = ratings.imdb?.toFloat() ?: currentItem.imdbRating
        )
    }

    ratingsById.keys.forEach { itemId -> updateIndexedCatalogItem(itemId, ::mergeItem) }
    // MDB ratings must reach catalogRows so the carousel presentation rebuild picks them up.
    _uiState.update { state ->
        var changed = false
        val updatedRows = state.catalogRows.map { row ->
            if (row.items.none { it.id in ratingsById }) return@map row
            var rowChanged = false
            val items = row.items.map { item ->
                val merged = mergeItem(item)
                if (merged != item) rowChanged = true
                merged
            }
            if (rowChanged) {
                changed = true
                row.copy(items = items)
            } else {
                row
            }
        }
        if (changed) state.copy(catalogRows = updatedRows) else state
    }

    ratingsById.keys.forEach { itemId ->
        val existing = _enrichedPreviews.value[itemId] ?: return@forEach
        val enriched = findCatalogItemById(itemId)
        if (enriched != null && enriched != existing) {
            addEnrichedPreview(itemId, enriched)
        }
    }
}

private fun HomeViewModel.updateCatalogItemWithMeta(itemId: String, meta: Meta) {
    enrichmentMergedIds.add(itemId)
    val incomingTrailerYtIds = meta.trailerYtIds
    val seasonCount = meta.videos
        .asSequence()
        .mapNotNull { it.season }
        .filter { it > 0 }
        .distinct()
        .count()
        .takeIf { it > 0 }

    fun mergeItem(currentItem: MetaPreview): MetaPreview = currentItem.copy(
        background = meta.backdropUrl ?: currentItem.backdropUrl,
        logo = meta.logo ?: currentItem.logo,
        description = meta.description ?: currentItem.description,
        imdbRating = meta.imdbRating ?: currentItem.imdbRating,
        genres = if (meta.genres.isNotEmpty()) meta.genres else currentItem.genres,
        runtime = meta.runtime ?: currentItem.runtime,
        status = meta.status ?: currentItem.status,
        ageRating = meta.ageRating ?: currentItem.ageRating,
        language = meta.language ?: currentItem.language,
        country = meta.country ?: currentItem.country,
        seasonCount = seasonCount ?: currentItem.seasonCount,
        trailerYtIds = if (incomingTrailerYtIds.isNotEmpty()) incomingTrailerYtIds else currentItem.trailerYtIds
    )

    updateIndexedCatalogItem(itemId, ::mergeItem)
    clearEnrichmentFailure(itemId)

    findCatalogItemById(itemId)?.let { enriched ->
        addEnrichedPreview(itemId, enriched)
    }

    // If external meta brought new trailerYtIds and the item has no trailer resolved yet, retry.
    // Only retry if this item is currently focused — avoid prefetching trailers for adjacent items.
    if (incomingTrailerYtIds.isNotEmpty() && !trailerPreviewUrlsState.containsKey(itemId) && activeTrailerPreviewItemId == itemId) {
        trailerPreviewNegativeCache.remove(itemId)
        // Cancel any in-flight lookup for this item so it can't overwrite the retry result
        // with a negative cache entry, and so the retry starts a fresh lookup with the new ids.
        trailerPreviewJob?.cancel()
        val currentItem = findCatalogItemById(itemId) ?: return
        requestTrailerPreviewPipeline(currentItem)
    }
}
