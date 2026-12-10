package com.fetch.tv.ui.screens.discover

import android.content.Context
import com.fetch.tv.MainDispatcherRule
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.data.local.DiscoverSelectionDataStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.local.StoredDiscoverFilters
import com.fetch.tv.data.local.WatchedSeriesStateHolder
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogExtra
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import com.fetch.tv.domain.repository.WatchProgressRepository
import com.fetch.tv.ui.components.posteroptions.PosterOptionsController
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** One catalog's answer for a skip. */
private typealias PageFn = (catalogId: String, skip: Int) -> NetworkResult<CatalogRow>

/**
 * Discover's own view model (#861) over addon catalogs: the first load and the type it opens on,
 * genre and type changes, paging rounds and their caps, failing and misbehaving catalogs, and Hide
 * watched, which runs on the titles already loaded. TMDB browsing is at the end.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoverViewModelTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    // First load and type resolution

    @Test
    fun `the first load opens on the type this profile last browsed`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(
            catalogs,
            listOf(catalog("films", ContentType.MOVIE), catalog("shows", ContentType.SERIES)),
            storedType = "series"
        )
        assertFalse(viewModel.uiState.value.initialized)

        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.initialized)
        assertFalse(state.loading)
        assertEquals("series", state.selectedType)
        assertEquals(2, state.catalogs.size)
        assertEquals(1, state.sourceCount)
        assertEquals(0, catalogs.requests("films"))
        assertTrue(state.results.isNotEmpty())
        assertTrue(state.results.all { it.id.startsWith("shows-") })
        // Each title keeps the addon it came from, since one grid mixes several.
        assertTrue(state.results.all { it.sourceAddonBaseUrl == BASE_URL })
    }

    @Test
    fun `with no stored type the first load opens on movies, else the first type offered`() = runTest(mainDispatcher.dispatcher) {
        val both = newViewModel(FakeCatalogs(), listOf(catalog("shows", ContentType.SERIES), catalog("films", ContentType.MOVIE)))
        both.ensureLoaded()
        advanceUntilIdle()
        assertEquals("movie", both.uiState.value.selectedType)

        val seriesOnly = newViewModel(FakeCatalogs(), listOf(catalog("shows", ContentType.SERIES)))
        seriesOnly.ensureLoaded()
        advanceUntilIdle()
        assertEquals("series", seriesOnly.uiState.value.selectedType)
    }

    @Test
    fun `entering again with fresh results does not fetch again`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        val requests = catalogs.requests("films")

        viewModel.ensureLoaded()
        advanceUntilIdle()

        assertEquals(requests, catalogs.requests("films"))
    }

    // Genre and type changes

    @Test
    fun `a genre asks only the catalogs that list it, with the catalog's own spelling`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(
            catalogs,
            listOf(catalog("films", genres = listOf("Drama", "Comedy")), catalog("other"))
        )
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.sourceCount)
        val otherRequests = catalogs.requests("other")

        viewModel.onEvent(DiscoverEvent.SelectGenre("drama"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("drama", state.selectedGenre)
        assertEquals(1, state.sourceCount)
        assertEquals(otherRequests, catalogs.requests("other"))
        assertEquals("Drama", catalogs.log.last { it.catalogId == "films" }.extraArgs["genre"])
        assertEquals(0, catalogs.log.last { it.catalogId == "films" }.skip)
        assertTrue(state.results.all { it.id.startsWith("films-") })

        // All genres again: both catalogs, from their first page.
        viewModel.onEvent(DiscoverEvent.SelectGenre(null))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.selectedGenre)
        assertEquals(2, viewModel.uiState.value.sourceCount)
        assertNull(catalogs.log.last { it.catalogId == "films" }.extraArgs["genre"])
    }

    @Test
    fun `a type change loads that type with the genre and filters last used for it`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val store = selectionStore(
            storedType = null,
            filtersByType = mapOf("series" to StoredDiscoverFilters(hideWatched = false, genre = "Drama"))
        )
        val viewModel = newViewModel(
            catalogs,
            listOf(
                catalog("films", ContentType.MOVIE, genres = listOf("Drama", "Western")),
                catalog("shows", ContentType.SERIES, genres = listOf("Drama"))
            ),
            selectionStore = store
        )
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertEquals("movie", viewModel.uiState.value.selectedType)
        assertEquals(0, catalogs.requests("shows"))

        viewModel.onEvent(DiscoverEvent.SelectType("series"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("series", state.selectedType)
        assertEquals("Drama", state.selectedGenre)
        assertFalse(state.filters.hideWatched)
        assertTrue(state.results.isNotEmpty())
        assertTrue(state.results.all { it.id.startsWith("shows-") })
        assertEquals("Drama", catalogs.log.last().extraArgs["genre"])
        coVerify { store.setSelectedType("series") }
    }

    @Test
    fun `a type change drops a stored genre its catalogs no longer offer`() = runTest(mainDispatcher.dispatcher) {
        val store = selectionStore(
            storedType = null,
            filtersByType = mapOf("series" to StoredDiscoverFilters(genre = "Western"))
        )
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(
            catalogs,
            listOf(
                catalog("films", ContentType.MOVIE, genres = listOf("Western")),
                catalog("shows", ContentType.SERIES, genres = listOf("Drama"))
            ),
            selectionStore = store
        )
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectGenre("Western"))
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectType("series"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.selectedGenre)
        assertEquals(1, state.sourceCount)
        assertNull(catalogs.log.last().extraArgs["genre"])
        assertTrue(state.results.all { it.id.startsWith("shows-") })
    }

    @Test
    fun `selecting the type already on screen does nothing`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        val requests = catalogs.requests("films")

        viewModel.onEvent(DiscoverEvent.SelectType("movie"))
        advanceUntilIdle()

        assertEquals(requests, catalogs.requests("films"))
    }

    // Paging rounds and the fill cap

    @Test
    fun `a short grid fills itself for a few rounds, then waits for the user`() = runTest(mainDispatcher.dispatcher) {
        // Five titles a page: the grid stays under the fill target, so only the cap stops it.
        val catalogs = FakeCatalogs().apply { pages["films"] = paged(pageSize = 5, pages = 100) }
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        var state = viewModel.uiState.value
        assertEquals(DISCOVER_MAX_FILL_ROUNDS + 1, catalogs.requests("films"))
        assertEquals((DISCOVER_MAX_FILL_ROUNDS + 1) * 5, state.results.size)
        assertEquals(listOf(0, 5, 10, 15), catalogs.log.map { it.skip })
        assertTrue(state.hasMore)
        assertFalse(state.loading || state.loadingMore)
        assertFalse(state.pagingPaused)

        // Scroll paging asks for more: rounds run until the grid reaches the fill target.
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(DISCOVER_MIN_RESULTS, state.results.size)
        assertEquals(DISCOVER_MIN_RESULTS / 5, catalogs.requests("films"))
        assertEquals(state.results.map { it.id }.distinct(), state.results.map { it.id })
    }

    @Test
    fun `pages from several catalogs interleave in catalog order`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply {
            pages["a"] = paged(pageSize = 20, pages = 1)
            pages["b"] = paged(pageSize = 20, pages = 1)
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("a"), catalog("b")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("a-0", "b-0", "a-1", "b-1"), state.results.take(4).map { it.id })
        assertEquals(40, state.results.size)
        assertFalse(state.hasMore)
    }

    @Test
    fun `a full grid stops after the first round`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply { pages["films"] = paged(pageSize = 50, pages = 10) }
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        assertEquals(1, catalogs.requests("films"))
        assertEquals(50, viewModel.uiState.value.results.size)
        assertTrue(viewModel.uiState.value.hasMore)
    }

    // The unproductive-round pause and Load more

    @Test
    fun `rounds that add nothing the filters keep pause paging until Load more`() = runTest(mainDispatcher.dispatcher) {
        // Ten titles nobody has seen, then only watched ones on every later page: Hide watched,
        // on by default, keeps nothing from them.
        val catalogs = FakeCatalogs().apply { pages["films"] = paged(pageSize = 10, pages = 100) }
        val watched = (10 until 1000).mapTo(HashSet()) { "films-$it" }
        val viewModel = newViewModel(catalogs, listOf(catalog("films")), watchedMovies = flowOf(watched))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        var state = viewModel.uiState.value
        assertEquals(10, state.results.size)
        assertEquals(1 + DISCOVER_MAX_UNPRODUCTIVE_ROUNDS, catalogs.requests("films"))
        assertTrue("paging pauses after rounds that add nothing", state.pagingPaused)
        assertTrue(state.hasMore)
        assertFalse(state.loading || state.loadingMore)

        // Load more resumes it for another run of rounds, then it pauses again.
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(1 + 2 * DISCOVER_MAX_UNPRODUCTIVE_ROUNDS, catalogs.requests("films"))
        assertTrue(state.pagingPaused)
        assertEquals(10, state.results.size)
    }

    @Test
    fun `Load more does nothing once every catalog is done`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply { pages["films"] = paged(pageSize = 40, pages = 1) }
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.hasMore)

        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()

        assertEquals(1, catalogs.requests("films"))
    }

    // A catalog that ignores skip

    @Test
    fun `a catalog that ignores skip is left out once a page brings nothing new`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply {
            pages["stuck"] = ignoresSkip(pageSize = 5)
            pages["films"] = paged(pageSize = 5, pages = 100)
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("stuck"), catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("asked once more to see the repeat, then never again", 2, catalogs.requests("stuck"))
        assertTrue(catalogs.requests("films") > 2)
        assertEquals(state.results.map { it.id }.distinct(), state.results.map { it.id })
        assertEquals(5, state.results.count { it.id.startsWith("stuck-") })
        assertTrue(state.hasMore)
    }

    // A failing catalog is dropped after two failures

    @Test
    fun `a catalog that keeps failing is dropped after two failures`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply {
            pages["broken"] = failing()
            pages["films"] = paged(pageSize = 5, pages = 100)
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("broken"), catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DISCOVER_MAX_SOURCE_FAILURES, catalogs.requests("broken"))
        assertTrue(catalogs.requests("films") > DISCOVER_MAX_SOURCE_FAILURES)
        // The other catalog answered, so there is a grid and no error.
        assertNull(state.error)
        assertTrue(state.results.isNotEmpty())
        assertFalse(state.pagingPaused)
        assertEquals(2, state.sourceCount)
    }

    @Test
    fun `one failed page is tried again on the next round`() = runTest(mainDispatcher.dispatcher) {
        var failures = 0
        val good = paged(pageSize = 5, pages = 100)
        val catalogs = FakeCatalogs().apply {
            pages["flaky"] = { id, skip -> if (skip == 0 && failures++ == 0) NetworkResult.Error("timeout") else good(id, skip) }
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("flaky")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        // The first page failed everywhere: an error with Retry, paging paused.
        var state = viewModel.uiState.value
        assertEquals("timeout", state.error)
        assertTrue(state.pagingPaused)

        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertNull(state.error)
        assertTrue(state.results.isNotEmpty())
    }

    // All catalogs failing

    @Test
    fun `every catalog failing shows an error, and Retry loads once they answer`() = runTest(mainDispatcher.dispatcher) {
        var offline = true
        val good = paged(pageSize = 40, pages = 1)
        val catalogs = FakeCatalogs()
        listOf("a", "b").forEach { id ->
            catalogs.pages[id] = { catalogId, skip -> if (offline) NetworkResult.Error("offline") else good(catalogId, skip) }
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("a"), catalog("b")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        var state = viewModel.uiState.value
        assertEquals("offline", state.error)
        assertTrue(state.results.isEmpty())
        assertFalse(state.loading || state.loadingMore)
        // The first page failing everywhere does not page on by itself.
        assertEquals(1, catalogs.requests("a"))
        assertEquals(1, catalogs.requests("b"))

        offline = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()

        state = viewModel.uiState.value
        assertNull(state.error)
        assertEquals(80, state.results.size)
        assertFalse(state.pagingPaused)
    }

    @Test
    fun `no addons at all is an empty Discover, not an error`() = runTest(mainDispatcher.dispatcher) {
        val viewModel = newViewModel(FakeCatalogs(), emptyList())
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.initialized)
        assertNull(state.error)
        assertTrue(state.catalogs.isEmpty())
        assertEquals(0, state.sourceCount)
        assertFalse(state.hasMore)
        assertFalse(state.loading)
    }

    // Filters applied without a new request

    @Test
    fun `hide watched is on by default and runs on the loaded titles without a request`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply { pages["films"] = paged(pageSize = 50, pages = 10) }
        val watched = MutableStateFlow(setOf("films-1"))
        val viewModel = newViewModel(catalogs, listOf(catalog("films")), watchedMovies = watched)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        var state = viewModel.uiState.value
        assertEquals(1, catalogs.requests("films"))
        assertEquals(DISCOVER_DEFAULT_FILTERS, state.filters)
        assertTrue(state.filters.hideWatched)
        assertEquals(49, state.results.size)
        assertTrue(state.results.none { it.id == "films-1" })

        // Turned off, the watched title comes back; on again, it goes. No request either way.
        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        advanceUntilIdle()
        assertEquals(50, viewModel.uiState.value.results.size)
        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        advanceUntilIdle()
        assertEquals(49, viewModel.uiState.value.results.size)

        // A title watched now leaves the grid at once.
        watched.value = setOf("films-1", "films-2")
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(48, state.results.size)
        assertEquals("every change ran on the titles already loaded", 1, catalogs.requests("films"))
    }

    @Test
    fun `addon catalogs take no year, rating or sort, so those are not applied (#843)`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs().apply {
            pages["films"] = paged(pageSize = 50, pages = 10, rating = { index -> if (index % 5 == 0) 5f else 8f })
        }
        val viewModel = newViewModel(catalogs, listOf(catalog("films")))
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectMinRating(7))
        viewModel.onEvent(DiscoverEvent.SelectYearRange(DiscoverYearRange(1990, 1999)))
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(DISCOVER_DEFAULT_FILTERS, state.filters)
        assertEquals(50, state.results.size)
        assertEquals(1, catalogs.requests("films"))
    }

    @Test
    fun `Clear filters drops the genre and Hide watched, while Reset goes back to the defaults`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val watched = flowOf(setOf("films-0"))
        val viewModel = newViewModel(catalogs, listOf(catalog("films", genres = listOf("Drama"))), watchedMovies = watched)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectGenre("Drama"))
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.ClearFilters)
        advanceUntilIdle()
        var state = viewModel.uiState.value
        assertNull(state.selectedGenre)
        assertEquals(DiscoverFilters(), state.filters)
        assertTrue(state.results.any { it.id == "films-0" })
        assertTrue(state.filters.anySet)

        viewModel.onEvent(DiscoverEvent.ResetFilters)
        advanceUntilIdle()
        state = viewModel.uiState.value
        assertEquals(DISCOVER_DEFAULT_FILTERS, state.filters)
        assertFalse(state.filters.anySet)
        assertTrue(state.results.none { it.id == "films-0" })
    }

    @Test
    fun `filters are remembered for the type on screen`() = runTest(mainDispatcher.dispatcher) {
        val store = selectionStore(storedType = null)
        val viewModel = newViewModel(FakeCatalogs(), listOf(catalog("films")), selectionStore = store)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        advanceUntilIdle()

        coVerify { store.setFilters(StoredDiscoverFilters(hideWatched = false), "movie") }
    }

    @Test
    fun `stored filters and genre come back on the first load`() = runTest(mainDispatcher.dispatcher) {
        val store = selectionStore(
            storedType = "movie",
            // A rating stored while TMDB was on: the addons' catalogs can't apply it.
            storedFilters = StoredDiscoverFilters(minRating = 7, genre = "Drama", hideWatched = false)
        )
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(catalogs, listOf(catalog("films", genres = listOf("Drama"))), selectionStore = store)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("Drama", state.selectedGenre)
        assertEquals(DiscoverFilters(hideWatched = false), state.filters)
        assertEquals("Drama", catalogs.log.first().extraArgs["genre"])
        assertNotNull(state.results.firstOrNull())
    }

    @Test
    fun `hide watched never stored is on`() = runTest(mainDispatcher.dispatcher) {
        val store = selectionStore(storedType = "movie", storedFilters = StoredDiscoverFilters(genre = null, hideWatched = null))
        val viewModel = newViewModel(FakeCatalogs(), listOf(catalog("films")), selectionStore = store)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.filters.hideWatched)
    }

    // Catalog observation and rebuilds (review fixes)

    @Test
    fun `Retry after a failed addon read follows addon changes again, with one observer`() = runTest(mainDispatcher.dispatcher) {
        var fail = true
        var collectors = 0
        val installed = MutableStateFlow(addonsOf(catalog("films")))
        val addons = flow {
            if (fail) throw IllegalStateException("database closed")
            collectors++
            try {
                emitAll(installed)
            } finally {
                collectors--
            }
        }
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(catalogs, emptyList(), addons = addons)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error)
        assertFalse(viewModel.uiState.value.loading)

        fail = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.error)
        assertEquals(1, viewModel.uiState.value.catalogs.size)
        assertEquals(1, collectors)

        // The observer is back: a later addon change is rebuilt.
        installed.value = addonsOf(catalog("films"), catalog("more"))
        advanceUntilIdle()
        assertEquals(listOf("films", "more"), viewModel.uiState.value.catalogs.map { it.catalogId })
        assertTrue(catalogs.requests("more") > 0)

        // Retry with catalogs on screen doesn't start a second observer.
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertEquals(1, collectors)
    }

    @Test
    fun `an addon list that arrives during the first load is the one applied`() = runTest(mainDispatcher.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = selectionStore(storedType = null)
        coEvery { store.getSelectedType() } coAnswers {
            gate.await()
            null
        }
        val installed = MutableStateFlow(addonsOf(catalog("films")))
        val catalogs = FakeCatalogs()
        val viewModel = newViewModel(catalogs, emptyList(), selectionStore = store, addons = installed)
        viewModel.ensureLoaded()
        runCurrent()

        // Still reading the stored selection when the list changes.
        installed.value = addonsOf(catalog("films"), catalog("more"))
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(listOf("films", "more"), state.catalogs.map { it.catalogId })
        assertEquals(2, state.sourceCount)
        assertTrue(catalogs.requests("more") > 0)
        assertFalse(state.loading)
    }

    @Test
    fun `a stored type that can't be read opens on movies instead of loading forever`() = runTest(mainDispatcher.dispatcher) {
        val store = selectionStore(storedType = null)
        coEvery { store.getSelectedType() } throws java.io.IOException("disk")
        val viewModel = newViewModel(
            FakeCatalogs(),
            listOf(catalog("shows", ContentType.SERIES), catalog("films", ContentType.MOVIE)),
            selectionStore = store
        )
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.initialized)
        assertFalse(state.loading)
        assertEquals("movie", state.selectedType)
        assertTrue(state.results.isNotEmpty())
    }

    @Test
    fun `a rebuild keeps live filters for the same type and uses the new type's saved ones after a type change`() =
        runTest(mainDispatcher.dispatcher) {
            val store = selectionStore(
                storedType = null,
                filtersByType = mapOf("series" to StoredDiscoverFilters(hideWatched = false, genre = "Drama"))
            )
            val films = catalog("films", ContentType.MOVIE)
            val shows = catalog("shows", ContentType.SERIES, genres = listOf("Drama"))
            val installed = MutableStateFlow(addonsOf(films, shows))
            val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = store, addons = installed)
            viewModel.ensureLoaded()
            advanceUntilIdle()
            viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
            advanceUntilIdle()

            // Same type: the filters on screen stay.
            installed.value = addonsOf(films, catalog("more"), shows)
            advanceUntilIdle()
            assertEquals("movie", viewModel.uiState.value.selectedType)
            assertEquals(DiscoverFilters(hideWatched = false), viewModel.uiState.value.filters)

            // The last movie catalogs removed: Series opens with what was saved for Series.
            installed.value = addonsOf(shows)
            advanceUntilIdle()
            val state = viewModel.uiState.value
            assertEquals("series", state.selectedType)
            assertEquals(DiscoverFilters(hideWatched = false), state.filters)
            assertEquals("Drama", state.selectedGenre)
        }

    @Test
    fun `a filter set while a type's saved filters are read is not overwritten`() = runTest(mainDispatcher.dispatcher) {
        val gate = CompletableDeferred<Unit>()
        val store = selectionStore(storedType = null)
        coEvery { store.getFilters("series") } coAnswers {
            gate.await()
            StoredDiscoverFilters(hideWatched = true, genre = "Drama")
        }
        val viewModel = newViewModel(
            FakeCatalogs(),
            listOf(catalog("films", ContentType.MOVIE), catalog("shows", ContentType.SERIES, genres = listOf("Drama"))),
            selectionStore = store
        )
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectType("series"))
        runCurrent()
        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        gate.complete(Unit)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("series", state.selectedType)
        assertFalse(state.filters.hideWatched)
        assertNull("the stored genre doesn't land over the choice made meanwhile", state.selectedGenre)
        assertTrue(state.results.all { it.id.startsWith("shows-") })
    }

    @Test
    fun `the Trending shelf goes when the last catalogs go, and comes back with them`() = runTest(mainDispatcher.dispatcher) {
        val installed = MutableStateFlow(addonsOf(catalog("popular")))
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), addons = installed)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.trending)

        installed.value = emptyList()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.catalogs.isEmpty())
        assertNull(viewModel.uiState.value.trending)

        installed.value = addonsOf(catalog("popular"))
        advanceUntilIdle()
        assertNotNull("its keys were cleared, so it loads again", viewModel.uiState.value.trending)
    }

    @Test
    fun `a failed rebuild after a required argument changes does not page with the old one`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val installed = MutableStateFlow(addonsOf(requiring("films", "region", "us")))
        val viewModel = newViewModel(catalogs, emptyList(), addons = installed)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.results.isNotEmpty())
        val before = catalogs.log.size

        // Same catalog, now browsed for another region; the refetch fails everywhere.
        catalogs.failAll = true
        installed.value = addonsOf(requiring("films", "region", "uk"))
        advanceUntilIdle()
        assertNotNull("the old grid's cursors are not put back", viewModel.uiState.value.error)

        catalogs.failAll = false
        viewModel.onEvent(DiscoverEvent.LoadNextResults)
        advanceUntilIdle()
        val after = catalogs.log.drop(before)
        assertTrue(after.isNotEmpty())
        assertTrue(after.all { it.extraArgs["region"] == "uk" })
        assertEquals(0, after.last().skip)
    }

    // TMDB browsing: movies and series come from TMDB while it is on

    @Test
    fun `with TMDB on, movies come from TMDB with its genres, not from the addon's catalog`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val tmdb = FakeTmdb()
        val viewModel = newViewModel(catalogs, listOf(catalog("films", genres = listOf("Westerns"))), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("movie", state.selectedType)
        assertEquals(0, catalogs.requests("films"))
        assertTrue(discoverFiltersAtSource(state.catalogs, "movie"))
        assertEquals(listOf("Action", "Drama"), discoverGenres(state.catalogs, "movie"))
        assertTrue(state.results.isNotEmpty())
        assertTrue(state.results.all { it.id.startsWith("tt") })
    }

    @Test
    fun `a year, rating or sort change asks TMDB again from its first page`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb()
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        val before = tmdb.calls.size

        viewModel.onEvent(DiscoverEvent.SelectYearRange(DiscoverYearRange(1990, 1999)))
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectMinRating(7))
        advanceUntilIdle()

        val asked = tmdb.calls.drop(before)
        val firstPages = asked.filter { it.skip == 0 }
        assertEquals(3, firstPages.size)
        assertEquals(DiscoverYearRange(1990, 1999), firstPages[0].filters.yearRange)
        assertEquals(DiscoverSort.RATING, firstPages[1].filters.sort)
        assertEquals(DiscoverFilters(DiscoverYearRange(1990, 1999), 7, DiscoverSort.RATING, hideWatched = true), firstPages[2].filters)
        // What is on screen is TMDB's answer for the last query, in its order.
        val state = viewModel.uiState.value
        assertEquals(firstPages[2].filters, state.filters)
        assertEquals(tmdb.idsFor(firstPages[2]), state.results.take(DISCOVER_TMDB_PAGE_SIZE).map { it.id })
    }

    @Test
    fun `a TMDB genre is sent to TMDB`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb()
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectGenre("Drama"))
        advanceUntilIdle()

        assertEquals("Drama", tmdb.calls.last().genre)
        assertEquals("Drama", viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `Hide watched leaves out TMDB titles by their IMDb ids`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb()
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), watchedMovies = flowOf(setOf("tt0", "tt1")), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val ids = viewModel.uiState.value.results.map { it.id }
        assertFalse("tt0" in ids)
        assertFalse("tt1" in ids)

        viewModel.onEvent(DiscoverEvent.ToggleHideWatched)
        advanceUntilIdle()
        assertTrue("tt0" in viewModel.uiState.value.results.map { it.id })
    }

    @Test
    fun `turning TMDB off goes back to the addons and drops the filters they can't apply`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val tmdb = FakeTmdb()
        val viewModel = newViewModel(catalogs, listOf(catalog("films")), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.NEWEST))
        viewModel.onEvent(DiscoverEvent.SelectMinRating(6))
        advanceUntilIdle()

        tmdb.language.value = null
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(discoverFiltersAtSource(state.catalogs, "movie"))
        assertEquals(DISCOVER_DEFAULT_FILTERS, state.filters)
        assertTrue(catalogs.requests("films") > 0)
        assertTrue(state.results.all { it.id.startsWith("films-") })
    }

    @Test
    fun `a failed TMDB page shows the error and Retry asks again`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb().apply { failPages = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.results.isEmpty())

        tmdb.failPages = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.error)
        assertTrue(viewModel.uiState.value.results.isNotEmpty())
    }

    @Test
    fun `TMDB genres that failed to load are read again on Retry`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb().apply { failGenres = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        // Still browsable, with no genre to pick.
        assertTrue(discoverGenres(viewModel.uiState.value.catalogs, "movie").isEmpty())
        assertTrue(viewModel.uiState.value.results.isNotEmpty())

        tmdb.failGenres = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()

        assertEquals(listOf("Action", "Drama"), discoverGenres(viewModel.uiState.value.catalogs, "movie"))
    }

    @Test
    fun `TMDB genres that don't answer in time don't hold back the catalogs`() = runTest(mainDispatcher.dispatcher) {
        val catalogs = FakeCatalogs()
        val tmdb = FakeTmdb()
        coEvery { tmdb.source.genres(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val viewModel = newViewModel(catalogs, listOf(catalog("anime-top", ContentType.fromString("anime"))), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.initialized)
        assertTrue(discoverFiltersAtSource(state.catalogs, "movie"))
        assertTrue(discoverGenres(state.catalogs, "movie").isEmpty())
        assertTrue(state.catalogs.any { it.catalogId == "anime-top" })
        assertTrue(state.results.isNotEmpty())
    }

    @Test
    fun `a saved genre waiting on TMDB's genres survives a filter change and comes back on Retry`() = runTest(mainDispatcher.dispatcher) {
        val saved = mutableMapOf<String, StoredDiscoverFilters>("movie" to StoredDiscoverFilters(genre = "Drama"))
        val store = mockk<DiscoverSelectionDataStore>(relaxed = true) {
            coEvery { getSelectedType() } returns "movie"
            coEvery { getFilters(any()) } answers { saved[firstArg<String?>()] ?: StoredDiscoverFilters() }
            coEvery { setFilters(any(), any()) } answers { saved[secondArg<String?>()!!] = firstArg() }
        }
        val tmdb = FakeTmdb().apply { failGenres = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = store, tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.selectedGenre)

        viewModel.onEvent(DiscoverEvent.SelectSort(DiscoverSort.RATING))
        advanceUntilIdle()
        assertEquals("Drama", saved["movie"]?.genre)
        assertEquals("RATING", saved["movie"]?.sort)

        tmdb.failGenres = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertEquals("Drama", viewModel.uiState.value.selectedGenre)
        assertEquals("Drama", tmdb.calls.last().genre)
    }

    @Test
    fun `All genres replaces a saved genre waiting on TMDB's genres`() = runTest(mainDispatcher.dispatcher) {
        val saved = mutableMapOf<String, StoredDiscoverFilters>("movie" to StoredDiscoverFilters(genre = "Drama"))
        val store = mockk<DiscoverSelectionDataStore>(relaxed = true) {
            coEvery { getSelectedType() } returns "movie"
            coEvery { getFilters(any()) } answers { saved[firstArg<String?>()] ?: StoredDiscoverFilters() }
            coEvery { setFilters(any(), any()) } answers { saved[secondArg<String?>()!!] = firstArg() }
        }
        val tmdb = FakeTmdb().apply { failGenres = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = store, tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectGenre(null))
        advanceUntilIdle()
        assertNull(saved["movie"]?.genre)

        tmdb.failGenres = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `a genre waiting on TMDB's genres comes back on Retry even when the store can't be read`() = runTest(mainDispatcher.dispatcher) {
        var failReads = false
        val store = mockk<DiscoverSelectionDataStore>(relaxed = true) {
            coEvery { getSelectedType() } returns "movie"
            coEvery { getFilters(any()) } answers {
                if (failReads) throw java.io.IOException("unreadable") else StoredDiscoverFilters(genre = "Drama")
            }
        }
        val tmdb = FakeTmdb().apply { failGenres = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = store, tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.selectedGenre)

        failReads = true
        tmdb.failGenres = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertEquals("Drama", viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `All genres stays cleared on Retry while its save hasn't landed`() = runTest(mainDispatcher.dispatcher) {
        val store = mockk<DiscoverSelectionDataStore>(relaxed = true) {
            coEvery { getSelectedType() } returns "movie"
            coEvery { getFilters(any()) } returns StoredDiscoverFilters(genre = "Drama")
            coEvery { setFilters(any(), any()) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        }
        val tmdb = FakeTmdb().apply { failGenres = true }
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = store, tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        viewModel.onEvent(DiscoverEvent.SelectGenre(null))
        advanceUntilIdle()

        tmdb.failGenres = false
        viewModel.onEvent(DiscoverEvent.Retry)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.selectedGenre)
        assertNull(tmdb.calls.last().genre)
    }

    @Test
    fun `a stored year and rating come back when TMDB browses the type`() = runTest(mainDispatcher.dispatcher) {
        val tmdb = FakeTmdb()
        val stored = StoredDiscoverFilters(sort = "RATING", minRating = 7, yearRange = "2000..2009")
        val viewModel = newViewModel(FakeCatalogs(), emptyList(), selectionStore = selectionStore(null, stored), tmdb = tmdb.source)
        viewModel.ensureLoaded()
        advanceUntilIdle()

        val filters = viewModel.uiState.value.filters
        assertEquals(DiscoverYearRange(2000, 2009), filters.yearRange)
        assertEquals(7, filters.minRating)
        assertEquals(DiscoverSort.RATING, filters.sort)
        assertEquals(filters, tmdb.calls.first().filters)
    }

    // Fixture

    private class TmdbCall(val type: String, val genre: String?, val filters: DiscoverFilters, val skip: Int)

    /** A TMDB source answering every query with titles "tt<n>"; its language turns it on and off. */
    private class FakeTmdb {
        val language = MutableStateFlow<String?>("en-US")
        val calls = mutableListOf<TmdbCall>()
        var failPages = false
        var failGenres = false
        private val genres = listOf("Action" to 28, "Drama" to 18)

        /** The ids TMDB answers [call] with: each query gets its own run, so a refetch shows. */
        fun idsFor(call: TmdbCall): List<String> {
            val offset = (call.filters.hashCode() + (call.genre?.hashCode() ?: 0)).mod(1000) * 10_000
            return (0 until DISCOVER_TMDB_PAGE_SIZE).map { "tt${if (call.filters.queriesSource || call.genre != null) offset + call.skip + it else call.skip + it}" }
        }

        val source: DiscoverTmdbSource = mockk {
            every { language } returns this@FakeTmdb.language
            coEvery { genres(any(), any()) } answers { if (failGenres) null else genres }
            coEvery { page(any(), any(), any(), any(), any()) } answers {
                val call = TmdbCall(arg(0), arg(1), arg(2), arg(3))
                calls += call
                if (failPages) {
                    null
                } else {
                    CatalogRow(
                        addonId = DISCOVER_TMDB_ADDON_ID,
                        addonName = "TMDB",
                        addonBaseUrl = "",
                        catalogId = DISCOVER_TMDB_CATALOG_ID,
                        catalogName = "TMDB",
                        type = ContentType.fromString(call.type),
                        rawType = call.type,
                        items = idsFor(call).map { id ->
                            MetaPreview(id = id, type = ContentType.fromString(call.type), rawType = call.type, name = id, poster = null, posterShape = PosterShape.POSTER, background = null, logo = null, description = null, releaseInfo = "2020", imdbRating = 7f, genres = emptyList(), imdbId = id)
                        },
                        hasMore = call.skip < 200,
                        supportsSkip = true,
                        skipStep = DISCOVER_TMDB_PAGE_SIZE,
                        nextSkip = call.skip + DISCOVER_TMDB_PAGE_SIZE
                    )
                }
            }
        }
    }

    private class Request(val catalogId: String, val skip: Int, val extraArgs: Map<String, String>)

    /** Answers each catalog id with its page function; [paged] titles by default. */
    private class FakeCatalogs : CatalogRepository {
        val log = mutableListOf<Request>()
        val pages = mutableMapOf<String, PageFn>()
        /** While set, every catalog answers with an error. */
        var failAll = false
        private val default = paged(pageSize = 50, pages = 10)

        fun requests(catalogId: String): Int = log.count { it.catalogId == catalogId }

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
            log += Request(catalogId, skip, extraArgs)
            emit(if (failAll) NetworkResult.Error("offline") else (pages[catalogId] ?: default)(catalogId, skip))
        }
    }

    private class FlowAddonRepository(private val addons: Flow<List<Addon>>) : AddonRepository {
        override fun getInstalledAddons(): Flow<List<Addon>> = addons
        override suspend fun fetchAddon(baseUrl: String): NetworkResult<Addon> = error("unused")
        override suspend fun addAddon(url: String) = error("unused")
        override suspend fun removeAddon(url: String) = error("unused")
        override suspend fun setAddonOrder(urls: List<String>) = error("unused")
        override suspend fun setAddonEnabled(url: String, enabled: Boolean) = error("unused")
    }

    /** One addon at [BASE_URL] with [descriptors]; none at all when there are no descriptors. */
    private fun addonsOf(vararg descriptors: CatalogDescriptor): List<Addon> =
        if (descriptors.isEmpty()) emptyList() else listOf(
            Addon(
                id = "addon",
                name = "Addon",
                version = "1",
                description = null,
                logo = null,
                baseUrl = BASE_URL,
                catalogs = descriptors.toList(),
                types = descriptors.map { it.type }.distinct(),
                resources = emptyList()
            )
        )

    /** A catalog that requires [name], with [value] as its only option. */
    private fun requiring(id: String, name: String, value: String) = CatalogDescriptor(
        type = ContentType.MOVIE,
        id = id,
        name = id,
        extra = listOf(CatalogExtra(name = name, isRequired = true, options = listOf(value)))
    )

    private fun catalog(id: String, type: ContentType = ContentType.MOVIE, genres: List<String>? = null) =
        CatalogDescriptor(
            type = type,
            id = id,
            name = id,
            extra = genres?.let { listOf(CatalogExtra(name = "genre", options = it)) }.orEmpty()
        )

    private fun selectionStore(
        storedType: String?,
        storedFilters: StoredDiscoverFilters = StoredDiscoverFilters(),
        filtersByType: Map<String, StoredDiscoverFilters> = emptyMap()
    ): DiscoverSelectionDataStore = mockk(relaxed = true) {
        coEvery { getSelectedType() } returns storedType
        coEvery { getFilters(any()) } returns storedFilters
        filtersByType.forEach { (type, filters) -> coEvery { getFilters(type) } returns filters }
    }

    private fun newViewModel(
        catalogs: CatalogRepository,
        descriptors: List<CatalogDescriptor>,
        storedType: String? = null,
        selectionStore: DiscoverSelectionDataStore = selectionStore(storedType),
        watchedMovies: Flow<Set<String>> = flowOf(emptySet()),
        /** The installed addons as a flow, for tests that change them; [descriptors] otherwise. */
        addons: Flow<List<Addon>>? = null,
        tmdb: DiscoverTmdbSource = noTmdb()
    ): DiscoverViewModel {
        val installed = addons ?: flowOf(addonsOf(*descriptors.toTypedArray()))
        val layoutPreferences = mockk<LayoutPreferenceDataStore> {
            every { posterCardWidthDp } returns flowOf(126)
            every { posterLabelsEnabled } returns flowOf(true)
            every { posterCardCornerRadiusDp } returns flowOf(12)
            every { hideUnreleasedContent } returns flowOf(false)
        }
        val watchProgress = mockk<WatchProgressRepository> {
            every { observeWatchedMovieIds() } returns watchedMovies
        }
        val watchedSeries = mockk<WatchedSeriesStateHolder> {
            every { fullyWatchedSeriesIds } returns MutableStateFlow(emptySet())
        }
        return DiscoverViewModel(
            addonRepository = FlowAddonRepository(installed),
            catalogRepository = catalogs,
            serverCatalog = mockk { every { searchAddons } returns flowOf(emptyList()) },
            metaRepository = mockk(relaxed = true),
            discoverSelectionDataStore = selectionStore,
            layoutPreferenceDataStore = layoutPreferences,
            watchProgressRepository = watchProgress,
            watchedSeriesStateHolder = watchedSeries,
            posterOptions = mockk<PosterOptionsController>(relaxed = true),
            parentalControls = com.fetch.tv.unrestrictedParentalControls(),
            libraryRepository = mockk { every { libraryItems } returns flowOf(emptyList()) },
            titleVisibility = com.fetch.tv.unfilteredTitleVisibility(),
            tmdbDiscover = tmdb,
            context = mockk<Context>(relaxed = true)
        )
    }

    private companion object {
        const val BASE_URL = "https://example.test"

        /** [pages] pages of [pageSize] titles, ids "<catalog>-<index>". */
        fun paged(
            pageSize: Int,
            pages: Int,
            year: (Int) -> String = { "2020" },
            rating: (Int) -> Float? = { 7f }
        ): PageFn = { catalogId, skip ->
            val total = pageSize * pages
            page(catalogId, (skip until minOf(skip + pageSize, total)).toList(), year, rating, hasMore = skip + pageSize < total, nextSkip = skip + pageSize)
        }

        /** Always the first page, whatever the skip, while claiming there is more. */
        fun ignoresSkip(pageSize: Int): PageFn = { catalogId, skip ->
            page(catalogId, (0 until pageSize).toList(), { "2020" }, { 7f }, hasMore = true, nextSkip = skip + pageSize)
        }

        fun failing(): PageFn = { _, _ -> NetworkResult.Error("offline") }

        fun page(
            catalogId: String,
            indices: List<Int>,
            year: (Int) -> String,
            rating: (Int) -> Float?,
            hasMore: Boolean,
            nextSkip: Int
        ): NetworkResult<CatalogRow> = NetworkResult.Success(
            CatalogRow(
                addonId = "addon",
                addonName = "Addon",
                addonBaseUrl = BASE_URL,
                catalogId = catalogId,
                catalogName = catalogId,
                type = ContentType.MOVIE,
                items = indices.map { index ->
                    MetaPreview(
                        id = "$catalogId-$index",
                        type = ContentType.MOVIE,
                        name = "Title $index",
                        poster = null,
                        posterShape = PosterShape.POSTER,
                        background = null,
                        logo = null,
                        description = null,
                        releaseInfo = year(index),
                        imdbRating = rating(index),
                        genres = emptyList()
                    )
                },
                hasMore = hasMore,
                nextSkip = nextSkip,
                supportsSkip = true
            )
        )
    }
}
