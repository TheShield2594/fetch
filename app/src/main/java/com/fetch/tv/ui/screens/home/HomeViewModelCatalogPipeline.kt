package com.fetch.tv.ui.screens.home

import com.fetch.tv.domain.model.isBuiltInHomeRowKey

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.domain.model.withFilterRows
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.catalogRowStableKey
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.model.legacyKey
import com.fetch.tv.domain.model.mergeCatalogPage
import com.fetch.tv.domain.model.nextCatalogSkip
import com.fetch.tv.domain.model.requiredBrowseExtraArgs
import com.fetch.tv.domain.model.skipStep
import com.fetch.tv.domain.model.stableKey
import com.fetch.tv.domain.model.WatchedItem
import com.fetch.tv.domain.model.supportsExtra
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import com.fetch.tv.domain.model.MetaPreview
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import com.fetch.tv.core.util.filterReleasedItems
import kotlinx.coroutines.withContext
import java.time.LocalDate

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeCollectionsPipeline() {
    viewModelScope.launch {
        collectionsDataStore.collections
            .distinctUntilChanged()
            .debounce(300)
            .collectLatest { collections ->
                // Deduplicate by collection ID (keep last occurrence) to prevent
                // duplicate LazyColumn keys when users import overlapping collections.
                collectionsCache = collections.associateBy { it.id }.values.toList()
                rebuildCatalogOrder(addonsCache)
                scheduleUpdateCatalogRows()
            }
    }
}

internal fun HomeViewModel.loadHomeCatalogOrderPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.homeCatalogOrderKeys.collectLatest { keys ->
            homeCatalogOrderKeys = keys
            rebuildCatalogOrder(addonsCache)
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.loadFollowAddonsOrderPipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.followAddonsOrder.collectLatest { enabled ->
            followAddonsOrderEnabled = enabled
            rebuildCatalogOrder(addonsCache)
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.loadDisabledHomeCatalogPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.disabledHomeCatalogKeys.collectLatest { keys ->
            val newKeys = keys.toSet()
            if (newKeys == disabledHomeCatalogKeys) return@collectLatest
            // Turning a built-in row (#815) on or off changes no catalog, so nothing reloads.
            val catalogsChanged = newKeys.filterNot(::isBuiltInHomeRowKey).toSet() !=
                disabledHomeCatalogKeys.filterNot(::isBuiltInHomeRowKey).toSet()
            disabledHomeCatalogKeys = newKeys
            rebuildCatalogOrder(addonsCache)
            if (catalogsChanged && addonsCache.isNotEmpty()) {
                loadAllCatalogsPipeline(addonsCache)
            } else {
                scheduleUpdateCatalogRows()
            }
        }
    }
}

internal fun HomeViewModel.loadPinnedHomeCatalogPreferencePipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.pinnedHomeCatalogKeys.collectLatest { keys ->
            if (keys == pinnedHomeCatalogKeys) return@collectLatest
            pinnedHomeCatalogKeys = keys
            rebuildCatalogOrder(addonsCache)
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.loadCustomCatalogTitlesPipeline() {
    viewModelScope.launch {
        layoutPreferenceDataStore.customCatalogTitles.collectLatest { titles ->
            customCatalogTitles = titles
            scheduleUpdateCatalogRows()
        }
    }
}

internal fun HomeViewModel.observeTmdbSettingsPipeline() {
    viewModelScope.launch {
        tmdbSettingsDataStore.settings
            .collectLatest { settings ->
                val languageChanged = currentTmdbSettings.language != settings.language
                // Trailers already found would otherwise go on playing from YouTube, and titles
                // tried before would stay without one, after the switch changes.
                if (currentTmdbSettings.useTrailers != settings.useTrailers) clearTrailerPreviews()
                currentTmdbSettings = settings
                val tmdbEnabledForLayout = settings.enabled && settings.modernHomeEnabled
                val enrichEnabled = tmdbEnabledForLayout || externalMetaPrefetchEnabled
                _uiState.update { it.copy(heroEnrichmentEnabled = enrichEnabled, trailersEnabled = settings.useTrailers) }
                if (languageChanged) {
                    // Allow re-enrichment with the updated TMDB metadata selection on next focus.
                    prefetchedTmdbIds.clear()
                    prefetchedExternalMetaIds.clear()
                    _enrichedPreviews.value = emptyMap()
                    clearEnrichmentFailures()
                }
                scheduleUpdateCatalogRows()
            }
    }
}

@OptIn(FlowPreview::class)
internal fun HomeViewModel.observeInstalledAddonsPipeline() {
    viewModelScope.launch {
        combine(
            addonRepository.getInstalledAddons(),
            serverCatalog.addons,
            serverCatalog.filterRows
        ) { installed, servers, filterRows ->
            (installed.enabledAddons() + servers).withFilterRows(filterRows)
        }
            .distinctUntilChanged()
            .collectLatest { addons ->
                addonsCache = addons
                loadAllCatalogsPipeline(addons)
            }
    }
}

private fun HomeViewModel.clearTrailerPreviews() {
    trailerPreviewJob?.cancel()
    trailerPreviewJob = null
    trailerPreviewJobItemId = null
    trailerPreviewNegativeCache.clear()
    trailerPreviewUrlsState.clear()
    trailerPreviewAudioUrlsState.clear()
    activeTrailerPreviewItemId = null
}

internal suspend fun HomeViewModel.loadAllCatalogsPipeline(
    addons: List<Addon>,
    forceReload: Boolean = false
) {
    val signature = buildHomeCatalogLoadSignature(addons)
    val hasActiveLoads = synchronized(activeCatalogLoadJobs) { activeCatalogLoadJobs.any { it.isActive } }
    if (!forceReload &&
        signature == activeCatalogLoadSignature &&
        (hasActiveLoads || hasAnyCatalogRows())
    ) {
        return
    }

    activeCatalogLoadSignature = signature
    catalogsLoadInProgress = true
    // A full load leaves every catalog fresh, so the next return to Home has nothing to do.
    lastHomeCatalogRefreshAtMs = android.os.SystemClock.elapsedRealtime()
    catalogLoadGeneration += 1
    val generation = catalogLoadGeneration
    cancelInFlightCatalogLoads()
    // Before any early return below: a reload that ends with no catalogs must not leave a
    // failed row to be retried on the next resume.
    clearFailedHomeCatalogs()

    // On reload (not first load), keep existing UI data visible while new
    // catalogs load in the background to avoid a flash of empty content.
    val isReload = _uiState.value.catalogRows.isNotEmpty() || _uiState.value.homeRows.any { it !is HomeRow.BuiltIn }
    if (!isReload) {
        _uiState.update { it.copy(isLoading = true, error = null, errorKind = null, installedAddonsCount = addons.size) }
        synchronized(catalogStateLock) {
            catalogOrder.clear()
        }
        clearCatalogData()
    } else {
        _uiState.update { it.copy(error = null, errorKind = null, installedAddonsCount = addons.size) }
    }
    posterStatusReconcileJob?.cancel()
    reconcilePosterStatusObserversPipeline(emptyList())
    _fullCatalogRows.value = emptyList()
    hasRenderedFirstCatalog = false
    clearTrailerPreviews()
    prefetchedExternalMetaIds.clear()
    externalMetaPrefetchInFlightIds.clear()
    prefetchedTmdbIds.clear()
    tmdbEnrichFocusJob?.cancel()
    pendingTmdbEnrichItemId = null
    clearEnrichmentFailures()

    try {
        if (addons.isEmpty()) {
            // Built-in rows (#815) don't need an addon: rebuild them so a Watchlist with titles
            // stays on screen after the last addon is removed.
            rebuildCatalogOrder(addons)
            updateCatalogRowsPipeline()
            catalogsLoadInProgress = false
            _uiState.update { it.copy(isLoading = false, error = null, errorKind = HomeErrorKind.NO_ADDONS) }
            return
        }

        rebuildCatalogOrder(addons)

        if (isCatalogOrderEmpty()) {
            catalogsLoadInProgress = false
            _uiState.update { it.copy(isLoading = false, error = null, errorKind = HomeErrorKind.NO_CATALOG_ADDONS) }
            return
        }

        val pinnedKeys = pinnedHomeCatalogKeys
        val catalogsToLoad = addons.flatMap { addon ->
            addon.catalogs
                .filterNot {
                    !it.shouldShowOnHome() || isCatalogDisabled(
                        addonBaseUrl = addon.baseUrl,
                        addonId = addon.id,
                        type = it.apiType,
                        catalogId = it.id,
                        catalogName = it.name
                    )
                }
                .map { catalog -> addon to catalog }
        }.sortedBy { (addon, catalog) ->
            // Pinned rows sit at the top of Home, so they load first instead of as placeholders.
            val index = pinnedKeys.indexOf(catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id))
            if (index >= 0) index else Int.MAX_VALUE
        }

        // A reload keeps rows on screen while it runs, but rows of removed addons or now-disabled
        // catalogs never come back: drop them so the map doesn't keep them for the session (#826).
        retainCatalogRows(
            catalogsToLoad.mapTo(HashSet()) { (addon, catalog) ->
                catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            }
        )

        val allCatalogsToLoad = catalogsToLoad
        if (allCatalogsToLoad.isEmpty()) {
            // No home catalogs to load, but collections may still exist to render.
            catalogsLoadInProgress = false
            if (hasCatalogOrderEntries()) {
                scheduleUpdateCatalogRows()
            } else {
                _uiState.update { it.copy(isLoading = false, error = null, errorKind = HomeErrorKind.NO_CATALOG_ADDONS) }
            }
            return
        }

        // Build display title helper (respects custom titles)
        val titlesSnapshot = customCatalogTitles
        val showTypeSuffix = _uiState.value.catalogTypeSuffixEnabled
        fun displayTitle(addon: Addon, catalog: CatalogDescriptor): String {
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            val custom = titlesSnapshot[key]
            val baseName = if (!custom.isNullOrBlank()) custom else catalog.name
            val catalogName = baseName.replaceFirstChar { it.uppercase() }
            if (!showTypeSuffix) return catalogName
            // "Popular films", as people say it, not "Popular - Movies": the source is the row's
            // info layer (see CatalogRowSection), never part of its name.
            return when (catalog.apiType.lowercase()) {
                "movie" -> appContext.getString(R.string.catalog_row_films, catalogName)
                "series" -> appContext.getString(R.string.catalog_row_shows, catalogName)
                else -> catalogName
            }
        }

        // Load the first catalogs eagerly; the rest show placeholder rows until they scroll near.
        val eagerHomeCatalogs = catalogsToLoad.take(eagerCatalogLoadCount)
        val lazyHomeCatalogs = catalogsToLoad.drop(eagerCatalogLoadCount)

        // Build placeholder descriptors for lazy catalogs
        synchronized(catalogStateLock) {
            pendingLazyCatalogs.clear()
            placeholderDescriptors.clear()
        }
        lazyLoadRequestedKeys.clear()

        (eagerHomeCatalogs + lazyHomeCatalogs).forEach { (addon, catalog) ->
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            synchronized(catalogStateLock) {
                placeholderDescriptors.add(
                    HomeViewModel.PlaceholderDescriptor(
                        catalogKey = key,
                        addonId = addon.id,
                        addonName = addon.displayName,
                        addonBaseUrl = addon.baseUrl,
                        catalogId = catalog.id,
                        catalogName = catalog.name,
                        apiType = catalog.apiType,
                        displayTitle = displayTitle(addon, catalog)
                    )
                )
            }
        }

        lazyHomeCatalogs.forEach { (addon, catalog) ->
            val key = catalogKey(addonId = addon.id, type = catalog.apiType, catalogId = catalog.id)
            synchronized(catalogStateLock) {
                pendingLazyCatalogs[key] = addon to catalog
            }
        }

        Log.d(HomeViewModel.TAG,
            "Lazy loading: eager=${eagerHomeCatalogs.size} lazy=${lazyHomeCatalogs.size}"
        )

        val eagerCatalogs = eagerHomeCatalogs
        pendingCatalogLoads = eagerCatalogs.size
        eagerCatalogs.forEach { (addon, catalog) ->
            loadCatalogPipeline(addon, catalog, generation)
        }

        // Immediately schedule an update so placeholder rows appear in the UI
        // while catalogs are still loading.
        scheduleUpdateCatalogRows()

        // Safety flush: if catalogs trickle in slowly (e.g., slow addons),
        // ensure the user sees whatever content is available within a
        // reasonable window, even if not all catalogs have completed yet.
        if (eagerCatalogs.size > 1) {
            viewModelScope.launch {
                delay(800L)
                if (pendingCatalogLoads > 0 && hasAnyCatalogRows()) {
                    Log.d(HomeViewModel.TAG, "Safety flush: pending=$pendingCatalogLoads — forcing UI update")
                    scheduleUpdateCatalogRows()
                }
            }
        }
    } catch (e: Exception) {
        catalogsLoadInProgress = false
        _uiState.update { it.copy(isLoading = false, error = e.message, errorKind = HomeErrorKind.LOAD_FAILED) }
    }
}

internal fun HomeViewModel.loadCatalogPipeline(
    addon: Addon,
    catalog: CatalogDescriptor,
    generation: Long,
    /** True only for the ON_RESUME refresh, where a row already on screen must be merged into. */
    isRefresh: Boolean = false,
    requestedByUser: Boolean = false,
    forceReplace: Boolean = false
) {
    val loadJob = viewModelScope.launch {
        var hasCountedCompletion = false
        catalogLoadSemaphore.withPermit {
            if (generation != catalogLoadGeneration) return@withPermit
            val supportsSkip = catalog.supportsExtra("skip")
            val skipStep = catalog.skipStep()
            Log.d(
                HomeViewModel.TAG,
                "Loading home catalog addonId=${addon.id} addonName=${addon.name} type=${catalog.apiType} catalogId=${catalog.id} catalogName=${catalog.name} supportsSkip=$supportsSkip skipStep=$skipStep"
            )
            catalogRepository.getCatalog(
                addonBaseUrl = addon.baseUrl,
                addonId = addon.id,
                addonName = addon.displayName,
                catalogId = catalog.id,
                catalogName = catalog.name,
                type = catalog.apiType,
                skip = 0,
                skipStep = skipStep,
                extraArgs = catalog.requiredBrowseExtraArgs().orEmpty(),
                supportsSkip = supportsSkip,
                // A refresh merges into rows already on screen, so only a fresh load needs the cache.
                cachedFirst = !isRefresh
            ).collect { result ->
                if (generation != catalogLoadGeneration) return@collect
                when (result) {
                    is NetworkResult.Success -> {
                        val key = catalogKey(
                            addonId = addon.id,
                            type = catalog.apiType,
                            catalogId = catalog.id
                        )
                        if (!isRefresh || !mergeRefreshedCatalogRow(key, result.data, requestedByUser, forceReplace)) {
                            replaceCatalogRow(key, result.data)
                        }
                        onHomeCatalogLoaded(key)
                        // Trigger MDBList batch for newly loaded catalog data.
                        onCatalogRowItemsChanged(key)
                        // Remove placeholder descriptor now that real data is available
                        synchronized(catalogStateLock) {
                            placeholderDescriptors.removeAll { it.catalogKey == key }
                        }
                        if (!hasCountedCompletion) {
                            pendingCatalogLoads = (pendingCatalogLoads - 1).coerceAtLeast(0)
                            hasCountedCompletion = true
                        }
                        Log.d(
                            HomeViewModel.TAG,
                            "Home catalog loaded addonId=${addon.id} type=${catalog.apiType} catalogId=${catalog.id} items=${result.data.items.size} pending=$pendingCatalogLoads"
                        )
                        if (pendingCatalogLoads == 0) {
                            catalogsLoadInProgress = false
                        }
                        // Every arrival schedules a rebuild; the debounce in
                        // scheduleUpdateCatalogRows coalesces bursts. Waiting for
                        // pending == 0 left loaded rows on shimmer behind one slow
                        // or hung addon (TheShield2594/fetch#800).
                        scheduleUpdateCatalogRows()
                    }
                    is NetworkResult.Error -> {
                        val errorKey = catalogKey(
                            addonId = addon.id,
                            type = catalog.apiType,
                            catalogId = catalog.id
                        )
                        // Remove placeholder on error so it doesn't show forever
                        synchronized(catalogStateLock) {
                            placeholderDescriptors.removeAll { it.catalogKey == errorKey }
                        }
                        if (!hasCountedCompletion) {
                            pendingCatalogLoads = (pendingCatalogLoads - 1).coerceAtLeast(0)
                            hasCountedCompletion = true
                        }
                        Log.w(
                            HomeViewModel.TAG,
                            "Home catalog failed addonId=${addon.id} type=${catalog.apiType} catalogId=${catalog.id} code=${result.code} message=${result.message}"
                        )
                        if (pendingCatalogLoads == 0) {
                            catalogsLoadInProgress = false
                        }
                        // Remember the row and retry it, instead of losing it for the session.
                        onHomeCatalogLoadFailed(errorKey, addon, catalog, generation, result.message)
                        // Same as the success path: drop the failed row's placeholder now.
                        scheduleUpdateCatalogRows()
                    }
                    NetworkResult.Loading -> {
                        /* Handled by individual row */
                    }
                }
            }
        }
    }
    registerCatalogLoadJob(loadJob)
}

internal fun HomeViewModel.loadMoreCatalogItemsPipeline(catalogId: String, addonId: String, type: String) {
    val key = catalogKey(addonId = addonId, type = type, catalogId = catalogId)
    val currentRow = readCatalogRow(key)

    if (currentRow == null) {
        return
    }

    if (currentRow.isLoading || !currentRow.hasMore) {
        return
    }
    if (key in _loadingCatalogs.value) {
        return
    }

    updateCatalogRow(key) { it.copy(isLoading = true) }
    _loadingCatalogs.update { it + key }
    // A page fetched before a reload must not merge into the reloaded row: the reload bumps the
    // generation and cancels the job (it is registered with the catalog loads).
    val generation = catalogLoadGeneration

    val loadMoreJob = viewModelScope.launch {
        // Two installs of one addon share an id, so the row's base URL picks the right one.
        val addon = addonsCache.find { it.id == addonId && it.baseUrl == currentRow.addonBaseUrl }
            ?: addonsCache.find { it.id == addonId }
        if (addon == null) {
            // The addon was removed since the row loaded: stop the row's spinner.
            updateCatalogRow(key) { it.copy(isLoading = false, hasMore = false) }
            _loadingCatalogs.update { it - key }
            scheduleUpdateCatalogRows()
            return@launch
        }
        val descriptor = addon.catalogs.firstOrNull { it.id == catalogId && it.apiType == currentRow.apiType }

        val nextSkip = currentRow.nextCatalogSkip()
        catalogRepository.getCatalog(
            addonBaseUrl = addon.baseUrl,
            addonId = addon.id,
            addonName = addon.displayName,
            catalogId = catalogId,
            catalogName = currentRow.catalogName,
            type = currentRow.apiType,
            skip = nextSkip,
            skipStep = currentRow.skipStep,
            extraArgs = descriptor?.requiredBrowseExtraArgs().orEmpty(),
            supportsSkip = currentRow.supportsSkip
        ).collect { result ->
            if (generation != catalogLoadGeneration) {
                _loadingCatalogs.update { it - key }
                updateCatalogRow(key) { it.copy(isLoading = false) }
                return@collect
            }
            when (result) {
                is NetworkResult.Success -> {
                    updateCatalogRow(key) { latestRow ->
                        latestRow.mergeCatalogPage(result.data)
                    }
                    _loadingCatalogs.update { it - key }
                    scheduleUpdateCatalogRows()
                    onCatalogRowItemsChanged(key)
                }
                is NetworkResult.Error -> {
                    updateCatalogRow(key) { it.copy(isLoading = false) }
                    _loadingCatalogs.update { it - key }
                    scheduleUpdateCatalogRows()
                }
                NetworkResult.Loading -> { }
            }
        }
    }
    loadMoreJob.invokeOnCompletion { cause ->
        if (cause == null) return@invokeOnCompletion
        // Cancelled by a reload: free the key and stop the spinner, so the row can page again
        // even when its reload fails and the old row stays on screen.
        _loadingCatalogs.update { it - key }
        updateCatalogRow(key) { it.copy(isLoading = false) }
    }
    registerCatalogLoadJob(loadMoreJob)
}

internal suspend fun HomeViewModel.updateCatalogRowsPipeline() {
    val (orderedKeys, unfilteredCatalogSnapshot) = snapshotCatalogState()
    // Profile limits apply before anything else so rows, hero and grid all respect them; then the
    // profile's "Not interested" titles and, with "Hide watched", watched ones (#650). See all
    // shows these same rows, so it leaves them out too.
    val visibility = titleVisibility.visibility.value
    val catalogSnapshot = unfilteredCatalogSnapshot.mapValues { (_, row) ->
        visibility.filterCatalogRow(parentalControls.filterRow(row))
    }
    val collectionsSnapshot = collectionsCache.associateBy { "collection_${it.id}" }
    val hideUnreleased = _uiState.value.hideUnreleasedContent
    val titlesSnapshot = customCatalogTitles

    // "Approved titles only" on a kids profile: its approved titles come first.
    val approvedRows = approvedTitleRows(
        approvedOnly = parentalControls.activeKidsRules.value?.approvedTitlesOnly == true,
        lists = parentalControls.activeFilterTitleLists.value,
        moviesTitle = appContext.getString(com.fetch.tv.R.string.kids_approved_movies),
        showsTitle = appContext.getString(com.fetch.tv.R.string.kids_approved_shows)
    )
    val catalogDisplayRows = withContext(Dispatchers.Default) {
        val rawRows = orderedKeys.mapNotNull { key ->
            val row = catalogSnapshot[key] ?: return@mapNotNull null
            val custom = titlesSnapshot[key]
            if (!custom.isNullOrBlank()) row.copy(catalogName = custom) else row
        }
        if (hideUnreleased) {
            val today = LocalDate.now()
            rawRows.map { it.filterReleasedItems(today) }
        } else {
            rawRows
        }
    }

    _fullCatalogRows.update { rows ->
        if (rows == catalogDisplayRows) rows else catalogDisplayRows
    }

    val displayRows = approvedRows + catalogDisplayRows
    val computedHomeRows = withContext(Dispatchers.Default) {
        val computedHomeRows = buildList {
            approvedRows.forEach { add(HomeRow.Catalog(it)) }
            val displayRowsByKey = displayRows.associateBy { it.legacyKey() }
            // Build a lookup of placeholder descriptors by key for lazy catalogs
            val placeholdersByKey = synchronized(catalogStateLock) {
                placeholderDescriptors.associateBy { it.catalogKey }
            }
            val addedCollectionIds = mutableSetOf<String>()
            collectionsCache.forEach { collection ->
                val key = "collection_${collection.id}"
            if (collection.pinToTop && key !in disabledHomeCatalogKeys && addedCollectionIds.add(collection.id)) {
                add(HomeRow.CollectionRow(collection))
            }
        }
        for (key in orderedKeys) {
            if (key in disabledHomeCatalogKeys) continue
            // A built-in row (#815) only marks its place; the presentation fills it.
            val builtIn = com.fetch.tv.domain.model.HomeBuiltInRow.fromKey(key)
            if (builtIn != null) {
                add(HomeRow.BuiltIn(builtIn))
                continue
            }
            val collectionEntry = collectionsSnapshot[key]
            if (collectionEntry != null) {
                if (!collectionEntry.pinToTop && addedCollectionIds.add(collectionEntry.id)) {
                    add(HomeRow.CollectionRow(collectionEntry))
                }
            } else {
                    val catalogRow = displayRowsByKey[key]
                    if (catalogRow != null && catalogRow.items.isNotEmpty()) {
                        // Only the Home row is capped (#826): See all reads the stored row and
                        // keeps paginating past HOME_CATALOG_ROW_MAX_ITEMS.
                        add(HomeRow.Catalog(catalogRow.cappedForHome()))
                    } else {
                        val placeholder = placeholdersByKey[key]
                        if (placeholder != null) {
                            add(HomeRow.PlaceholderCatalog(
                                catalogKey = placeholder.catalogKey,
                                stableCatalogKey = catalogRowStableKey(
                                    placeholder.addonId,
                                    placeholder.addonBaseUrl,
                                    placeholder.apiType,
                                    placeholder.catalogId
                                ),
                                addonId = placeholder.addonId,
                                addonName = placeholder.addonName,
                                addonBaseUrl = placeholder.addonBaseUrl,
                                catalogId = placeholder.catalogId,
                                catalogName = placeholder.catalogName,
                                apiType = placeholder.apiType,
                                displayTitle = placeholder.displayTitle
                            ))
                    }
                }
            }
        }
    }

        computedHomeRows
    }

    // Clear any stale error when content is now available (e.g., catalogs
    // loaded after the initial startup race set an error).
    // Only rows Home can draw count: a catalog that loaded empty is not on screen, so it must not
    // hide the error and Retry when the others failed (#798). Placeholders, collections and
    // approved rows are all in computedHomeRows.
    // A built-in row (#815) is only a slot: it counts when it has titles to show.
    val hasContent = computedHomeRows.any { it !is HomeRow.BuiltIn } ||
        computedHomeRows.hasBuiltInRowContent(_uiState.value.builtInRowsWithContent) ||
        displayRows.any { it.items.isNotEmpty() }

    _uiState.update { state ->
        // With nothing to show once every load has settled, a failed catalog means the load
        // failed: show the error with Retry, not "No catalogs" (#798).
        val error = homeErrorAfterRowsUpdate(
            hasContent = hasContent,
            pendingLoads = pendingCatalogLoads,
            failedCatalogs = failedHomeCatalogs.size,
            firstFailureMessage = firstHomeCatalogErrorMessage,
            current = HomeErrorState(kind = state.errorKind, message = state.error)
        )
        state.copy(
            catalogRows = if (state.catalogRows == displayRows) state.catalogRows else displayRows,
            homeRows = if (state.homeRows == computedHomeRows) state.homeRows else computedHomeRows,
            isLoading = false,
            error = error.message,
            errorKind = error.kind
        )
    }

    schedulePosterStatusReconcilePipeline(displayRows)
}

internal fun HomeViewModel.schedulePosterStatusReconcilePipeline(rows: List<CatalogRow>) {
    posterStatusReconcileJob?.cancel()
    if (rows.isEmpty()) {
        reconcilePosterStatusObserversPipeline(rows)
        return
    }
    posterStatusReconcileJob = viewModelScope.launch {
        delay(500)
        reconcilePosterStatusObserversPipeline(rows)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.reconcilePosterStatusObserversPipeline(rows: List<CatalogRow>) {
    val allMovieItemsByKey = linkedMapOf<String, String>()
    rows.asSequence()
        .flatMap { row -> row.items.asSequence() }
        .filter { it.apiType.equals("movie", ignoreCase = true) }
        .forEach { item ->
            val key = homeItemStatusKey(item.id, item.apiType)
            if (key !in allMovieItemsByKey) {
                allMovieItemsByKey[key] = item.id
            }
        }
    val desiredMovieKeys = allMovieItemsByKey.keys

    val allSeriesItemsByKey = homeSeriesStatusKeys(rows.asSequence().flatMap { row -> row.items.asSequence() })


    if (desiredMovieKeys != lastMovieWatchedItemKeys) {
        lastMovieWatchedItemKeys = desiredMovieKeys
        movieWatchedBatchJob?.cancel()

        if (desiredMovieKeys.isNotEmpty()) {
            movieWatchedBatchJob = viewModelScope.launch {
                watchProgressRepository.observeWatchedMovieIds()
                    .collectLatest { watchedIds ->
                        _uiState.update { state ->
                            val movieStatus = buildMap {
                                allMovieItemsByKey.forEach { (statusKey, contentId) ->
                                    put(statusKey, contentId in watchedIds)
                                }
                            }
                            // Merge with existing status to preserve series entries.
                            val merged = state.movieWatchedStatus
                                .filterKeys { it !in desiredMovieKeys } + movieStatus
                            if (state.movieWatchedStatus == merged) {
                                state
                            } else {
                                state.copy(movieWatchedStatus = merged)
                            }
                        }
                    }
            }
        }
    }

    // Update series watched status from CW pipeline's fully-watched resolution.
    // This piggybacks on the meta lookups CW already performs — no extra network calls.
    // Keyed on the series on screen, so a catalog update that shows the same series leaves the
    // running observer alone instead of restarting it and regrouping every watched item (#824).
    if (allSeriesItemsByKey == lastSeriesWatchedItemKeys && seriesWatchedObserverJob?.isActive == true) {
        return
    }
    lastSeriesWatchedItemKeys = allSeriesItemsByKey
    if (allSeriesItemsByKey.isNotEmpty()) {
        seriesWatchedObserverJob?.cancel()
        // The reconcile saves under this profile only: a switch cancels the observer, and a value
        // reaching it after the switch is dropped rather than written under the new profile.
        val observerProfileId = profileManager.currentProfileId()
        seriesWatchedObserverJob = viewModelScope.launch {
            combine(
                fullyWatchedSeriesIds.fullyWatchedSeriesIds,
                sharedWatchedItems
            ) { fullyWatched, watchedItems ->
                fullyWatched to watchedItems
            }.mapLatest { (fullyWatched, watchedItems) ->
                if (profileManager.currentProfileId() != observerProfileId) return@mapLatest null
                // On Default: the reconcile groups every watched item. It only computes; the
                // holder write happens on Main below.
                val reconcile = if (
                    watchProgressRepository.activeProviderOwnsCompletedHistoryProjection()
                ) {
                    SeriesWatchedReconcile(fullyWatched, holderUpdate = null)
                } else {
                    reconcileFullyWatchedFromLocalItems(
                        fullyWatched = fullyWatched,
                        watchedItems = watchedItems,
                        seriesContentIds = allSeriesItemsByKey.values
                    )
                }
                val status = buildMap<String, Boolean> {
                    allSeriesItemsByKey.forEach { (statusKey, contentId) ->
                        put(statusKey, contentId in reconcile.fullyWatched)
                    }
                }
                reconcile to status
            }.flowOn(Dispatchers.Default)
                .filterNotNull()
                // Home is covered while the player is open; badges catch up once it closes.
                .pausedWhilePlayerOpen(com.fetch.tv.core.player.PlayerSessionTracker.isSessionOpen)
                .collect { (reconcile, seriesStatus) ->
                    // On Main, like the profile-switch handler: a switch either happened before
                    // this check (the result is dropped) or happens after the write, and then
                    // clears the holder and cancels this observer.
                    if (profileManager.currentProfileId() != observerProfileId) return@collect
                    reconcile.holderUpdate?.let { (ids, validatedIds) ->
                        if (ids != fullyWatchedSeriesIds.fullyWatchedSeriesIds.value) {
                            fullyWatchedSeriesIds.updateWithValidation(ids, validatedIds, profileId = observerProfileId)
                        }
                    }
                    _uiState.update { state ->
                        val merged = state.movieWatchedStatus
                            .filterKeys { it !in allSeriesItemsByKey.keys } + seriesStatus
                        if (state.movieWatchedStatus == merged) state
                        else state.copy(movieWatchedStatus = merged)
                    }
                }
        }
    } else {
        seriesWatchedObserverJob?.cancel()
        seriesWatchedObserverJob = null
    }
}

/**
 * The fully watched series once local watched items are merged in, and the holder update that
 * merge needs (ids, validated ids), if any. Pure apart from reading the badge cache, so it can run
 * off Main; the caller applies the update.
 */
internal data class SeriesWatchedReconcile(
    val fullyWatched: Set<String>,
    val holderUpdate: Pair<Set<String>, Set<String>>?
)

private fun HomeViewModel.reconcileFullyWatchedFromLocalItems(
    fullyWatched: Set<String>,
    watchedItems: List<WatchedItem>,
    seriesContentIds: Iterable<String>
): SeriesWatchedReconcile {
    val watchedEpisodesByContentId = watchedItems
        .filter { it.season != null && it.episode != null }
        .groupBy { it.contentId }
        .mapValues { (_, items) -> items.map { it.season!! to it.episode!! }.toSet() }
    val cacheResolvedIds = mutableSetOf<String>()
    val cacheResolvedFullyWatched = buildSet {
        seriesContentIds.forEach { contentId ->
            val requiredEpisodes = synchronized(cwBadgeEpisodeCache) {
                cwBadgeEpisodeCache["series:$contentId"] ?: cwBadgeEpisodeCache["tv:$contentId"]
            } ?: return@forEach
            cacheResolvedIds.add(contentId)
            val watchedEpisodes = watchedEpisodesByContentId[contentId].orEmpty()
            if (isFullyWatchedAgainstAiredList(requiredEpisodes, watchedEpisodes)) {
                add(contentId)
            }
        }
    }
    if (cacheResolvedIds.isEmpty()) return SeriesWatchedReconcile(fullyWatched, holderUpdate = null)
    val mergedHolderIds = (fullyWatched - cacheResolvedIds) + cacheResolvedFullyWatched
    return SeriesWatchedReconcile(mergedHolderIds, holderUpdate = mergedHolderIds to cacheResolvedIds)
}

/**
 * Re-request page 1 of every catalog that is already on screen and swap each result in
 * place.  Unlike [loadAllCatalogsPipeline] with `forceReload`, this leaves the row list,
 * its order and the loading placeholders untouched, so the vertical layout never reflows
 * and focus stays on the card the user left it on.
 */
/**
 * Merges a freshly fetched page 1 into the row that is already on screen.
 *
 * Returns true when the row has been dealt with here, false when the caller should just replace
 * it.  Three outcomes, in order:
 *
 *  - **nothing changed**: keep the row, and with it the pages the user has already paginated in;
 *  - **a pure prepend**: the addon put items in front and what follows still matches the head of
 *    the row, in order.  Nothing disappears and no card changes identity, so this is applied
 *    straight away even while the row holds focus.  The pagination window moves by the same
 *    amount, otherwise the next page would re-serve items the row already has;
 *  - **a real restructuring**: reorder, removal or turnover.  Rebuilding drops the cards under
 *    the focus ring, so the row the user has focus on is left alone and picked up on a later
 *    pass, once focus has moved on.
 */
internal fun HomeViewModel.mergeRefreshedCatalogRow(
    key: String,
    fresh: CatalogRow,
    /** True when the user asked for the refresh, in which case seeing the change wins over
     *  keeping their place in the row they happen to be on. */
    requestedByUser: Boolean = false,
    /** True when poster URLs may have changed (e.g. custom poster pattern update).
     *  Forces a full row replacement even if IDs haven't changed. */
    forceReplace: Boolean = false
): Boolean {
    // A newer page supersedes one held back for the focused row.
    deferredFocusedRowRefreshes.remove(fresh.stableKey())
    val current = readCatalogRow(key) ?: return false
    if (current.items.isEmpty()) return false
    if (fresh.items.isEmpty()) return true
    if (forceReplace) return false

    val identity = { item: com.fetch.tv.domain.model.MetaPreview -> item.apiType + ":" + item.id }
    val currentIds = current.items.map(identity)
    val freshIds = fresh.items.map(identity)

    if (freshIds == currentIds.take(freshIds.size)) {
        return true
    }

    val existing = currentIds.toHashSet()
    val added = fresh.items.takeWhile { identity(it) !in existing }
    val rest = freshIds.drop(added.size)
    val isPrepend = added.isNotEmpty() && rest.isNotEmpty() &&
        rest.size <= currentIds.size &&
        rest.indices.all { rest[it] == currentIds[it] }

    val focusedRowKey = liveFocusedRowKey
    val rowHasFocus = focusedRowKey != null && focusedRowKey == fresh.stableKey()

    if (isPrepend) {
        // Nothing is removed and every card already on screen keeps its key, so the focused card
        // only shifts along and its node is reused.
        val shiftedSkip = if (current.supportsSkip && current.nextSkip > 0) {
            current.nextSkip + added.size
        } else {
            current.nextSkip
        }
        replaceCatalogRow(key, current.copy(items = added + current.items, nextSkip = shiftedSkip))
        Log.d(
            HomeViewModel.TAG,
            "Home catalog refresh: +${added.size} item(s) catalogId=${fresh.catalogId}"
        )
        onCatalogRowItemsChanged(key)
        return true
    }

    // The row was restructured. Rebuilding it drops the cards under the focus ring, so leave the
    // focused row alone and apply the new page as soon as focus moves off it (#799).
    if (rowHasFocus && !requestedByUser) {
        deferredFocusedRowRefreshes[fresh.stableKey()] = DeferredHomeRowRefresh(key, fresh)
        return true
    }
    return false
}


internal fun HomeViewModel.refreshVisibleCatalogsPipeline(requestedByUser: Boolean = false, forceReplace: Boolean = false) {
    val loadedKeys = synchronized(catalogStateLock) { catalogsMap.keys.toSet() }
    if (loadedKeys.isEmpty()) return

    val toRefresh = addonsCache.flatMap { addon ->
        addon.catalogs
            .filter { catalog ->
                catalog.isBrowsableOnHome() && catalogKey(
                    addonId = addon.id,
                    type = catalog.apiType,
                    catalogId = catalog.id
                ) in loadedKeys
            }
            .map { catalog -> addon to catalog }
    }
    if (toRefresh.isEmpty()) return

    Log.d(HomeViewModel.TAG, "Refreshing ${toRefresh.size} home catalogs in place")
    val generation = catalogLoadGeneration
    pendingCatalogLoads += toRefresh.size
    toRefresh.forEach { (addon, catalog) ->
        loadCatalogPipeline(addon, catalog, generation, isRefresh = true, requestedByUser = requestedByUser, forceReplace = forceReplace)
    }
}
