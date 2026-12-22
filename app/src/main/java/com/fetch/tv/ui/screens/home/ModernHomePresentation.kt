package com.fetch.tv.ui.screens.home

import com.fetch.tv.ui.components.hero.HeroPreview

import android.content.Context
import androidx.compose.runtime.Immutable
import com.fetch.tv.LocaleCache
import com.fetch.tv.R
import com.fetch.tv.core.util.withAppLocale
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.fetch.tv.domain.model.stableItemKey
import com.fetch.tv.domain.model.legacyKey
import com.fetch.tv.ui.util.StableList
import com.fetch.tv.ui.util.asStable
import kotlinx.coroutines.withContext

@Immutable
internal data class ModernHomePresentationInput(
    val homeRows: List<HomeRow>,
    val catalogRows: List<CatalogRow>,
    val becauseYouWatchedRows: List<CatalogRow> = emptyList(),
    val continueWatchingItems: List<ContinueWatchingItem>,
    val upcomingItems: List<ContinueWatchingItem>,
    /**
     * Ready watchlist movies not already in Continue Watching: all Ready tonight shows. Ready
     * Continue Watching titles carry the ready dot in their own row instead of repeating here.
     */
    val readyWatchlistMovies: List<com.fetch.tv.domain.model.LibraryEntry> = emptyList(),
    /** The Watchlist row's titles (#815), newest first and already as this Home may show them. */
    val watchlistEntries: List<com.fetch.tv.domain.model.LibraryEntry> = emptyList(),
    /** The New episodes row's cards (#815); see [newEpisodeItems]. */
    val newEpisodeItems: List<ContinueWatchingItem.NextUp> = emptyList(),
    /** The Live Now row's games, as [HomeLiveNowRow] found them; empty leaves the row out. */
    val liveNow: LiveNowGames = LiveNowGames(),
    /** Order keys of catalog rows drawn as a Top 10 chart (#815); empty where none may show. */
    val chartRowKeys: Set<String> = emptySet(),
    /** The time New episodes' air days are told against. */
    val nowMs: Long = 0L,
    /** Videos for the YouTube subscriptions row; empty leaves the row out. See [HomeYouTubeRow]. */
    val youTubeVideos: List<com.fetch.tv.data.youtube.YouTubeVideo> = emptyList(),
    /** A kids profile's Home: no recommendations, and at most [KIDS_HOME_MAX_ROWS] rows after Continue Watching. */
    val kidsHome: Boolean = false,
    /** A Simple profile's Home: Continue Watching and favourites only; see [forSimpleHome]. */
    val simpleHome: Boolean = false,
    val useLandscapePosters: Boolean,
    val showCatalogTypeSuffix: Boolean,
    val showFullReleaseDate: Boolean,
    val showImdbRatings: Boolean,
    val detailImdbRatingsVisibility: com.fetch.tv.domain.model.DetailImdbRatingsVisibility =
        com.fetch.tv.domain.model.DetailImdbRatingsVisibility.SHOW_ALL,
    val localeTag: String,
    /** The profile's Movies / Shows filter (#814). */
    val contentFilter: HomeContentFilter = HomeContentFilter.ALL,
    /** Watched state by [homeItemStatusKey], so the Spotlight leaves watched titles out (#813). */
    val watchedStatus: Map<String, Boolean> = emptyMap(),
    /** The day the Spotlight is picked for; see [spotlightDay]. */
    val spotlightDay: Long = 0L
)

internal fun buildModernHomePresentation(
    input: ModernHomePresentationInput,
    cache: ModernCarouselRowBuildCache,
    context: Context,
    maxCatalogRows: Int? = null
): ModernHomePresentationState {
    // A saved filter that would leave nothing (its addon was removed, say) falls back to All,
    // so Home never ends up empty with the filter out of reach.
    val contentFilters = availableHomeContentFilters(input)
    val contentFilter = input.contentFilter.takeIf { it in contentFilters } ?: HomeContentFilter.ALL
    @Suppress("NAME_SHADOWING") val input = input.filteredBy(contentFilter)
    val visibleHomeRows = resolveVisibleHomeRows(input)
    val localizedContext = context.withAppLocale()
    val strContinueWatching = localizedContext.getString(R.string.continue_watching)
    val strAirsDate = localizedContext.getString(R.string.cw_airs_date)
    val strUpcoming = localizedContext.getString(R.string.cw_upcoming)
    val strTypeMovie = localizedContext.getString(R.string.type_movie)
    val strTypeSeries = localizedContext.getString(R.string.type_series)

    val rows = buildList {
        val activeCatalogKeys = LinkedHashSet<String>()
        val activeCollectionKeys = LinkedHashSet<String>()
        val catalogRowLimit = maxCatalogRows?.coerceAtLeast(0)
        var renderedCatalogRows = 0

        if (input.continueWatchingItems.isNotEmpty()) {
            val reuseContinueWatchingRow =
                cache.continueWatchingRow != null &&
                    cache.continueWatchingItems == input.continueWatchingItems &&
                    cache.continueWatchingTitle == strContinueWatching &&
                    cache.continueWatchingAirsDateTemplate == strAirsDate &&
                    cache.continueWatchingUpcomingLabel == strUpcoming &&
                    cache.continueWatchingUseLandscapePosters == input.useLandscapePosters &&
                    cache.continueWatchingShowImdbRatings == input.showImdbRatings
            val continueWatchingRow = if (reuseContinueWatchingRow) {
                checkNotNull(cache.continueWatchingRow)
            } else {
                HomeRowModel(
                    key = MODERN_CONTINUE_WATCHING_ROW_KEY,
                    title = strContinueWatching,
                    globalRowIndex = -1,
                    items = input.continueWatchingItems.map { item ->
                        buildContinueWatchingItem(
                            item = item,
                            useLandscapePosters = input.useLandscapePosters,
                            detailImdbRatingsVisibility = input.detailImdbRatingsVisibility,
                            airsDateTemplate = strAirsDate,
                            upcomingLabel = strUpcoming,
                            context = localizedContext
                        )
                    }.asStable()
                )
            }
            cache.continueWatchingItems = input.continueWatchingItems
            cache.continueWatchingTitle = strContinueWatching
            cache.continueWatchingAirsDateTemplate = strAirsDate
            cache.continueWatchingUpcomingLabel = strUpcoming
            cache.continueWatchingUseLandscapePosters = input.useLandscapePosters
            cache.continueWatchingShowImdbRatings = input.showImdbRatings
            cache.continueWatchingRow = continueWatchingRow
            add(continueWatchingRow)
        } else {
            cache.continueWatchingItems = emptyList()
            cache.continueWatchingRow = null
            // Nothing to resume: lead with a few featured titles instead (#813). Not on a kids or
            // Simple Home.
            if (!input.kidsHome && !input.simpleHome) {
                buildSpotlightRow(
                    sourceRows = visibleHomeRows.mapNotNull { (it as? HomeRow.Catalog)?.row },
                    input = input,
                    title = localizedContext.getString(R.string.home_row_spotlight),
                    strTypeMovie = strTypeMovie,
                    strTypeSeries = strTypeSeries
                )?.let(::add)
            }
        }

        // Ready tonight: watchlist movies that will start instantly. Continue Watching titles
        // aren't repeated here; the ready dot marks them in the row above. The cards open their
        // detail page, where Play names the same ready pick.
        if (input.readyWatchlistMovies.size >= READY_TONIGHT_MIN_ITEMS) {
            val watchlistCards = input.readyWatchlistMovies.map { entry ->
                buildCatalogItem(
                    item = entry.toMetaPreview(),
                    row = readyWatchlistRow(entry),
                    useLandscapePosters = input.useLandscapePosters,
                    occurrence = 0,
                    strTypeMovie = strTypeMovie,
                    strTypeSeries = strTypeSeries,
                    showFullReleaseDate = input.showFullReleaseDate
                )
            }
            add(
                HomeRowModel(
                    key = MODERN_READY_TONIGHT_ROW_KEY,
                    title = localizedContext.getString(R.string.home_row_ready_tonight),
                    subtitle = localizedContext.getString(R.string.home_row_ready_tonight_explainer),
                    globalRowIndex = -1,
                    items = watchlistCards.asStable()
                )
            )
        }

        // Upcoming row (SPLIT_UPCOMING mode)
        val strUpcomingSectionTitle = localizedContext.getString(R.string.upcoming_section_title)
        if (input.upcomingItems.isNotEmpty()) {
            val reuseUpcomingRow =
                cache.upcomingRow != null &&
                    cache.upcomingItems == input.upcomingItems &&
                    cache.upcomingTitle == strUpcomingSectionTitle &&
                    cache.upcomingUseLandscapePosters == input.useLandscapePosters &&
                    cache.upcomingShowImdbRatings == input.showImdbRatings
            val upcomingRow = if (reuseUpcomingRow) {
                checkNotNull(cache.upcomingRow)
            } else {
                HomeRowModel(
                    key = MODERN_UPCOMING_ROW_KEY,
                    title = strUpcomingSectionTitle,
                    globalRowIndex = -1,
                    items = input.upcomingItems.map { item ->
                        buildContinueWatchingItem(
                            item = item,
                            useLandscapePosters = input.useLandscapePosters,
                            detailImdbRatingsVisibility = input.detailImdbRatingsVisibility,
                            airsDateTemplate = strAirsDate,
                            upcomingLabel = strUpcoming,
                            context = localizedContext
                        )
                    }.asStable()
                )
            }
            cache.upcomingItems = input.upcomingItems
            cache.upcomingTitle = strUpcomingSectionTitle
            cache.upcomingUseLandscapePosters = input.useLandscapePosters
            cache.upcomingShowImdbRatings = input.showImdbRatings
            cache.upcomingRow = upcomingRow
            add(upcomingRow)
        } else {
            cache.upcomingItems = emptyList()
            cache.upcomingRow = null
        }

        // A kids Home never shows it, whatever the loader sent.
        if (input.youTubeVideos.isNotEmpty() && !input.kidsHome) {
            add(
                HomeRowModel(
                    key = MODERN_YOUTUBE_ROW_KEY,
                    title = localizedContext.getString(R.string.youtube_home_row_label),
                    globalRowIndex = -1,
                    items = input.youTubeVideos.map(::buildYouTubeVideoItem).asStable()
                )
            )
        }

        visibleHomeRows.forEachIndexed { index, homeRow ->
            when (homeRow) {
                is HomeRow.BuiltIn -> {
                    when (homeRow.kind) {
                        com.fetch.tv.domain.model.HomeBuiltInRow.WATCHLIST -> buildWatchlistRow(
                            input = input,
                            title = localizedContext.getString(R.string.home_row_watchlist),
                            strTypeMovie = strTypeMovie,
                            strTypeSeries = strTypeSeries
                        )
                        com.fetch.tv.domain.model.HomeBuiltInRow.NEW_EPISODES -> buildNewEpisodesRow(
                            input = input,
                            context = localizedContext,
                            airsDateTemplate = strAirsDate,
                            upcomingLabel = strUpcoming
                        )
                        com.fetch.tv.domain.model.HomeBuiltInRow.LIVE_NOW -> buildLiveNowRow(
                            input = input,
                            context = localizedContext
                        )
                    }?.let(::add)
                }

                is HomeRow.Catalog -> {
                    val row = homeRow.row
                    if (catalogRowLimit != null && renderedCatalogRows >= catalogRowLimit) {
                        return@forEachIndexed
                    }
                    renderedCatalogRows++
                    val rowKey = catalogRowKey(row)
                    activeCatalogKeys += rowKey
                    val cached = cache.catalogRows[rowKey]
                    val currentLocaleTag = LocaleCache.localeTag
                    val canReuseMappedRow =
                        cached != null &&
                            cached.source == row &&
                            cached.useLandscapePosters == input.useLandscapePosters &&
                            cached.showCatalogTypeSuffix == input.showCatalogTypeSuffix &&
                            cached.showImdbRatings == input.showImdbRatings &&
                            cached.localeTag == currentLocaleTag

                    val mappedRow = if (canReuseMappedRow) {
                        val cachedMappedRow = checkNotNull(cached).mappedRow
                        if (cachedMappedRow.globalRowIndex == index) {
                            cachedMappedRow
                        } else {
                            cachedMappedRow.copy(globalRowIndex = index)
                        }
                    } else {
                        val rowItemOccurrenceCounts = mutableMapOf<String, Int>()
                        val rowItemCache = cache.catalogItemCache.getOrPut(rowKey) { mutableMapOf() }
                        HomeRowModel(
                            key = rowKey,
                            title = catalogRowTitle(
                                row = row,
                                showCatalogTypeSuffix = input.showCatalogTypeSuffix,
                                strTypeMovie = strTypeMovie,
                                strTypeSeries = strTypeSeries
                            ),
                            globalRowIndex = index,
                            catalogId = row.catalogId,
                            addonId = row.addonId,
                            apiType = row.apiType,
                            supportsSkip = row.supportsSkip,
                            hasMore = row.hasMore,
                            isLoading = row.isLoading,
                            items = row.items.mapIndexed { itemIndex, item ->
                                val occurrence = rowItemOccurrenceCounts.getOrDefault(item.id, 0)
                                rowItemOccurrenceCounts[item.id] = occurrence + 1
                                val cacheKey = "${item.id}_$occurrence"
                                val cachedItem = rowItemCache[cacheKey]
                                if (cachedItem != null &&
                                    cachedItem.source == item &&
                                    cachedItem.useLandscapePosters == input.useLandscapePosters &&
                                    cachedItem.showFullReleaseDate == input.showFullReleaseDate &&
                                    cachedItem.showImdbRatings == input.showImdbRatings
                                ) {
                                    cachedItem.carouselItem.let { cached ->
                                        val stableItemKey = row.stableItemKey(item, occurrence)
                                        if (cached.key == stableItemKey) cached
                                        else cached.copy(key = stableItemKey)
                                    }
                                } else {
                                    val built = buildCatalogItem(
                                        item = item,
                                        row = row,
                                        useLandscapePosters = input.useLandscapePosters,
                                        occurrence = occurrence,
                                        strTypeMovie = strTypeMovie,
                                        strTypeSeries = strTypeSeries,
                                        showFullReleaseDate = input.showFullReleaseDate,
                                        previousCachedItem = cachedItem?.carouselItem
                                    ).copy(key = row.stableItemKey(item, occurrence))
                                    rowItemCache[cacheKey] = CachedCarouselItem(
                                        source = item,
                                        useLandscapePosters = input.useLandscapePosters,
                                        showFullReleaseDate = input.showFullReleaseDate,
                                        showImdbRatings = input.showImdbRatings,
                                        carouselItem = built
                                    )
                                    built
                                }
                            }.asStable()
                        )
                    }

                    cache.catalogRows[rowKey] = ModernCatalogRowBuildCacheEntry(
                        source = row,
                        useLandscapePosters = input.useLandscapePosters,
                        showCatalogTypeSuffix = input.showCatalogTypeSuffix,
                        showImdbRatings = input.showImdbRatings,
                        localeTag = currentLocaleTag,
                        mappedRow = mappedRow
                    )
                    // A catalog marked as a chart shows its first ten, each with its place (#815).
                    if (row.legacyKey() in input.chartRowKeys) {
                        add(mappedRow.asTopTen(localizedContext.getString(R.string.home_row_top_ten)))
                    } else {
                        add(mappedRow)
                    }
                }

                is HomeRow.CollectionRow -> {
                    if (catalogRowLimit != null && renderedCatalogRows >= catalogRowLimit) {
                        return@forEachIndexed
                    }
                    val collection = homeRow.collection
                    val rowKey = collectionRowKey(collection)
                    activeCollectionKeys += rowKey
                    val cached = cache.collectionRows[rowKey]
                    val canReuseMappedRow =
                        cached != null &&
                            cached.source == collection

                    val mappedRow = if (canReuseMappedRow) {
                        val cachedMappedRow = checkNotNull(cached).mappedRow
                        if (cachedMappedRow.globalRowIndex == index) {
                            cachedMappedRow
                        } else {
                            cachedMappedRow.copy(globalRowIndex = index)
                        }
                    } else {
                        val occurrenceCounts = mutableMapOf<String, Int>()
                        HomeRowModel(
                            key = rowKey,
                            title = collection.title,
                            globalRowIndex = index,
                            items = collection.folders.map { folder ->
                                val occurrence = occurrenceCounts.getOrDefault(folder.id, 0)
                                occurrenceCounts[folder.id] = occurrence + 1
                                buildCollectionFolderItem(
                                    collection = collection,
                                    folder = folder,
                                    occurrence = occurrence
                                )
                            }.asStable()
                        )
                    }

                    cache.collectionRows[rowKey] = ModernCollectionRowBuildCacheEntry(
                        source = collection,
                        mappedRow = mappedRow
                    )
                    add(mappedRow)
                }

                is HomeRow.PlaceholderCatalog -> {
                    if (catalogRowLimit != null && renderedCatalogRows >= catalogRowLimit) {
                        return@forEachIndexed
                    }
                    renderedCatalogRows++
                    val stableRowKey = homeRow.stableCatalogKey
                    val fakeItemCount = 8
                    val fakeItems = (0 until fakeItemCount).map { i ->
                        val fakeId = "__placeholder_${homeRow.catalogKey}_$i"
                        ModernCarouselItem(
                            key = "${stableRowKey}_$i",
                            title = "",
                            subtitle = null,
                            // Dummy URL triggers shimmer instead of MonochromePosterPlaceholder
                            imageUrl = PLACEHOLDER_IMAGE_URL,
                            heroPreview = HeroPreview(
                                title = "", logo = null, description = null,
                                contentTypeText = null, yearText = null, imdbText = null,
                                genres = com.fetch.tv.ui.util.StableList(emptyList()), poster = null, backdrop = null,
                                imageUrl = PLACEHOLDER_IMAGE_URL
                            ),
                            payload = ModernPayload.Catalog(
                                focusKey = "placeholder_${homeRow.catalogKey}_$i",
                                itemId = fakeId,
                                itemType = homeRow.apiType,
                                addonBaseUrl = homeRow.addonBaseUrl,
                                trailerTitle = "",
                                trailerReleaseInfo = null,
                                trailerApiType = homeRow.apiType
                            )
                        )
                    }.asStable()
                    val placeholderTitle = if (input.showCatalogTypeSuffix) {
                        homeRow.displayTitle
                    } else {
                        homeRow.catalogName.replaceFirstChar { it.uppercase() }
                    }
                    val placeholderRow = HomeRowModel(
                        key = stableRowKey,
                        title = placeholderTitle,
                        globalRowIndex = index,
                        catalogId = homeRow.catalogId,
                        addonId = homeRow.addonId,
                        apiType = homeRow.apiType,
                        items = fakeItems,
                        isLoading = true
                    )
                    add(placeholderRow)
                }
            }
        }

        cache.catalogRows.keys.retainAll(activeCatalogKeys)
        cache.catalogItemCache.keys.retainAll(activeCatalogKeys)
        cache.collectionRows.keys.retainAll(activeCollectionKeys)
    }

    val lookups = buildCarouselRowLookups(rows)
    return ModernHomePresentationState(
        rows = rows.asStable(),
        lookups = lookups,
        contentFilter = contentFilter,
        contentFilters = contentFilters.asStable()
    )
}

/**
 * The Spotlight row: a normal row of wide cards, so focus and the hero treat it like any other.
 * Its cards get keys of their own, so they never share a focus or expansion key with the same
 * title in the row it came from. Null with too few titles to feature.
 */
private fun buildSpotlightRow(
    sourceRows: List<CatalogRow>,
    input: ModernHomePresentationInput,
    title: String,
    strTypeMovie: String,
    strTypeSeries: String
): HomeRowModel? {
    val picks = pickSpotlight(
        rows = sourceRows,
        isWatched = { item -> input.watchedStatus[homeItemStatusKey(item.id, item.apiType)] == true },
        day = input.spotlightDay
    )
    if (picks.size < SPOTLIGHT_MIN_ITEMS) return null
    val items = picks.map { pick ->
        val built = buildCatalogItem(
            item = pick.item,
            row = pick.row,
            useLandscapePosters = true,
            occurrence = 0,
            strTypeMovie = strTypeMovie,
            strTypeSeries = strTypeSeries,
            showFullReleaseDate = input.showFullReleaseDate
        )
        val identity = "${pick.item.apiType}:${pick.item.id}"
        val payload = built.payload as ModernPayload.Catalog
        built.copy(
            key = "${MODERN_SPOTLIGHT_ROW_KEY}_$identity",
            payload = payload.copy(focusKey = "${MODERN_SPOTLIGHT_ROW_KEY}::$identity")
        )
    }
    return HomeRowModel(
        key = MODERN_SPOTLIGHT_ROW_KEY,
        title = title,
        globalRowIndex = -1,
        items = items.asStable()
    )
}

/** Fewer than this many titles is not much of a spotlight; the row is left out. */
private const val SPOTLIGHT_MIN_ITEMS = 3

private fun resolveVisibleHomeRows(input: ModernHomePresentationInput): List<HomeRow> {
    val rows = resolveConfiguredHomeRows(input)
    if (input.kidsHome) return rows.take(KIDS_HOME_MAX_ROWS)
    if (input.simpleHome) return rows
    val recommendationRows = input.becauseYouWatchedRows
        .filter { it.items.isNotEmpty() }
        .map(HomeRow::Catalog)
    if (recommendationRows.isEmpty()) return rows
    val pinnedCount = rows.indexOfFirst { row ->
        !(row is HomeRow.CollectionRow && row.collection.pinToTop)
    }.let { if (it < 0) rows.size else it }
    return rows.take(pinnedCount) + recommendationRows + rows.drop(pinnedCount)
}

private fun resolveConfiguredHomeRows(input: ModernHomePresentationInput): List<HomeRow> {
    if (input.homeRows.isNotEmpty()) {
        val latestCatalogByKey = input.catalogRows.associateBy(::catalogRowKey)
        return input.homeRows.mapNotNull { homeRow ->
            when (homeRow) {
                is HomeRow.Catalog -> {
                    val latest = latestCatalogByKey[catalogRowKey(homeRow.row)] ?: homeRow.row
                    latest.takeIf { it.items.isNotEmpty() }?.let(HomeRow::Catalog)
                }
                is HomeRow.CollectionRow -> {
                    homeRow.collection.takeIf(Collection::hasVisibleFolders)?.let(HomeRow::CollectionRow)
                }
                // An empty built-in row is left out here, so it never takes a kids Home's place.
                is HomeRow.BuiltIn -> homeRow.takeIf { input.hasBuiltInContent(it.kind) }
                is HomeRow.PlaceholderCatalog -> {
                    // Keep placeholder rows as-is — they'll be rendered as shimmer skeletons
                    homeRow
                }
            }
        }
    }

    return input.catalogRows
        .filter { it.items.isNotEmpty() }
        .map(HomeRow::Catalog)
}

private fun collectionRowKey(collection: Collection): String {
    return "collection_${collection.id}"
}

private fun Collection.hasVisibleFolders(): Boolean {
    return folders.isNotEmpty()
}

internal fun buildCarouselRowLookups(carouselRows: List<HomeRowModel>): CarouselRowLookups {
    val rowIndexByKey = LinkedHashMap<String, Int>(carouselRows.size)
    val rowByKey = LinkedHashMap<String, HomeRowModel>(carouselRows.size)
    val rowKeyByGlobalRowIndex = LinkedHashMap<Int, String>(carouselRows.size)
    val activeRowKeys = LinkedHashSet<String>(carouselRows.size)
    val itemIdentitiesByRow = LinkedHashMap<String, StableList<String>>(carouselRows.size)
    val activeCatalogItemIds = LinkedHashSet<String>()

    carouselRows.forEachIndexed { index, row ->
        rowIndexByKey[row.key] = index
        rowByKey[row.key] = row
        if (row.globalRowIndex >= 0) {
            rowKeyByGlobalRowIndex[row.globalRowIndex] = row.key
        }
        activeRowKeys += row.key

        val itemIdentities = ArrayList<String>(row.items.list.size)
        row.items.list.forEach { item ->
            when (val payload = item.payload) {
                is ModernPayload.Catalog -> {
                    itemIdentities += "${payload.itemType}:${payload.itemId}"
                    activeCatalogItemIds += payload.itemId
                }
                is ModernPayload.CollectionFolder -> {
                    itemIdentities += "folder:${payload.folderId}"
                }
                is ModernPayload.ContinueWatching -> {
                    itemIdentities += "cw:${payload.item.hashCode()}"
                }
                is ModernPayload.YouTubeVideo -> {
                    itemIdentities += "youtube:${payload.video.videoId}"
                }
                is ModernPayload.LiveProgram -> {
                    itemIdentities += "live:${payload.item.key}"
                }
                is ModernPayload.LiveLeague -> {
                    itemIdentities += payload.focusKey
                }
            }
        }
        itemIdentitiesByRow[row.key] = itemIdentities.asStable()
    }

    return CarouselRowLookups(
        rowIndexByKey = rowIndexByKey.asStable(),
        rowByKey = rowByKey.asStable(),
        rowKeyByGlobalRowIndex = rowKeyByGlobalRowIndex.asStable(),
        activeRowKeys = activeRowKeys.asStable(),
        itemIdentitiesByRow = itemIdentitiesByRow.asStable(),
        activeCatalogItemIds = activeCatalogItemIds.asStable()
    )
}

/**
 * Whether the built-in row [kind] (#815) has titles to show. The one rule for it: the
 * presentation leaves an empty one out, and Home's content checks (the load error, the empty
 * state) count a built-in row only when this holds.
 */
internal fun hasBuiltInContent(
    kind: com.fetch.tv.domain.model.HomeBuiltInRow,
    watchlistEntries: List<com.fetch.tv.domain.model.LibraryEntry>,
    newEpisodeItems: List<ContinueWatchingItem.NextUp>,
    liveNowItems: List<com.fetch.tv.core.livetv.LiveSportsProgram> = emptyList()
): Boolean = when (kind) {
    com.fetch.tv.domain.model.HomeBuiltInRow.LIVE_NOW -> liveNowItems.isNotEmpty()
    com.fetch.tv.domain.model.HomeBuiltInRow.WATCHLIST -> watchlistEntries.isNotEmpty()
    com.fetch.tv.domain.model.HomeBuiltInRow.NEW_EPISODES -> newEpisodeItems.isNotEmpty()
}

internal fun ModernHomePresentationInput.hasBuiltInContent(kind: com.fetch.tv.domain.model.HomeBuiltInRow): Boolean =
    hasBuiltInContent(kind, watchlistEntries, newEpisodeItems, liveNow.onNow + liveNow.upcoming)

/** The built-in rows with titles to show, for [HomeUiState.builtInRowsWithContent]. */
internal fun builtInRowsWithContent(
    watchlistEntries: List<com.fetch.tv.domain.model.LibraryEntry>,
    newEpisodeItems: List<ContinueWatchingItem.NextUp>,
    liveNowItems: List<com.fetch.tv.core.livetv.LiveSportsProgram> = emptyList()
): Set<com.fetch.tv.domain.model.HomeBuiltInRow> =
    com.fetch.tv.domain.model.HomeBuiltInRow.entries.filterTo(mutableSetOf()) {
        hasBuiltInContent(it, watchlistEntries, newEpisodeItems, liveNowItems)
    }

internal fun ModernHomePresentationInput.builtInRowsWithContent(): Set<com.fetch.tv.domain.model.HomeBuiltInRow> =
    builtInRowsWithContent(watchlistEntries, newEpisodeItems, liveNow.onNow + liveNow.upcoming)

/**
 * Whether [this] Home order holds a built-in row with titles ([withContent]): such a row is
 * drawn, so Home has content even with no catalog or collection (#815).
 */
internal fun List<HomeRow>.hasBuiltInRowContent(withContent: Set<com.fetch.tv.domain.model.HomeBuiltInRow>): Boolean =
    withContent.isNotEmpty() && any { it is HomeRow.BuiltIn && it.kind in withContent }

/** The catalog row as a Top 10: its first [TOP_TEN_SIZE] titles, no paging, ranked on screen. */
internal fun HomeRowModel.asTopTen(label: String): HomeRowModel = copy(
    items = topTen(items.list).asStable(),
    hasMore = false,
    ranked = true,
    subtitle = label
)

/** The Watchlist row (#815): catalog cards, so OK opens the detail page as anywhere else. */
private fun buildWatchlistRow(
    input: ModernHomePresentationInput,
    title: String,
    strTypeMovie: String,
    strTypeSeries: String
): HomeRowModel? {
    if (input.watchlistEntries.isEmpty()) return null
    val items = input.watchlistEntries.map { entry ->
        buildCatalogItem(
            item = entry.toMetaPreview(),
            row = builtInWatchlistRow(entry),
            useLandscapePosters = input.useLandscapePosters,
            occurrence = 0,
            strTypeMovie = strTypeMovie,
            strTypeSeries = strTypeSeries,
            showFullReleaseDate = input.showFullReleaseDate
        )
    }
    return HomeRowModel(
        key = MODERN_WATCHLIST_ROW_KEY,
        title = title,
        globalRowIndex = -1,
        items = items.asStable()
    )
}

/** The New episodes row (#815): Continue Watching cards whose badge names the day it aired. */
private fun buildNewEpisodesRow(
    input: ModernHomePresentationInput,
    context: Context,
    airsDateTemplate: String,
    upcomingLabel: String
): HomeRowModel? {
    if (input.newEpisodeItems.isEmpty()) return null
    val locale = context.resources.configuration.locales[0]
    val items = input.newEpisodeItems.map { item ->
        val built = buildContinueWatchingItem(
            item = item,
            useLandscapePosters = input.useLandscapePosters,
            detailImdbRatingsVisibility = input.detailImdbRatingsVisibility,
            airsDateTemplate = airsDateTemplate,
            upcomingLabel = upcomingLabel,
            context = context
        )
        val airDay = item.info.releaseTimestamp?.let { released ->
            when (val day = newEpisodeAirDay(released, input.nowMs)) {
                AirDay.Today -> context.getString(R.string.home_row_new_episodes_aired_today)
                AirDay.Yesterday -> context.getString(R.string.home_row_new_episodes_aired_yesterday)
                is AirDay.Weekday -> context.getString(
                    R.string.home_row_new_episodes_aired_on,
                    day.day.getDisplayName(java.time.format.TextStyle.FULL, locale)
                )
            }
        }
        built.copy(
            payload = ModernPayload.ContinueWatching(item, badgeText = airDay),
            heroPreview = if (airDay != null) built.heroPreview.copy(eyebrowText = airDay.uppercase(locale)) else built.heroPreview
        )
    }
    return HomeRowModel(
        key = MODERN_NEW_EPISODES_ROW_KEY,
        title = context.getString(R.string.home_row_new_episodes),
        globalRowIndex = -1,
        items = items.asStable()
    )
}

/**
 * The Live Now row: sports on now on the profile's Live TV channels, each card ending at its
 * slot's end, then the games coming up (#1679). With games of several leagues it starts with a chip
 * for each (#1678). A game whose slot ended since the games were found is left out here.
 */
private fun buildLiveNowRow(
    input: ModernHomePresentationInput,
    context: Context
): HomeRowModel? {
    val live = input.liveNow
    val onNow = live.onNow.filter { it.program.endMs > input.nowMs }
    val games = onNow + live.upcoming.filter { it.program.endMs > input.nowMs }
    if (games.isEmpty()) return null
    val timeFormat = android.text.format.DateFormat.getTimeFormat(context)
    val dayFormat = java.text.SimpleDateFormat("EEE", context.resources.configuration.locales[0])
    val liveTag = context.getString(R.string.home_row_live_now_tag)
    val cards = games.map { game ->
        val time = timeFormat.format(java.util.Date(game.program.startMs))
        buildLiveNowItem(
            item = game,
            endsText = context.getString(R.string.home_row_live_now_ends, timeFormat.format(java.util.Date(game.program.endMs))),
            liveTag = liveTag,
            startsText = when {
                game.program.startMs <= input.nowMs -> null
                android.text.format.DateUtils.isToday(game.program.startMs) -> context.getString(R.string.home_row_live_now_today, time)
                else -> "${dayFormat.format(java.util.Date(game.program.startMs))} $time"
            }
        )
    }
    val chips = if (live.leagues.isEmpty()) emptyList() else (listOf(null) + live.leagues).map { league ->
        buildLiveLeagueItem(
            league = league,
            label = league?.shortName ?: context.getString(R.string.home_row_live_now_all),
            selected = league == live.league,
            hero = cards.first().heroPreview
        )
    }
    return HomeRowModel(
        key = MODERN_LIVE_NOW_ROW_KEY,
        title = context.getString(if (onNow.isEmpty()) R.string.home_row_live_next else R.string.home_row_live_now),
        globalRowIndex = -1,
        items = (chips + cards).asStable()
    )
}

/** A stand-in catalog row so a watchlist title opens its detail page through its own addon. */
private fun builtInWatchlistRow(entry: com.fetch.tv.domain.model.LibraryEntry): CatalogRow = CatalogRow(
    addonId = MODERN_WATCHLIST_ROW_KEY,
    addonName = "",
    addonBaseUrl = entry.addonBaseUrl.orEmpty(),
    catalogId = "watchlist",
    catalogName = "",
    type = com.fetch.tv.domain.model.ContentType.fromString(entry.type),
    rawType = entry.type,
    items = emptyList()
)

/** A stand-in catalog row so a ready watchlist movie opens its detail page through its own addon. */
private fun readyWatchlistRow(entry: com.fetch.tv.domain.model.LibraryEntry): CatalogRow = CatalogRow(
    addonId = MODERN_READY_TONIGHT_ROW_KEY,
    addonName = "",
    addonBaseUrl = entry.addonBaseUrl.orEmpty(),
    catalogId = "watchlist",
    catalogName = "",
    type = com.fetch.tv.domain.model.ContentType.MOVIE,
    items = emptyList()
)

/**
 * A Simple profile's Home: Continue Watching and one row of favourites (the Watchlist), nothing
 * else. Whatever the profile's own row order says, no catalogs, collections, recommendations,
 * charts, YouTube, upcoming or New episodes rows; the favourites row shows whenever it has titles.
 */
internal fun ModernHomePresentationInput.forSimpleHome(): ModernHomePresentationInput = copy(
    homeRows = listOf(HomeRow.BuiltIn(com.fetch.tv.domain.model.HomeBuiltInRow.WATCHLIST)),
    catalogRows = emptyList(),
    becauseYouWatchedRows = emptyList(),
    upcomingItems = emptyList(),
    readyWatchlistMovies = emptyList(),
    newEpisodeItems = emptyList(),
    liveNow = LiveNowGames(),
    chartRowKeys = emptySet(),
    youTubeVideos = emptyList(),
    simpleHome = true,
    showImdbRatings = false,
    showCatalogTypeSuffix = false,
    contentFilter = HomeContentFilter.ALL
)
