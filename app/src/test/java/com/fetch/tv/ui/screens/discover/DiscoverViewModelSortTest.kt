package com.fetch.tv.ui.screens.discover

import android.content.Context
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import com.fetch.tv.ui.components.posteroptions.PosterOptionsController
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A Rating, Newest or Title sort orders a fixed batch of loaded titles once, and more titles only
 * ever arrive below it (#843): a page landing never moves what is already on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelSortTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a sort loads a full batch before it orders the grid`() = runTest(mainDispatcher) {
        val viewModel = newViewModel(PagedCatalog(pageSize = 50, pages = 10))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertEquals(DiscoverSort.CATALOG, viewModel.uiState.value.filters.sort)

        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(300, state.sortedTitleCount)
        assertEquals(300, state.results.size)
        val ratings = state.results.map { it.imdbRating ?: 0f }
        assertEquals(ratings.sortedDescending(), ratings)
        assertTrue(state.hasMore)
        assertFalse(state.loading || state.loadingMore)
    }

    @Test
    fun `load more appends a sorted batch below and leaves the first in place`() = runTest(mainDispatcher) {
        val viewModel = newViewModel(PagedCatalog(pageSize = 50, pages = 10))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()
        val firstBatch = viewModel.uiState.value.results.map { it.id }

        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(500, state.sortedTitleCount)
        assertEquals(firstBatch, state.results.take(firstBatch.size).map { it.id })
        val secondBatch = state.results.drop(firstBatch.size).map { it.imdbRating ?: 0f }
        assertEquals(200, secondBatch.size)
        assertEquals(secondBatch.sortedDescending(), secondBatch)
        assertFalse(state.hasMore)
    }

    @Test
    fun `back to catalog order shows everything loaded in catalog order`() = runTest(mainDispatcher) {
        val viewModel = newViewModel(PagedCatalog(pageSize = 50, pages = 10))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.TITLE))
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.CATALOG))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(0, state.sortedTitleCount)
        assertEquals((0 until state.results.size).map { "tt$it" }, state.results.map { it.id })
    }

    @Test
    fun `a round larger than a batch keeps the rest for the next batch`() = runTest(mainDispatcher) {
        // One page of 400 titles: more than a batch arrives at once.
        val viewModel = newViewModel(PagedCatalog(pageSize = 400, pages = 1))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()

        val first = viewModel.uiState.value
        assertEquals(300, first.sortedTitleCount)
        assertEquals(300, first.results.size)
        assertTrue("the last 100 titles wait for Load more", first.hasMore)

        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()

        val second = viewModel.uiState.value
        assertEquals(400, second.sortedTitleCount)
        assertEquals(first.results.map { it.id }, second.results.take(300).map { it.id })
        assertEquals(400, second.results.size)
        assertFalse(second.hasMore)
    }

    @Test
    fun `a watched change keeps partial sorted batches apart (#857)`() = runTest(mainDispatcher) {
        // Small pages close each sorted batch early, at the round limit, so both batches are partial.
        val watchedMovies = MutableStateFlow(emptySet<String>())
        val viewModel = newViewModel(PagedCatalog(pageSize = 10, pages = 100), watchedMovies)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()
        val firstBatchSize = viewModel.uiState.value.results.size
        assertTrue("the first batch should be partial, got $firstBatchSize", firstBatchSize in 1 until 300)
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()
        val before = viewModel.uiState.value
        assertTrue("a second batch should follow", before.results.size > firstBatchSize)

        // Watching a title from the first batch drops just that title; nothing from the second
        // batch moves up into the first, as one merged re-sort would do.
        val watched = before.results[firstBatchSize / 2].id
        watchedMovies.value = setOf(watched)
        advanceUntilIdle()
        val after = viewModel.uiState.value
        assertEquals(before.results.map { it.id } - watched, after.results.map { it.id })
        assertEquals(before.sortedTitleCount, after.sortedTitleCount)

        // Marking it unwatched puts it back where it was.
        watchedMovies.value = emptySet()
        advanceUntilIdle()
        assertEquals(before.results.map { it.id }, viewModel.uiState.value.results.map { it.id })
    }

    /** One browsable catalog: [pages] pages of [pageSize] titles, with ratings in no order. */
    private class PagedCatalog(private val pageSize: Int, private val pages: Int) : CatalogRepository {
        override fun getCatalog(
            addonBaseUrl: String,
            addonId: String,
            addonName: String,
            catalogId: String,
            catalogName: String,
            type: String,
            skip: Int,
            skipStep: Int,
            extraArgs: Map<String, String>,
            supportsSkip: Boolean,
            posterScreen: com.fetch.tv.core.poster.CustomPosterScreen,
            cachedFirst: Boolean
        ): Flow<NetworkResult<CatalogRow>> = flow {
            emit(NetworkResult.Loading)
            val total = pageSize * pages
            val items = (skip until minOf(skip + pageSize, total)).map { index ->
                MetaPreview(
                    id = "tt$index",
                    type = ContentType.MOVIE,
                    name = "Title $index",
                    poster = null,
                    posterShape = PosterShape.POSTER,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = "2020",
                    // Spread over 1.0..9.9 without following the catalog order.
                    imdbRating = 1f + (index * 37 % 90) / 10f,
                    genres = emptyList()
                )
            }
            emit(
                NetworkResult.Success(
                    CatalogRow(
                        addonId = "addon",
                        addonName = "Addon",
                        addonBaseUrl = "https://example.test",
                        catalogId = catalogId,
                        catalogName = catalogName,
                        type = ContentType.MOVIE,
                        items = items,
                        hasMore = skip + pageSize < total,
                        nextSkip = skip + pageSize,
                        supportsSkip = true
                    )
                )
            )
        }
    }

    private class SingleAddonRepository(private val addon: Addon) : AddonRepository {
        override fun getInstalledAddons(): Flow<List<Addon>> = flowOf(listOf(addon))
        override suspend fun fetchAddon(baseUrl: String): NetworkResult<Addon> = error("unused")
        override suspend fun addAddon(url: String) = error("unused")
        override suspend fun removeAddon(url: String) = error("unused")
        override suspend fun setAddonOrder(urls: List<String>) = error("unused")
        override suspend fun setAddonEnabled(url: String, enabled: Boolean) = error("unused")
    }

    private fun newViewModel(
        repository: CatalogRepository,
        watchedMovies: Flow<Set<String>> = flowOf(emptySet())
    ): DiscoverViewModel {
        val addon = Addon(
            id = "addon",
            name = "Addon",
            version = "1",
            description = null,
            logo = null,
            baseUrl = "https://example.test",
            catalogs = listOf(CatalogDescriptor(type = ContentType.MOVIE, id = "top", name = "Top")),
            types = listOf(ContentType.MOVIE),
            resources = emptyList()
        )

        val layoutPreferences = mockk<LayoutPreferenceDataStore>()
        every { layoutPreferences.posterCardWidthDp } returns flowOf(126)
        every { layoutPreferences.posterLabelsEnabled } returns flowOf(true)
        every { layoutPreferences.posterCardCornerRadiusDp } returns flowOf(12)
        every { layoutPreferences.hideUnreleasedContent } returns flowOf(false)

        val watchProgress = mockk<WatchProgressRepository>()
        every { watchProgress.observeWatchedMovieIds() } returns watchedMovies

        val watchedSeries = mockk<WatchedSeriesStateHolder>()
        every { watchedSeries.fullyWatchedSeriesIds } returns MutableStateFlow(emptySet())

        return DiscoverViewModel(
            addonRepository = SingleAddonRepository(addon),
            catalogRepository = repository,
            serverCatalog = mockk { every { searchAddons } returns flowOf(emptyList()) },
            metaRepository = mockk(relaxed = true),
            discoverSelectionDataStore = mockk(relaxed = true),
            layoutPreferenceDataStore = layoutPreferences,
            watchProgressRepository = watchProgress,
            watchedSeriesStateHolder = watchedSeries,
            posterOptions = mockk<PosterOptionsController>(relaxed = true),
            parentalControls = com.fetch.tv.unrestrictedParentalControls(),
            libraryRepository = mockk { every { libraryItems } returns flowOf(emptyList()) },
            titleVisibility = com.fetch.tv.unfilteredTitleVisibility(),
            context = mockk<Context>(relaxed = true)
        )
    }
}
