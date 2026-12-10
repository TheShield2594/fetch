package com.fetch.tv.ui.screens.discover

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.util.isUnreleased
import com.fetch.tv.data.local.DiscoverSelectionDataStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.model.requiredBrowseExtraArgs
import com.fetch.tv.domain.model.requiresExtra
import com.fetch.tv.domain.model.skipStep
import com.fetch.tv.domain.model.supportsExtra
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import com.fetch.tv.ui.screens.search.LibraryIds
import com.fetch.tv.ui.screens.search.libraryIdSet
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import javax.inject.Inject

/**
 * Discover: one grid per content type (#861, split from the Search view model). Movies and series
 * come from TMDB when TMDB is on, which takes the genre, year, rating and sort (DiscoverTmdb.kt);
 * every other type, and movies and series without TMDB, merge every browsable addon and
 * media-server catalog of the type, which take the genre alone. Hide watched runs on the device.
 */
@HiltViewModel
class DiscoverViewModel @Inject constructor(
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val serverCatalog: ServerCatalog,
    metaRepository: com.fetch.tv.domain.repository.MetaRepository,
    private val discoverSelectionDataStore: DiscoverSelectionDataStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val watchProgressRepository: com.fetch.tv.domain.repository.WatchProgressRepository,
    watchedSeriesStateHolder: com.fetch.tv.data.local.WatchedSeriesStateHolder,
    val posterOptions: com.fetch.tv.ui.components.posteroptions.PosterOptionsController,
    private val parentalControls: com.fetch.tv.core.parental.ParentalControls,
    libraryRepository: com.fetch.tv.domain.repository.LibraryRepository,
    /** "Not interested" titles (#650), left out of the grid and the shelves. */
    private val titleVisibility: com.fetch.tv.core.hidden.TitleVisibilityFilter,
    /** Movies and series through TMDB, when the build has a key and TMDB metadata is on. */
    private val tmdbDiscover: DiscoverTmdbSource,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(DiscoverUiState())

    /** The grid as shown: the profile's certification limit and "Not interested" applied on the way out. */
    val uiState: StateFlow<DiscoverUiState> =
        combine(_uiState, parentalControls.filterRevision, titleVisibility.visibility) { state, _, visibility ->
            state.filteredForProfile(parentalControls).withoutNotInterested(visibility)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, DiscoverUiState())

    /** Discover's paging state; replaced only through [updatePaging]. */
    private val paging = MutableStateFlow(DiscoverPaging())

    /** Applies [transform] to the paging state and returns the result. */
    private fun updatePaging(transform: (DiscoverPaging) -> DiscoverPaging): DiscoverPaging {
        paging.update(transform)
        return paging.value
    }

    /** Ids of the titles in the library, for the cards' bookmark (#857). */
    val libraryIds: StateFlow<Set<String>> = libraryRepository.libraryItems
        .map { entries -> libraryIdSet(entries.map { LibraryIds(it.id, it.type, it.imdbId, it.tmdbId) }) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    private val _watchedMovieIds = MutableStateFlow<Set<String>>(emptySet())
    val watchedMovieIds: StateFlow<Set<String>> = _watchedMovieIds.asStateFlow()
    val watchedSeriesIds: StateFlow<Set<String>> = watchedSeriesStateHolder.fullyWatchedSeriesIds

    /** Saved watch progress (0..1) by content id, for the bar along a card's edge (#854). */
    val progressByContentId: StateFlow<Map<String, Float>> =
        flow { emitAll(watchProgressRepository.continueWatching) }
            .map { com.fetch.tv.ui.screens.library.libraryProgressByContentId(it) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * Whether Play/Pause on a card may start it without its detail page (#857): not on a kids
     * profile or one with parental limits, as on Home (#812).
     */
    val quickPlayAllowed: StateFlow<Boolean> by lazy {
        parentalControls.activeRestrictions
            .map { !it.isKidsProfile && !it.isRestricted }
            .distinctUntilChanged()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    }

    private val metaPrefetcher =
        com.fetch.tv.ui.components.FocusMetaPrefetcher(viewModelScope, metaRepository, watchProgressRepository)

    /** Warms the meta cache for a focused card, so its detail page opens at once (debounced). */
    fun prefetchMetaOnFocus(id: String, type: String) = metaPrefetcher.prefetch(id, type)

    private var fetchJob: Job? = null
    private var filtersJob: Job? = null
    /** The one observer of the browsable catalogs; Retry starts it again after a failed read. */
    private var catalogsJob: Job? = null
    private var hideUnreleasedContent = false

    /**
     * Goes up on every change to the type, genre or filters, so a stored selection read in the
     * background is applied only when nothing was changed while it was read.
     */
    private var selectionRevision = 0L

    /**
     * A saved genre for the selected type that can't be shown yet because the type's genre list
     * hasn't loaded (TMDB's timed out or failed). Saving the filters keeps it, so a filter changed
     * before Retry doesn't lose it, and Retry puts it back once the genres are in. Picking a genre,
     * "All genres" included, Reset and a type change all replace it.
     */
    private var pendingGenre: String? = null

    /** [genre] when [offered] is empty (not loaded yet) and so can't say whether it still exists. */
    private fun pendingGenreFor(genre: String?, offered: List<String>): String? =
        genre?.takeIf { offered.isEmpty() }

    /** Type and catalog the Trending shelf was last loaded for, so a filter change doesn't refetch it. */
    private var trendingKey: List<String>? = null
    private var trendingShownKey: List<String>? = null
    private var trendingJob: Job? = null

    /** The clock the stale-results check reads; tests move it on. */
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    /** Whether a title is watched, for Hide watched (#857). */
    private val isWatched: (MetaPreview) -> Boolean = { item ->
        com.fetch.tv.ui.util.isTitleWatched(item.id, item.apiType, _watchedMovieIds.value, watchedSeriesIds.value, item.imdbId)
    }

    init {
        posterOptions.bind(viewModelScope)
        viewModelScope.launch {
            watchProgressRepository.observeWatchedMovieIds()
                .collect { ids ->
                    _watchedMovieIds.value = ids
                    refilterForWatched()
                }
        }
        viewModelScope.launch {
            watchedSeriesIds.drop(1).collect { refilterForWatched() }
        }
        viewModelScope.launch {
            combine(
                layoutPreferenceDataStore.posterCardWidthDp,
                layoutPreferenceDataStore.posterLabelsEnabled,
                layoutPreferenceDataStore.posterCardCornerRadiusDp
            ) { widthDp, labelsEnabled, cornerRadiusDp -> Triple(widthDp, labelsEnabled, cornerRadiusDp) }
                .collectLatest { (widthDp, labelsEnabled, cornerRadiusDp) ->
                    _uiState.update {
                        it.copy(
                            posterCardWidthDp = widthDp,
                            posterLabelsEnabled = labelsEnabled,
                            posterCardCornerRadiusDp = cornerRadiusDp
                        )
                    }
                }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.hideUnreleasedContent.collectLatest { enabled ->
                val changed = enabled != hideUnreleasedContent
                hideUnreleasedContent = enabled
                // Discover drops unreleased titles as pages arrive, so a change reloads it, with
                // the grid kept on screen until the new first page is in (#845).
                if (changed && paging.value.catalogsLoaded) {
                    fetchContent(reset = true, keepGrid = true)
                }
            }
        }
    }

    /**
     * Loads Discover the first time it is shown. Later entries refetch results older than
     * [DISCOVER_STALE_AFTER_MS], keeping the grid until the new first page is in (#845);
     * [allowRefresh] is false when returning from a title, so the focused card stays put.
     */
    fun ensureLoaded(allowRefresh: Boolean = true) {
        val state = _uiState.value
        if (state.loading) return
        if (!state.initialized) {
            observeCatalogs()
            return
        }
        if (allowRefresh && resultsStale() && fetchJob?.isActive != true) {
            fetchContent(reset = true, keepGrid = true)
        }
    }

    private fun resultsStale(): Boolean {
        val loadedAt = paging.value.loadedAtMs ?: return false
        return clockMs() - loadedAt >= DISCOVER_STALE_AFTER_MS
    }

    fun onEvent(event: DiscoverEvent) {
        when (event) {
            is DiscoverEvent.SelectType -> selectType(event.type)
            is DiscoverEvent.SelectGenre -> selectGenre(event.genre)
            is DiscoverEvent.SelectYearRange -> updateFilters { it.copy(yearRange = event.range) }
            is DiscoverEvent.SelectMinRating -> updateFilters { it.copy(minRating = event.minRating) }
            is DiscoverEvent.SelectSort -> updateFilters { it.copy(sort = event.sort) }
            DiscoverEvent.ToggleHideWatched -> updateFilters { it.copy(hideWatched = !it.hideWatched) }
            DiscoverEvent.ResetFilters -> resetTo(DISCOVER_DEFAULT_FILTERS)
            DiscoverEvent.ClearFilters -> resetTo(DISCOVER_CLEARED_FILTERS)
            DiscoverEvent.LoadNextResults -> loadNextResults()
            // With no catalogs (their load failed), Retry reads the addons again (#845).
            DiscoverEvent.Retry -> if (_uiState.value.catalogs.isEmpty()) {
                if (!_uiState.value.loading) observeCatalogs()
            } else {
                // A failed addon read ended the observer; from now on it follows addon changes
                // again. TMDB genres that failed to load are asked for again the same way.
                if (catalogsJob?.isActive != true ||
                    _uiState.value.catalogs.any { it.tmdb != null && it.genres.isEmpty() }
                ) {
                    observeCatalogs()
                }
                fetchContent(reset = true)
            }
        }
    }

    /**
     * An error as shown on screen: a fixed issue plus what to try, never the raw exception or HTTP
     * status text, which doesn't tell the user how to recover.
     */
    private fun errorWithFix(issueRes: Int, fixRes: Int): String =
        context.getString(issueRes) + "\n\n" +
            context.getString(R.string.error_state_possible_fix, context.getString(fixRes))

    /** Enabled addons and media-server catalogs, as Discover browses them. */
    private fun browsableAddons(): Flow<List<Addon>> =
        combine(
            addonRepository.getInstalledAddons().map { it.enabledAddons() },
            serverCatalog.searchAddons
        ) { installed, server -> installed + server }

    /**
     * Loads the catalogs and follows them from then on: addons or media-server catalogs installed,
     * removed, enabled or reordered reach Discover without a restart (#845), keeping the type,
     * genre and filters where they still apply, and so does TMDB being turned on or off or its
     * language changed. One observer runs at a time; starting it again (Retry) replaces the last.
     * A list that arrives while the previous one is still being applied replaces it, so the newest
     * list is the one that ends up on screen.
     */
    private fun observeCatalogs() {
        catalogsJob?.cancel()
        if (!paging.value.catalogsLoaded) _uiState.update { it.copy(loading = true, error = null) }
        catalogsJob = viewModelScope.launch {
            try {
                combine(browsableAddons(), tmdbDiscover.language) { addons, language -> addons to language }
                    .map { (addons, language) -> buildCatalogs(addons) + tmdbCatalogs(language) }
                    .distinctUntilChanged()
                    .collectLatest { catalogs ->
                        if (paging.value.catalogsLoaded && catalogs == _uiState.value.catalogs) return@collectLatest
                        applyCatalogs(catalogs)
                    }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Once loaded, what is on screen stays and Retry starts the observer again. Before
                // that, a failed read is an error with Retry, not "no catalogs installed".
                if (!paging.value.catalogsLoaded) {
                    _uiState.update {
                        it.copy(
                            initialized = true,
                            loading = false,
                            error = errorWithFix(R.string.search_error_load_addons_failed, R.string.error_state_fix_retry_soon)
                        )
                    }
                }
            }
        }
    }

    private fun buildCatalogs(addons: List<Addon>): List<DiscoverCatalog> =
        addons.flatMap { addon ->
            addon.catalogs
                .filter { catalog ->
                    !(catalog.supportsExtra("search") &&
                        catalog.extra.any { it.name.equals("search", ignoreCase = true) && it.isRequired })
                }
                // A catalog with a required extra Discover has no value for can't be browsed.
                .mapNotNull { catalog -> catalog.requiredBrowseExtraArgs()?.let { catalog to it } }
                .map { (catalog, requiredArgs) ->
                    val genres = catalog.extra
                        .firstOrNull { it.name.equals("genre", ignoreCase = true) }
                        ?.options
                        .orEmpty()
                    DiscoverCatalog(
                        addonId = addon.id,
                        addonName = addon.displayName,
                        addonBaseUrl = addon.baseUrl,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        type = catalog.apiType,
                        genres = genres,
                        supportsSkip = catalog.supportsExtra("skip"),
                        skipStep = catalog.skipStep(),
                        genreRequired = catalog.requiresExtra("genre"),
                        defaultGenre = requiredArgs.entries
                            .firstOrNull { it.key.equals("genre", ignoreCase = true) }
                            ?.value,
                        requiredExtraArgs = requiredArgs.filterKeys { !it.equals("genre", ignoreCase = true) }
                    )
                }
        }

    /**
     * Discover's TMDB catalogs, one per type in [DISCOVER_TMDB_TYPES], while TMDB can be used
     * ([language] not null). The genre lists are read together and waited for only so long
     * ([DISCOVER_TMDB_GENRES_TIMEOUT_MS]), since every catalog waits on them. A type whose genres
     * failed to load or took too long is still browsed through TMDB, with no genre to pick until
     * Retry reads them again.
     */
    private suspend fun tmdbCatalogs(language: String?): List<DiscoverCatalog> {
        if (language == null) return emptyList()
        val genreLists = coroutineScope {
            DISCOVER_TMDB_TYPES.map { type ->
                async { withTimeoutOrNull(DISCOVER_TMDB_GENRES_TIMEOUT_MS) { tmdbDiscover.genres(type, language) } }
            }.awaitAll()
        }
        return DISCOVER_TMDB_TYPES.zip(genreLists) { type, loaded ->
            val genres = loaded.orEmpty()
            DiscoverCatalog(
                addonId = DISCOVER_TMDB_ADDON_ID,
                addonName = "TMDB",
                addonBaseUrl = "",
                catalogId = DISCOVER_TMDB_CATALOG_ID,
                catalogName = "TMDB",
                type = type,
                genres = genres.map { it.first },
                supportsSkip = true,
                skipStep = DISCOVER_TMDB_PAGE_SIZE,
                tmdb = DiscoverTmdbConfig(language = language, genreIds = linkedMapOf(*genres.toTypedArray()))
            )
        }
    }

    /**
     * Puts [catalogs] on screen and loads them. The first time, the type, genre and filters come
     * from what this profile last used; on a rebuild (an addon change, #845) the ones on screen
     * are kept where the new catalogs still offer them.
     */
    private suspend fun applyCatalogs(catalogs: List<DiscoverCatalog>) {
        val previousType = _uiState.value.selectedType
        val previousGenre = _uiState.value.selectedGenre
        // A store that can't be read opens on the type on screen, else movies.
        val preferredType = com.fetch.tv.core.util.runSuspendCatching {
            discoverSelectionDataStore.getSelectedType()
        }.getOrNull()
        val selectedType = resolveDiscoverType(
            types = discoverTypes(catalogs),
            preferredType = preferredType,
            currentType = _uiState.value.selectedType
        ) ?: "movie"
        // The filters and genre last used for this type on this profile (#851, #857): the first
        // time Discover loads, and when a rebuild changes the type (the last catalog of the old
        // type removed). A rebuild for the same type keeps the ones on screen. The genre only when
        // the catalogs still offer it.
        val loadedBefore = paging.value.catalogsLoaded
        val stored = com.fetch.tv.core.util.runSuspendCatching { discoverSelectionDataStore.getFilters(selectedType) }.getOrNull()
        val keepLive = loadedBefore && selectedType == _uiState.value.selectedType
        // Year, rating and sort only where the type is browsed through TMDB: turning TMDB off
        // drops them rather than leaving filters on screen that nothing applies.
        val storedFilters = if (keepLive) {
            _uiState.value.filters
        } else {
            stored?.toDiscoverFilters() ?: DISCOVER_DEFAULT_FILTERS
        }.supportedBy(discoverFiltersAtSource(catalogs, selectedType))
        // A same-type rebuild takes the genre from this screen, not the store: one still waiting
        // on TMDB's genres survives a failed read, and a clear whose save hasn't landed stays cleared.
        val genre = if (keepLive) _uiState.value.selectedGenre ?: pendingGenre else stored?.genre
        val offeredGenres = discoverGenres(catalogs, selectedType)
        val keptGenre = genre?.takeIf { g -> offeredGenres.any { it.equals(g, ignoreCase = true) } }
        pendingGenre = if (keptGenre == null) pendingGenreFor(genre, offeredGenres) else null

        selectionRevision++
        _uiState.update {
            it.copy(
                catalogs = catalogs,
                selectedType = selectedType,
                selectedGenre = keptGenre,
                filters = storedFilters,
                initialized = true,
                loading = false,
                error = null,
                hasMore = true
            )
        }
        // A rebuild for the same type and genre keeps the grid until the new first page is in.
        val keepGrid = loadedBefore && selectedType == previousType && keptGenre == previousGenre
        updatePaging { it.copy(catalogsLoaded = true) }
        fetchContent(reset = true, keepGrid = keepGrid)
    }

    /**
     * Each type keeps its own genre and filters (#857): Series opens with what was last chosen for
     * Series. A type never browsed since then starts from the current filters and genre, the genre
     * only when its catalogs offer it.
     */
    private fun selectType(type: String) {
        val state = _uiState.value
        if (type == state.selectedType) return
        val offered = discoverGenres(state.catalogs, type)
        val atSource = discoverFiltersAtSource(state.catalogs, type)
        fun offeredGenre(genre: String?) = genre?.takeIf { g -> offered.any { it.equals(g, ignoreCase = true) } }
        pendingGenre = null
        _uiState.update {
            it.copy(
                selectedType = type,
                selectedGenre = offeredGenre(state.selectedGenre),
                filters = it.filters.supportedBy(atSource)
            )
        }
        val revision = ++selectionRevision
        filtersJob?.cancel()
        filtersJob = viewModelScope.launch {
            com.fetch.tv.core.util.runSuspendCatching { discoverSelectionDataStore.setSelectedType(type) }
            val stored = com.fetch.tv.core.util.runSuspendCatching { discoverSelectionDataStore.getFilters(type) }.getOrNull()
            // A filter, genre or type picked while the store was read wins over what it holds.
            if (stored != null && selectionRevision == revision) {
                updatePaging { it.copy(unproductiveRounds = 0) }
                val shown = offeredGenre(stored.genre)
                pendingGenre = if (shown == null) pendingGenreFor(stored.genre, offered) else null
                _uiState.update {
                    it.copy(
                        filters = stored.toDiscoverFilters().supportedBy(atSource),
                        selectedGenre = shown
                    )
                }
            }
            fetchContent(reset = true)
        }
    }

    private fun selectGenre(genre: String?) {
        val normalized = genre?.takeIf { it.isNotBlank() }
        if (normalized == _uiState.value.selectedGenre) {
            // "All genres" while a saved genre waits on the genre list: that choice replaces it.
            if (normalized == null && pendingGenre != null) {
                pendingGenre = null
                saveFilters(_uiState.value.filters)
            }
            return
        }
        pendingGenre = null
        selectionRevision++
        _uiState.update { it.copy(selectedGenre = normalized) }
        saveFilters(_uiState.value.filters)
        fetchContent(reset = true)
    }

    /** Remembers [filters] and the genre for the type on screen, on this profile (#851, #857). */
    private fun saveFilters(filters: DiscoverFilters) {
        val state = _uiState.value
        val stored = filters.toStored().copy(genre = state.selectedGenre ?: pendingGenre)
        val type = state.selectedType
        viewModelScope.launch {
            com.fetch.tv.core.util.runSuspendCatching { discoverSelectionDataStore.setFilters(stored, type) }
        }
    }

    /**
     * The Reset chip (#857), back to Discover's defaults, or an empty grid's Clear filters, every
     * filter off: the genre goes too either way (#849).
     */
    private fun resetTo(target: DiscoverFilters) {
        val hadPendingGenre = pendingGenre != null
        pendingGenre = null
        if (_uiState.value.selectedGenre == null) {
            updateFilters { target }
            // The waiting genre goes too, even when the filters were already at [target].
            if (hadPendingGenre) saveFilters(_uiState.value.filters)
            return
        }
        selectionRevision++
        updatePaging { it.copy(unproductiveRounds = 0) }
        _uiState.update { it.copy(selectedGenre = null, filters = target) }
        saveFilters(target)
        fetchContent(reset = true)
    }

    /**
     * Watched titles changed: with Hide watched on, the grid drops them at once (and takes back a
     * title marked unwatched), the rest staying in place.
     */
    private fun refilterForWatched() {
        val filters = _uiState.value.filters
        if (!filters.hideWatched || !_uiState.value.initialized) return
        // During a keep-grid refresh the merged titles are reset and the grid on screen is the old
        // one; the new first page, or the restore if it fails, applies the watched titles (#845).
        if (paging.value.refreshSnapshot != null) return
        val merged = paging.value.merged
        _uiState.update { it.copy(results = applyDiscoverFilters(merged, filters.forDevice(), isWatched)) }
    }

    /**
     * A filter change. Year, rating and sort are TMDB's to apply, to the whole catalog, so a change
     * to any of them loads the grid again from the first page; types browsed through the addons
     * don't offer them. Hide watched runs on the titles already loaded, at once.
     */
    private fun updateFilters(transform: (DiscoverFilters) -> DiscoverFilters) {
        val state = _uiState.value
        val current = state.filters
        val next = transform(current).supportedBy(discoverFiltersAtSource(state.catalogs, state.selectedType))
        if (next == current) return
        selectionRevision++
        saveFilters(next)
        if (next.copy(hideWatched = current.hideWatched) != current) {
            updatePaging { it.copy(unproductiveRounds = 0) }
            _uiState.update { it.copy(filters = next) }
            // Before the catalogs are in, the first load reads the filters just saved.
            if (paging.value.catalogsLoaded) fetchContent(reset = true)
            return
        }
        val reset = updatePaging { it.copy(unproductiveRounds = 0) }
        _uiState.update {
            it.copy(
                filters = next,
                results = applyDiscoverFilters(reset.merged, next.forDevice(), isWatched),
                hasMore = if (it.initialized) reset.canFetch() else it.hasMore,
                pagingPaused = false
            )
        }
        // A narrower filter can leave the grid short; top it up from the catalogs still paging.
        if (fetchJob?.isActive != true &&
            state.initialized &&
            reset.canFetch() &&
            shownCount(_uiState.value.results) < DISCOVER_MIN_RESULTS
        ) {
            fetchContent(reset = false)
        }
    }

    private fun loadNextResults() {
        val state = _uiState.value
        if (state.loading || state.loadingMore) return
        if (!paging.value.canFetch()) return
        // Scroll paging never asks while paused, so a request now is the Load more cell resuming it.
        if (state.pagingPaused) updatePaging { it.copy(unproductiveRounds = 0) }
        fetchContent(reset = false)
    }

    /**
     * Loads from every catalog of the selected type (and genre) at once. [reset] starts over from
     * each catalog's first page; otherwise the next page comes from each catalog that has more.
     * Either way, rounds repeat while the filtered grid is still short.
     */
    private fun fetchContent(reset: Boolean, keepGrid: Boolean = false) {
        if (!reset && fetchJob?.isActive == true) return
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            val state = _uiState.value
            // A refetch with the grid kept (#845): the grid as it was, put back if the new first
            // round fails everywhere, so a failed refresh never empties a working screen.
            var kept: DiscoverSnapshot? = null
            if (reset) {
                val sources = selectDiscoverSources(
                    catalogs = state.catalogs,
                    type = state.selectedType,
                    genre = state.selectedGenre
                )
                val keep = keepGrid && sources.isNotEmpty() && state.results.isNotEmpty()
                // A refresh replacing one still in flight keeps the first one's snapshot: by now
                // the merged titles and cursors are already reset, and only the grid is left.
                val current = paging.value
                kept = if (keep) current.refreshSnapshot ?: DiscoverSnapshot(current, state) else null
                val snapshot = kept
                updatePaging {
                    it.copy(
                        refreshSnapshot = snapshot,
                        cursors = sources.map { catalog -> DiscoverSourceCursor(catalog = catalog) },
                        merged = emptyList(),
                        unproductiveRounds = 0
                    )
                }
                _uiState.update {
                    it.copy(
                        loading = sources.isNotEmpty(),
                        loadingMore = false,
                        results = if (keep) it.results else emptyList(),
                        sourceCount = sources.size,
                        hasMore = sources.isNotEmpty(),
                        error = null,
                        pagingPaused = false
                    )
                }
                if (sources.isEmpty()) {
                    // Nothing to page, but the Trending shelf still follows the type: cleared, its
                    // job and keys with it, when the type has no trending catalog any more.
                    refreshTrending()
                    return@launch
                }
            }

            if (reset) refreshTrending(force = keepGrid)
            var firstRound = reset
            var rounds = 0
            while (true) {
                if (!firstRound) {
                    _uiState.update { it.copy(loadingMore = true, pagingPaused = false) }
                }
                val keepFilling = runRound(
                    firstRound = firstRound,
                    genre = state.selectedGenre,
                    keptGrid = if (firstRound) kept else null
                )
                firstRound = false
                rounds++
                if (!keepFilling) break
                // An empty grid keeps paging past the fill cap: with every loaded title hidden
                // there is nothing to scroll, so nothing else would fetch the next page. The
                // unproductive-round pause still bounds it, and the empty state then offers Load
                // more (#789).
                if (rounds > DISCOVER_MAX_FILL_ROUNDS && shownCount(_uiState.value.results) > 0) {
                    break
                }
            }
        }
    }

    /**
     * Loads the Trending shelf (#858) for the type on screen: the first page of its popular or
     * trending catalog. Only when the type or that catalog changed, or on a [force]d refresh.
     */
    private fun refreshTrending(force: Boolean = false) {
        val state = _uiState.value
        val catalog = discoverTrendingCatalog(state.catalogs, state.selectedType)
        if (catalog == null) {
            trendingJob?.cancel()
            trendingKey = null
            trendingShownKey = null
            if (state.trending != null) _uiState.update { it.copy(trending = null) }
            return
        }
        val key = listOf(state.selectedType) + catalog.sourceIdentity()
        // Already up, or on its way; a fetch that failed is tried again on the next load.
        if (!force && key == trendingKey &&
            (trendingShownKey == key || trendingJob?.isActive == true)
        ) return
        trendingKey = key
        trendingJob?.cancel()
        // A shelf kept for this catalog follows Hide unreleased at once, so a refresh that fails
        // never leaves unreleased titles up.
        if (hideUnreleasedContent && trendingShownKey == key) {
            val today = LocalDate.now()
            _uiState.update { current ->
                val row = current.trending ?: return@update current
                val released = row.items.filterNot { it.isUnreleased(today) }
                if (released.size == row.items.size) current
                else current.copy(trending = row.copy(items = released).takeIf { released.isNotEmpty() })
            }
        }
        // The shelf of another type or catalog must not stay up while this one loads.
        if (trendingShownKey != key && state.trending != null) {
            _uiState.update { it.copy(trending = null) }
        }
        trendingJob = viewModelScope.launch {
            val result = fetchPage(DiscoverSourceCursor(catalog = catalog), genre = null, filters = DiscoverFilters())
            if (result !is NetworkResult.Success) return@launch
            if (trendingKey != key) return@launch
            val today = LocalDate.now()
            val items = result.data.items
                .asSequence()
                .map { item -> if (item.sourceAddonBaseUrl == null) item.copy(sourceAddonBaseUrl = catalog.addonBaseUrl) else item }
                .filterNot { hideUnreleasedContent && it.isUnreleased(today) }
                .distinctBy { discoverItemKey(it) }
                .take(DISCOVER_SHELF_SIZE)
                .toList()
            trendingShownKey = key
            _uiState.update {
                it.copy(
                    trending = result.data.copy(
                        items = items,
                        hasMore = false,
                        isLoading = false
                    ).takeIf { items.isNotEmpty() }
                )
            }
        }
    }

    /**
     * Which catalog a cursor pages. The row key leaves out the addon's URL, and two configurations
     * of one addon share its id, so the URL is part of it.
     */
    private fun DiscoverCatalog.sourceIdentity() = listOf(addonBaseUrl, addonId, type, catalogId)

    /**
     * What a cursor's requests depend on: the catalog, the arguments it is always browsed with and
     * how it pages. A cursor saved for one declaration is wrong for another with the same identity.
     */
    private fun DiscoverCatalog.browseDeclaration(): List<Any?> =
        sourceIdentity() + listOf(genreRequired, defaultGenre, requiredExtraArgs, supportsSkip, skipStep, tmdb)

    /**
     * Puts back the paging state and grid a failed refetch replaced. Hide watched or Hide
     * unreleased changed while it ran are applied to the restored titles, so the grid matches what
     * is set. (A year, rating or sort change starts a new load, which ends this one.)
     */
    private fun restoreSnapshot(snapshot: DiscoverSnapshot) {
        val filters = _uiState.value.filters
        val old = snapshot.paging
        val merged = if (hideUnreleasedContent) {
            val today = LocalDate.now()
            old.merged.filterNot { it.isUnreleased(today) }
        } else {
            old.merged
        }
        val unchanged = filters == snapshot.state.filters && merged.size == old.merged.size
        val restored = updatePaging { it.copy(cursors = old.cursors, merged = merged) }
        _uiState.update {
            it.copy(
                loading = false,
                loadingMore = false,
                results = if (unchanged) snapshot.state.results else applyDiscoverFilters(merged, filters.forDevice(), isWatched),
                hasMore = restored.canFetch(),
                error = null,
                pagingPaused = if (unchanged) snapshot.state.pagingPaused else false
            )
        }
        // Titles watched while the refresh ran leave the restored grid too.
        refilterForWatched()
    }

    /**
     * Fetches one page from every catalog that has more, appends them in catalog order, and
     * applies Hide watched. Returns whether the grid is still short and another round should run.
     */
    private suspend fun runRound(
        firstRound: Boolean,
        genre: String?,
        keptGrid: DiscoverSnapshot? = null
    ): Boolean {
        val cursors = paging.value.cursors
        val roundFilters = _uiState.value.filters
        val activeIndices = cursors.indices.filter { cursors[it].hasMore }
        if (activeIndices.isEmpty()) {
            _uiState.update { it.copy(loading = false, loadingMore = false, hasMore = false) }
            return false
        }

        val results = coroutineScope {
            activeIndices.map { index -> async { fetchPage(cursors[index], genre, roundFilters) } }.awaitAll()
        }

        val mergedBefore = paging.value.merged
        val seenBefore = mergedBefore.mapTo(HashSet()) { discoverItemKey(it) }
        val nextCursors = cursors.toMutableList()
        val pages = ArrayList<List<MetaPreview>>(activeIndices.size)
        var successes = 0
        var firstError: String? = null
        activeIndices.forEachIndexed { position, index ->
            val cursor = cursors[index]
            when (val result = results[position]) {
                is NetworkResult.Success -> {
                    successes++
                    val row = result.data
                    // Results from several addons share one grid, so each title keeps its own
                    // source. TMDB titles have none: the detail page finds them by id.
                    val baseUrl = cursor.catalog.addonBaseUrl
                    val items = row.items.map { item ->
                        if (item.sourceAddonBaseUrl == null && baseUrl.isNotBlank()) {
                            item.copy(sourceAddonBaseUrl = baseUrl)
                        } else {
                            item
                        }
                    }
                    val addsNew = items.any { discoverItemKey(it) !in seenBefore }
                    nextCursors[index] = cursor.copy(
                        nextSkip = row.nextSkip,
                        // A page with nothing new (an addon ignoring skip) ends that catalog.
                        hasMore = row.hasMore && addsNew && row.nextSkip > cursor.nextSkip,
                        failures = 0
                    )
                    pages.add(items)
                }
                is NetworkResult.Error -> {
                    if (firstError == null) firstError = result.message
                    // A failed page says nothing about whether the catalog has more, so it gets
                    // another try next round, but a catalog that keeps failing is left out.
                    val failures = cursor.failures + 1
                    nextCursors[index] = cursor.copy(
                        failures = failures,
                        hasMore = failures < DISCOVER_MAX_SOURCE_FAILURES
                    )
                }
                NetworkResult.Loading -> Unit
            }
        }
        val allFailed = successes == 0
        if (keptGrid != null) updatePaging { it.copy(refreshSnapshot = null) }
        // A refetch that failed everywhere keeps the grid it was refreshing (#845), but only for
        // the same catalogs, in the same order and browsed the same way: after an addon change the
        // old cursors could page a removed catalog or send an outdated required argument, so a
        // failed rebuild shows the error with Retry instead.
        if (keptGrid != null && allFailed &&
            keptGrid.paging.cursors.map { it.catalog.browseDeclaration() } ==
            cursors.map { it.catalog.browseDeclaration() }
        ) {
            restoreSnapshot(keptGrid)
            return false
        }
        // A first page that came from somewhere dates the results, for the refetch on entry.
        val loadedAt = if (firstRound && !allFailed) clockMs() else null

        val releasedPages = if (hideUnreleasedContent) {
            val today = LocalDate.now()
            pages.map { page -> page.filterNot { it.isUnreleased(today) } }
        } else {
            pages
        }
        val mergedAfter = appendDiscoverRound(mergedBefore, releasedPages)
        val loaded = updatePaging {
            it.copy(
                cursors = nextCursors,
                merged = mergedAfter,
                loadedAtMs = loadedAt ?: it.loadedAtMs
            )
        }

        val hasMore = nextCursors.any { it.hasMore }
        val previousShown = shownCount(_uiState.value.results)
        val visible = applyDiscoverFilters(mergedAfter, _uiState.value.filters.forDevice(), isWatched)
        // Counted as shown: "Not interested" titles and titles above the profile's limit are left
        // out on the way to the grid (#650, #789), so a round of hidden titles adds nothing.
        val shown = shownCount(visible)
        val counted = if (firstRound) loaded else updatePaging {
            it.copy(unproductiveRounds = if (shown > previousShown) 0 else it.unproductiveRounds + 1)
        }
        val paused = hasMore && (allFailed || counted.unproductiveRounds >= DISCOVER_MAX_UNPRODUCTIVE_ROUNDS)
        val error = firstError
        _uiState.update {
            it.copy(
                loading = false,
                loadingMore = false,
                results = visible,
                hasMore = hasMore,
                // Only a first page that failed everywhere is an error screen; a later failure
                // keeps the grid and pauses paging instead.
                error = if (firstRound && allFailed) error else null,
                pagingPaused = paused
            )
        }
        return hasMore && !paused && shown < DISCOVER_MIN_RESULTS
    }

    /** How many of [results] reach the grid after the profile limit and "Not interested". */
    private fun shownCount(results: List<MetaPreview>): Int {
        val allowed = if (parentalControls.filtersContent()) results.filter(parentalControls::isAllowed) else results
        return titleVisibility.visibility.value.filterSuggestions(allowed).size
    }

    private suspend fun fetchPage(
        cursor: DiscoverSourceCursor,
        genre: String?,
        filters: DiscoverFilters
    ): NetworkResult<CatalogRow> {
        val catalog = cursor.catalog
        catalog.tmdb?.let { config ->
            return try {
                tmdbDiscover.page(catalog.type, genre, filters, cursor.nextSkip, config)
                    ?.let { NetworkResult.Success(it) }
                    ?: NetworkResult.Error(context.getString(R.string.search_error_failed))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                NetworkResult.Error(context.getString(R.string.search_error_failed))
            }
        }
        val extraArgs = buildMap<String, String> {
            putAll(catalog.requiredExtraArgs)
            discoverGenreArg(catalog, genre)?.let { put("genre", it) }
        }
        return try {
            catalogRepository.getCatalog(
                addonBaseUrl = catalog.addonBaseUrl,
                addonId = catalog.addonId,
                addonName = catalog.addonName,
                catalogId = catalog.catalogId,
                catalogName = catalog.catalogName,
                type = catalog.type,
                skip = cursor.nextSkip,
                skipStep = catalog.skipStep,
                extraArgs = extraArgs,
                supportsSkip = catalog.supportsSkip,
                posterScreen = com.fetch.tv.core.poster.CustomPosterScreen.SEARCH
            ).first { it !is NetworkResult.Loading }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            NetworkResult.Error(context.getString(R.string.search_error_failed))
        }
    }
}
