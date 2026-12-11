package com.fetch.tv.ui.components.posteroptions

import com.fetch.tv.core.util.runSuspendCatching
import android.util.Log
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.fetch.tv.core.tracking.isRatable
import com.fetch.tv.core.tracking.mergeTrackingMembershipWithTabs
import com.fetch.tv.core.tracking.toggleTrackingMembershipSelection
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.data.repository.parseContentIds
import com.fetch.tv.domain.model.LibraryEntryInput
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.model.ListMembershipChanges
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.watchableEpisodes
import com.fetch.tv.domain.repository.LibraryRepository
import com.fetch.tv.domain.repository.MetaRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Reusable controller for the long-press / hold-down poster options menu.
 *
 * Inject into a ViewModel via Hilt and call [bind] from the VM's init with
 * `viewModelScope`. The screen renders [PosterOptionsHost] with [state] and
 * wires [show] to each card's `onLongPress`.
 */
class PosterOptionsController @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
    private val libraryRepository: LibraryRepository,
    private val watchProgressRepository: WatchProgressRepository,
    private val metaRepository: MetaRepository,
    private val watchedSeriesStateHolder: WatchedSeriesStateHolder,
    private val tmdbService: TmdbService,
    private val hiddenTitlesStore: com.fetch.tv.data.local.HiddenTitlesStore,
    /** Rating from the poster menu (#652); null where a screen test has no trackers. */
    private val titleRatings: com.fetch.tv.core.tracking.TitleRatingRepository? = null
) {
    private val _state = MutableStateFlow(PosterOptionsState())
    val state: StateFlow<PosterOptionsState> = _state.asStateFlow()

    private val targetFlow = MutableStateFlow<MetaPreview?>(null)

    private var scope: CoroutineScope? = null
    private var bound = false
    private var showJob: kotlinx.coroutines.Job? = null
    private var pendingMembershipChanges: ListMembershipChanges? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun bind(scope: CoroutineScope) {
        if (bound) return
        bound = true
        this.scope = scope

        libraryRepository.sourceMode
            .distinctUntilChanged()
            .onEach { mode ->
                _state.update { current ->
                    val resetPicker = mode == LibrarySourceMode.LOCAL
                    if (resetPicker) {
                        current.copy(
                            librarySourceMode = mode,
                            listPickerActive = false,
                            listPickerPending = false,
                            listPickerError = null,
                            listPickerTitle = null,
                            listPickerContentType = null,
                            listPickerMembership = emptyMap()
                        )
                    } else {
                        current.copy(librarySourceMode = mode)
                    }
                }
            }
            .launchIn(scope)

        libraryRepository.membershipListTabs
            .distinctUntilChanged()
            .onEach { tabs ->
                _state.update { current ->
                    current.copy(
                        libraryListTabs = tabs,
                        listPickerMembership = mergeTrackingMembershipWithTabs(
                            tabs = tabs,
                            membership = current.listPickerMembership
                        )
                    )
                }
            }
            .launchIn(scope)

        targetFlow
            .flatMapLatest { item ->
                if (item == null) {
                    flowOf(false to false)
                } else {
                    val isSeries = item.apiType.equals("series", ignoreCase = true) ||
                        item.apiType.equals("tv", ignoreCase = true) ||
                        item.apiType.equals("anime", ignoreCase = true)
                    if (isSeries) {
                        combine(
                            libraryRepository.isInLibrary(item.id, item.apiType),
                            watchedSeriesStateHolder.fullyWatchedSeriesIds
                        ) { lib, watchedIds -> lib to (item.id in watchedIds) }
                    } else {
                        combine(
                            libraryRepository.isInLibrary(item.id, item.apiType),
                            watchProgressRepository.isWatched(item.id, videoId = item.imdbId)
                        ) { lib, watched -> lib to watched }
                    }
                }
            }
            .onEach { (isInLibrary, isWatched) ->
                _state.update { current ->
                    current.copy(
                        isInLibrary = isInLibrary,
                        isWatched = isWatched
                    )
                }
            }
            .launchIn(scope)
    }

    fun show(item: MetaPreview, addonBaseUrl: String?) {
        val launchScope = this.scope ?: return
        showJob?.cancel()
        showJob = launchScope.launch {
            val canonical = canonicalize(item)
            val isSeries = canonical.apiType.equals("series", ignoreCase = true) ||
                canonical.apiType.equals("tv", ignoreCase = true) ||
                canonical.apiType.equals("anime", ignoreCase = true)
            val initialIsInLibrary = runSuspendCatching {
                libraryRepository.isInLibrary(canonical.id, canonical.apiType).first()
            }.getOrDefault(false)
            val initialIsWatched = if (isSeries) {
                canonical.id in watchedSeriesStateHolder.fullyWatchedSeriesIds.value
            } else {
                runSuspendCatching {
                    watchProgressRepository.isWatched(canonical.id, videoId = canonical.imdbId).first()
                }.getOrDefault(false)
            }

            _state.update { current ->
                current.copy(
                    target = canonical,
                    originalItemId = item.id,
                    addonBaseUrl = addonBaseUrl.orEmpty(),
                    isInLibrary = initialIsInLibrary,
                    isWatched = initialIsWatched,
                    isLibraryPending = false,
                    isWatchedPending = false
                )
            }
            targetFlow.value = canonical
            loadRating(canonical)
        }
    }

    /** Offers "Rate" when a tracker that takes ratings is connected, with the current rating. */
    private suspend fun loadRating(item: MetaPreview) {
        val ratings = titleRatings
        val media = item.ratingMedia()
        val providers = ratings?.connectedProviders().orEmpty()
        val canRate = providers.isNotEmpty() && media.isRatable
        _state.update {
            it.copy(canRate = canRate, ratingProviders = providers, currentRating = null, ratingPickerActive = false)
        }
        if (!canRate || ratings == null) return
        val current = runSuspendCatching { ratings.currentRating(media) }.getOrNull()
        _state.update { state -> if (state.target?.id == item.id) state.copy(currentRating = current) else state }
    }

    fun openRatingPicker() {
        if (_state.value.target == null || !_state.value.canRate) return
        _state.update { it.copy(ratingPickerActive = true) }
    }

    fun dismissRatingPicker() {
        _state.update { it.copy(ratingPickerActive = false) }
    }

    /** Rates the menu's title [rating] out of 10, or removes the rating when null, then closes the menu. */
    fun rate(rating: Int?) {
        val ratings = titleRatings ?: return
        val item = _state.value.target ?: return
        val scope = this.scope ?: return
        _state.update { it.copy(isRatingPending = true) }
        scope.launch {
            val result = runSuspendCatching { ratings.rate(item.ratingMedia(), rating) }
                .getOrDefault(com.fetch.tv.core.tracking.TitleRatingResult.QUEUED)
            val message = com.fetch.tv.ui.components.rating.ratingResultMessage(appContext, result, rating)
            val stored = result == com.fetch.tv.core.tracking.TitleRatingResult.SAVED ||
                result == com.fetch.tv.core.tracking.TitleRatingResult.QUEUED
            _state.update {
                it.copy(
                    isRatingPending = false,
                    ratingPickerActive = false,
                    currentRating = if (stored) rating else it.currentRating,
                    actionConfirmation = message.takeIf { stored },
                    actionError = message.takeUnless { stored }
                )
            }
            dismiss()
        }
    }

    private fun MetaPreview.ratingMedia() = com.fetch.tv.core.tracking.ratingMediaReference(
        contentType = apiType,
        contentId = id,
        title = name,
        releaseInfo = releaseInfo,
        imdbId = imdbId
    )

    private suspend fun canonicalize(item: MetaPreview): MetaPreview {
        if (item.id.startsWith("tt", ignoreCase = false)) return item
        val tmdbNumber = parseContentIds(item.id).tmdb ?: item.id.toIntOrNull() ?: return item
        val mediaType = if (item.apiType.equals("series", ignoreCase = true) ||
            item.apiType.equals("tv", ignoreCase = true) ||
            item.apiType.equals("anime", ignoreCase = true)
        ) "tv" else "movie"
        val imdb = runSuspendCatching { tmdbService.tmdbToImdb(tmdbNumber, mediaType) }.getOrNull()
        return if (!imdb.isNullOrBlank()) item.copy(id = imdb) else item
    }

    private suspend fun ensureCanonical(): MetaPreview? {
        val current = _state.value.target ?: return null
        val canonical = canonicalize(current)
        if (canonical.id != current.id && _state.value.target?.id == current.id) {
            _state.update { it.copy(target = canonical) }
            targetFlow.value = canonical
        }
        return canonical
    }

    fun dismiss() {
        showJob?.cancel()
        showJob = null
        targetFlow.value = null
        _state.update { it.copy(target = null, ratingPickerActive = false) }
    }

    fun toggleLibrary() {
        val state = _state.value
        if (state.target == null) return
        if (state.isLibraryPending) return
        val scope = this.scope ?: return

        _state.update { it.copy(isLibraryPending = true) }
        scope.launch {
            val canonical = ensureCanonical() ?: return@launch
            runSuspendCatching {
                libraryRepository.toggleDefault(
                    canonical.toLibraryEntryInput(state.addonBaseUrl.takeIf { it.isNotBlank() })
                )
            }.onSuccess {
                reportActionDone(
                    if (state.isInLibrary) {
                        com.fetch.tv.R.string.poster_options_done_removed_from_library
                    } else {
                        com.fetch.tv.R.string.poster_options_done_added_to_library
                    },
                    canonical.name
                )
            }.onFailure { error ->
                Log.w(TAG, "Failed to toggle library for ${canonical.id}: ${error.message}")
                reportActionError(error, com.fetch.tv.R.string.detail_error_update_library_failed)
            }
            _state.update { it.copy(isLibraryPending = false) }
        }
    }

    fun openListPicker() {
        val state = _state.value
        val item = state.target ?: return
        if (!state.usesListPicker) {
            toggleLibrary()
            dismiss()
            return
        }
        val scope = this.scope ?: return

        _state.update { current ->
            current.copy(
                target = null,
                listPickerActive = true,
                listPickerTitle = item.name,
                listPickerContentType = item.apiType,
                listPickerPending = true,
                listPickerError = null,
                listPickerMembership = mergeTrackingMembershipWithTabs(
                    tabs = current.libraryListTabs,
                    membership = emptyMap()
                )
            )
        }
        targetFlow.value = null

        scope.launch {
            val canonical = canonicalize(item)
            val input = canonical.toLibraryEntryInput(state.addonBaseUrl.takeIf { it.isNotBlank() })
            activeListPickerInput = input
            runSuspendCatching {
                libraryRepository.getMembershipSnapshot(input)
            }.onSuccess { snapshot ->
                _state.update { current ->
                    current.copy(
                        listPickerPending = false,
                        listPickerError = null,
                        listPickerMembership = mergeTrackingMembershipWithTabs(
                            tabs = current.libraryListTabs,
                            membership = snapshot.listMembership
                        )
                    )
                }
            }.onFailure { error ->
                Log.w(TAG, "Failed to load list picker for ${canonical.id}: ${error.message}")
                _state.update { current ->
                    current.copy(
                        listPickerPending = false,
                        listPickerError = error.message ?: appContext.getString(com.fetch.tv.R.string.poster_options_error_load_lists_failed)
                    )
                }
            }
        }
    }

    fun toggleListMembership(listKey: String) {
        _state.update { current ->
            val nextMembership = toggleTrackingMembershipSelection(
                tabs = current.libraryListTabs,
                membership = current.listPickerMembership,
                listKey = listKey,
                contentType = current.listPickerContentType
            ) ?: return@update current
            current.copy(
                listPickerMembership = nextMembership,
                listPickerError = null
            )
        }
    }

    fun saveListPicker() {
        val state = _state.value
        if (state.listPickerPending) return
        if (!state.usesListPicker) return
        val input = activeListPickerInput ?: return
        val scope = this.scope ?: return

        _state.update { it.copy(listPickerPending = true, listPickerError = null) }
        scope.launch {
            runSuspendCatching {
                libraryRepository.applyMembershipChanges(
                    item = input,
                    changes = ListMembershipChanges(
                        desiredMembership = _state.value.listPickerMembership
                    )
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    pendingMembershipChanges = ListMembershipChanges(
                        desiredMembership = _state.value.listPickerMembership
                    )
                    _state.update {
                        it.copy(
                            listPickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    closeListPickerAfterSave()
                }
            }.onFailure { error ->
                Log.w(TAG, "Failed to save list picker: ${error.message}")
                _state.update {
                    it.copy(
                        listPickerPending = false,
                        listPickerError = error.message ?: appContext.getString(com.fetch.tv.R.string.poster_options_error_update_lists_failed)
                    )
                }
            }
        }
    }

    fun dismissListPicker() {
        activeListPickerInput = null
        pendingMembershipChanges = null
        _state.update {
            it.copy(
                listPickerActive = false,
                listPickerPending = false,
                listPickerError = null,
                listPickerTitle = null,
                listPickerContentType = null,
                removalConfirmations = emptyList()
            )
        }
    }

    fun confirmDestructiveRemoval() {
        val input = activeListPickerInput ?: return
        val changes = pendingMembershipChanges ?: return
        val confirmations = _state.value.removalConfirmations
        val scope = this.scope ?: return
        _state.update { it.copy(listPickerPending = true) }
        scope.launch {
            runSuspendCatching {
                libraryRepository.applyMembershipChanges(
                    item = input,
                    changes = changes,
                    confirmedRemovalProviders = confirmations.mapTo(linkedSetOf(), TrackingMembershipRemovalConfirmation::providerId)
                )
            }.onSuccess { result ->
                if (result.requiresRemovalConfirmation) {
                    _state.update {
                        it.copy(
                            listPickerPending = false,
                            removalConfirmations = result.requiredRemovalConfirmations
                        )
                    }
                } else {
                    closeListPickerAfterSave()
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(
                        listPickerPending = false,
                        removalConfirmations = emptyList(),
                        listPickerError = error.message
                            ?: appContext.getString(com.fetch.tv.R.string.poster_options_error_update_lists_failed)
                    )
                }
            }
        }
    }

    fun cancelDestructiveRemoval() {
        pendingMembershipChanges = null
        _state.update { it.copy(removalConfirmations = emptyList()) }
    }

    private fun closeListPickerAfterSave() {
        val title = _state.value.listPickerTitle.orEmpty()
        activeListPickerInput = null
        pendingMembershipChanges = null
        _state.update {
            it.copy(
                actionConfirmation = appContext.getString(com.fetch.tv.R.string.poster_options_done_lists_updated, title),
                listPickerActive = false,
                listPickerPending = false,
                listPickerError = null,
                listPickerTitle = null,
                listPickerContentType = null,
                removalConfirmations = emptyList()
            )
        }
    }

    fun toggleMovieWatched() {
        val state = _state.value
        val item = state.target ?: return
        if (!item.apiType.equals("movie", ignoreCase = true)) return
        if (state.isWatchedPending) return
        val scope = this.scope ?: return

        val currentlyWatched = state.isWatched
        // Collect all known ID variants: original UI id (e.g. "tmdb:123"),
        // canonical id (e.g. "tt1979376"), and imdbId field if available.
        val optimisticIds = buildSet {
            add(item.id)
            state.originalItemId?.takeIf { it != item.id }?.let(::add)
            item.imdbId?.takeIf(String::isNotBlank)?.let(::add)
        }

        watchProgressRepository.applyOptimisticWatchedMovie(optimisticIds, add = !currentlyWatched)

        _state.update { it.copy(isWatchedPending = true) }
        scope.launch {
            val canonical = ensureCanonical() ?: return@launch
            runSuspendCatching {
                if (currentlyWatched) {
                    watchProgressRepository.removeFromHistory(canonical.id, videoId = canonical.imdbId)
                } else {
                    watchProgressRepository.markAsCompleted(buildCompletedMovieProgress(canonical))
                }
            }.onSuccess {
                reportWatchedDone(nowWatched = !currentlyWatched, title = canonical.name)
            }.onFailure { error ->
                Log.w(TAG, "Failed to toggle watched for ${canonical.id}: ${error.message}")
                // Revert optimistic update on failure
                watchProgressRepository.revertOptimisticWatchedMovie(optimisticIds, add = !currentlyWatched)
                reportActionError(error, com.fetch.tv.R.string.detail_error_update_watched_failed)
            }
            _state.update { it.copy(isWatchedPending = false) }
        }
    }

    fun toggleSeriesWatched() {
        val state = _state.value
        val item = state.target ?: return
        val isSeries = item.apiType.equals("series", ignoreCase = true) ||
            item.apiType.equals("tv", ignoreCase = true) ||
            item.apiType.equals("anime", ignoreCase = true)
        if (!isSeries) return
        if (state.isWatchedPending) return
        val scope = this.scope ?: return

        val currentlyWatched = state.isWatched

        // Optimistic UI update — badge changes immediately. Both the canonical id and the one the
        // screen shows (e.g. "tmdb:603") are updated, since badges look up the latter.
        val currentIds = watchedSeriesStateHolder.fullyWatchedSeriesIds.value
        val badgeIds = setOfNotNull(item.id, state.originalItemId)
        val optimisticIds = if (currentlyWatched) currentIds - badgeIds else currentIds + badgeIds
        watchedSeriesStateHolder.update(optimisticIds)

        _state.update { it.copy(isWatchedPending = true) }
        scope.launch {
            val canonical = ensureCanonical() ?: return@launch
            runSuspendCatching {
                if (currentlyWatched) {
                    unmarkSeriesWatched(canonical)
                } else {
                    markSeriesWatched(canonical)
                }
            }.onSuccess {
                reportWatchedDone(nowWatched = !currentlyWatched, title = canonical.name)
            }.onFailure { error ->
                Log.w(TAG, "Failed to toggle series watched for ${canonical.id}: ${error.message}")
                // Revert optimistic update on failure
                watchedSeriesStateHolder.update(currentIds)
                reportActionError(error, com.fetch.tv.R.string.detail_error_update_watched_failed)
            }
            _state.update { it.copy(isWatchedPending = false) }
        }
    }

    private suspend fun markSeriesWatched(item: MetaPreview) {
        // Only aired, available episodes: marking an unaired one would make the show read as
        // watched-through before it is.
        val episodes = fetchSeriesEpisodes(item).watchableEpisodes()
        // Without episodes the only mark left is a show-level one, which trackers answer by marking
        // every episode watched. Fail instead so the optimistic badge is reverted.
        check(episodes.isNotEmpty()) { "No episodes found for ${item.id}" }

        val progressList = episodes.map { video ->
            WatchProgress(
                contentId = item.id,
                contentType = item.apiType,
                name = item.name,
                poster = item.poster,
                backdrop = item.backdropUrl,
                logo = item.logo,
                videoId = video.id,
                season = video.season,
                episode = video.episode,
                episodeTitle = video.title,
                position = 1L,
                duration = 1L,
                lastWatched = System.currentTimeMillis(),
                progressPercent = 100f
            )
        }
        watchProgressRepository.markAsCompletedBatch(progressList)
    }

    private suspend fun unmarkSeriesWatched(item: MetaPreview) {
        val episodes = fetchSeriesEpisodes(item).filter { it.season != null && it.episode != null && it.season != 0 }
        if (episodes.isEmpty()) {
            watchProgressRepository.removeFromHistory(item.id, videoId = item.imdbId)
            return
        }

        watchProgressRepository.removeFromHistoryBatch(
            contentId = item.id,
            videoId = item.imdbId,
            episodes = episodes.map { Triple(it.season!!, it.episode!!, it.id) }
        )
    }

    private suspend fun fetchSeriesEpisodes(item: MetaPreview): List<Video> {
        val type = if (item.apiType.equals("tv", ignoreCase = true) ||
            item.apiType.equals("anime", ignoreCase = true)
        ) "series" else item.apiType
        var episodes: List<Video> = emptyList()
        metaRepository.getMetaFromPrimaryAddon(type, item.id)
            .collect { networkResult ->
                if (networkResult is NetworkResult.Success) {
                    episodes = networkResult.data.videos
                }
            }
        return episodes
    }

    /**
     * "Not interested" (#650): hides the title from Home rows, See all, Search and More like this
     * for this profile. Stored under every id it was seen by (the canonical IMDb id, the id the
     * screen showed, e.g. "tmdb:123"), so rows that know it by either leave it out.
     */
    fun markNotInterested() {
        val state = _state.value
        val item = state.target ?: return
        val scope = this.scope ?: return
        dismiss()
        scope.launch {
            val canonical = runSuspendCatching { canonicalize(item) }.getOrDefault(item)
            val ids = buildList {
                add(canonical.id)
                add(item.id)
                state.originalItemId?.let(::add)
                canonical.imdbId?.let(::add)
            }.map(String::trim).filter(String::isNotEmpty).distinct()
            val title = com.fetch.tv.data.local.HiddenTitle(
                ids = ids,
                type = canonical.apiType,
                name = canonical.name,
                poster = canonical.rawPosterUrl?.takeIf { it.isNotBlank() } ?: canonical.poster,
                hiddenAtMs = System.currentTimeMillis()
            )
            runSuspendCatching { hiddenTitlesStore.hide(title) }
                .onSuccess {
                    reportActionDone(com.fetch.tv.R.string.poster_options_done_not_interested, canonical.name)
                }
                .onFailure { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    Log.w(TAG, "Failed to hide ${canonical.id}: ${error.message}")
                    _state.update {
                        it.copy(actionError = appContext.getString(com.fetch.tv.R.string.poster_options_error_not_interested))
                    }
                }
        }
    }

    private var activeListPickerInput: LibraryEntryInput? = null

    /** Clears [PosterOptionsState.actionError] once the screen has shown it. */
    fun consumeActionError() {
        _state.update { if (it.actionError == null) it else it.copy(actionError = null) }
    }

    /** Clears [PosterOptionsState.actionConfirmation] once the screen has shown it. */
    fun consumeActionConfirmation() {
        _state.update { if (it.actionConfirmation == null) it else it.copy(actionConfirmation = null) }
    }

    /** A short confirmation that a menu action went through; the menu has already closed. */
    private fun reportActionDone(@androidx.annotation.StringRes message: Int, title: String) {
        _state.update { it.copy(actionConfirmation = appContext.getString(message, title)) }
    }

    private fun reportWatchedDone(nowWatched: Boolean, title: String) {
        reportActionDone(
            if (nowWatched) {
                com.fetch.tv.R.string.poster_options_done_marked_watched
            } else {
                com.fetch.tv.R.string.poster_options_done_marked_unwatched
            },
            title
        )
    }

    /**
     * Surfaces a failed library or watched write. Exception text is often technical, so it is only
     * logged; the one message the library raises for the user (a media-server title it can't hold)
     * is kept, since it says what to change.
     */
    private fun reportActionError(error: Throwable, @androidx.annotation.StringRes fallback: Int) {
        if (error is kotlinx.coroutines.CancellationException) return
        val unsupported = appContext.getString(com.fetch.tv.R.string.library_server_title_unsupported)
        val message = if (error.message == unsupported) unsupported else appContext.getString(fallback)
        _state.update { it.copy(actionError = message) }
    }

    companion object {
        private const val TAG = "PosterOptionsCtrl"
    }
}

private fun buildCompletedMovieProgress(item: MetaPreview): WatchProgress {
    return WatchProgress(
        contentId = item.id,
        contentType = item.apiType,
        name = item.name,
        poster = item.poster,
        backdrop = item.backdropUrl,
        logo = item.logo,
        videoId = item.id,
        season = null,
        episode = null,
        episodeTitle = null,
        position = 1L,
        duration = 1L,
        lastWatched = System.currentTimeMillis(),
        progressPercent = 100f
    )
}

private fun MetaPreview.toLibraryEntryInput(addonBaseUrl: String?): LibraryEntryInput {
    val year = Regex("(\\d{4})").find(releaseInfo ?: "")
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
    val parsedIds = parseContentIds(id)
    // The library renders as portrait. If the source MetaPreview was built for landscape
    // display (e.g. TMDB collection / more-like-this), its `poster` field holds the backdrop.
    // Prefer `rawPosterUrl` (the proper portrait) when available so the saved entry isn't a
    // stretched/cropped landscape inside a portrait card.
    val isLandscapeSource = posterShape == com.fetch.tv.domain.model.PosterShape.LANDSCAPE
    val portraitPoster = rawPosterUrl?.takeIf { it.isNotBlank() }
    val savedPoster = if (isLandscapeSource && portraitPoster != null) portraitPoster else poster
    val savedShape = if (isLandscapeSource) com.fetch.tv.domain.model.PosterShape.POSTER else posterShape
    return LibraryEntryInput(
        itemId = id,
        itemType = apiType,
        title = name,
        year = year,
        traktId = parsedIds.trakt,
        simklId = parsedIds.simkl,
        imdbId = parsedIds.imdb,
        tmdbId = parsedIds.tmdb,
        poster = savedPoster,
        posterShape = savedShape,
        background = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        addonBaseUrl = addonBaseUrl
    )
}
