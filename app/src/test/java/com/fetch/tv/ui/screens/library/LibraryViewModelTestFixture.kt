package com.fetch.tv.ui.screens.library

import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.tracking.TrackingLibraryProvider
import com.fetch.tv.core.tracking.TrackingLibrarySorter
import com.fetch.tv.core.tracking.TrackingLibraryProviderRegistry
import com.fetch.tv.core.tracking.TrackingListManagementCapabilities
import com.fetch.tv.core.tracking.TrackingListManager
import com.fetch.tv.core.tracking.TrackingProviderId
import com.fetch.tv.data.local.BestMatchCacheDataStore
import com.fetch.tv.data.local.CachedBestMatch
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.LibraryViewPreferences
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.LibraryListPrivacy
import com.fetch.tv.domain.model.LibraryListTab
import com.fetch.tv.domain.model.LibrarySourceMode
import com.fetch.tv.domain.repository.LibraryRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

// [scope] defaults to the Lists tab: the fixture's provider list is a personal list.
internal class LibraryViewModelTestFixture(
    sorter: TrackingLibrarySorter? = null,
    scope: LibraryListScope = LibraryListScope.LISTS,
    /** The Layout setting for the hero band (#852); off so layout tests measure the grid alone. */
    heroEnabled: Boolean = false,
    /** The Show, Genre and Year filters the profile last used (#851). */
    storedFilters: com.fetch.tv.data.local.StoredLibraryFilters = com.fetch.tv.data.local.StoredLibraryFilters(),
    /** When set, the stored-filters read waits on it (a slow disk). */
    filtersRead: kotlinx.coroutines.CompletableDeferred<Unit>? = null
) {
    /** The filters last written to the profile's view preferences. */
    var savedFilters: com.fetch.tv.data.local.StoredLibraryFilters? = null
    /** The profile's stored filters as the fake store holds them, field writes merged in. */
    var storedState: com.fetch.tv.data.local.StoredLibraryFilters = storedFilters
    /** What the History and In progress tabs read. */
    val watched = MutableStateFlow(emptyList<com.fetch.tv.domain.model.WatchedItem>())
    val inProgress = MutableStateFlow(emptyList<com.fetch.tv.domain.model.WatchProgress>())
    val profile = MutableStateFlow(1)
    val source = MutableStateFlow(LibrarySourceMode.MDBLIST)
    val authenticated = MutableStateFlow(true)
    val tab = LibraryListTab("mdblist:list:7", "Favourites", LibraryListTab.Type.PERSONAL,
        description = "Existing provider description", privacy = LibraryListPrivacy.PRIVATE)
    val tabs = MutableStateFlow(listOf(tab))
    val items = MutableStateFlow(emptyList<LibraryEntry>())
    /** The profile the lists in [items] are for; null follows the active one. */
    var itemsProfile: Int? = null
    private val snapshots = items.map { com.fetch.tv.domain.model.LibrarySnapshot(itemsProfile ?: profile.value, it) }
    val persistedSort = MutableStateFlow<String?>(null)
    val bestMatches = MutableStateFlow<Map<String, CachedBestMatch>>(emptyMap())
    val repository = mockk<LibraryRepository>(relaxed = true) {
        every { sourceMode } returns source
        every { isSyncing } returns flowOf(false)
        every { libraryItems } returns items
        every { librarySnapshots } returns snapshots
        every { listTabs } returns tabs
    }
    private val manager = mockk<TrackingListManager> {
        every { capabilities } returns TrackingListManagementCapabilities(listOf(LibraryListPrivacy.PRIVATE, LibraryListPrivacy.PUBLIC))
    }
    val provider = mockk<TrackingLibraryProvider> {
        every { providerId } returns TrackingProviderId.MDBLIST
        every { isAuthenticated } returns authenticated
        every { listManager } returns manager
        every { listSorter } returns sorter
    }
    val viewModel = LibraryViewModel(
        libraryRepository = repository,
        metaRepository = mockk(relaxed = true) {
            every { getMetaFromAllAddons(any(), any(), any()) } returns flowOf(com.fetch.tv.core.network.NetworkResult.Error("offline"))
        },
        layoutPreferenceDataStore = mockk<LayoutPreferenceDataStore> {
            every { posterCardWidthDp } returns flowOf(126)
            every { posterCardCornerRadiusDp } returns flowOf(12)
            every { customPosterUrlPattern } returns flowOf("")
            every { customPosterEnabledScreens } returns flowOf(com.fetch.tv.core.poster.CustomPosterScreen.ALL)
            every { browseHeroEnabled } returns flowOf(heroEnabled)
        },
        libraryViewPreferences = mockk<LibraryViewPreferences>(relaxed = true) {
            every { sortOption } returns persistedSort
            coEvery { setSortOption(any()) } coAnswers { persistedSort.value = firstArg() }
            every { lastSelectedList } returns flowOf(null)
            every { lastSelectedType } returns flowOf(null)
            coEvery { getFilters(any()) } coAnswers {
                val snapshot = storedState
                filtersRead?.await()
                snapshot
            }
            coEvery { setFilters(any(), any()) } coAnswers {
                val written: com.fetch.tv.data.local.StoredLibraryFilters = firstArg()
                val fields: Set<com.fetch.tv.data.local.StoredLibraryFilterField> = secondArg()
                savedFilters = written
                storedState = storedState.copy(
                    watchedFilter = if (com.fetch.tv.data.local.StoredLibraryFilterField.SHOW in fields) written.watchedFilter else storedState.watchedFilter,
                    genre = if (com.fetch.tv.data.local.StoredLibraryFilterField.GENRE in fields) written.genre else storedState.genre,
                    year = if (com.fetch.tv.data.local.StoredLibraryFilterField.YEAR in fields) written.year else storedState.year
                )
            }
        },
        trackingProviderRegistry = TrackingLibraryProviderRegistry(setOf(provider)),
        watchProgressRepository = mockk<WatchProgressRepository> {
            every { observeWatchedMovieIds() } returns flowOf(emptySet())
            every { watchedItems } returns watched
            every { continueWatching } returns inProgress
            every { getAllEpisodeProgress(any()) } returns flowOf(emptyMap())
        },
        watchedSeriesStateHolder = mockk<WatchedSeriesStateHolder> { every { fullyWatchedSeriesIds } returns MutableStateFlow(emptySet()) },
        profileManager = mockk<ProfileManager> { every { activeProfileId } returns profile },
        parentalControls = com.fetch.tv.unrestrictedParentalControls(),
        posterOptions = mockk(relaxed = true) {
            every { state } returns MutableStateFlow(com.fetch.tv.ui.components.posteroptions.PosterOptionsState())
        },
        bestMatchCacheDataStore = mockk<BestMatchCacheDataStore> { every { entries } returns bestMatches },
        bulkActions = mockk(relaxed = true),
        nextUpCache = mockk(relaxed = true) {
            every { snapshotVersion } returns MutableStateFlow(0)
            every { cacheCleared } returns MutableStateFlow(0)
        },
        context = mockk(relaxed = true)
    )

    init {
        viewModel.onSelectListScope(scope)
    }
}
