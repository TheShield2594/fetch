package com.fetch.tv.ui.screens.library

import com.fetch.tv.MainDispatcherRule
import com.fetch.tv.data.local.BestMatchCacheDataStore
import com.fetch.tv.data.local.CachedBestMatch
import com.fetch.tv.domain.model.LibraryEntry
import com.fetch.tv.domain.model.PosterShape
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** #933: the Type, Genre and Year counts honour the Show filter, as the grid does. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryFilterCountsTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    // Three movies and a series; only "Ready drama" will be ready to play.
    private fun fixture(): LibraryViewModelTestFixture {
        val f = LibraryViewModelTestFixture()
        f.items.value = listOf(
            entry("tt1", "Ready drama", "movie", "2020", "Drama", f.tab.key),
            entry("tt2", "Other drama", "movie", "2020", "Drama", f.tab.key),
            entry("tt3", "A comedy", "movie", "2021", "Comedy", f.tab.key),
            entry("tt4", "A series", "series", "2020", "Drama", f.tab.key)
        )
        f.bestMatches.value = mapOf(
            BestMatchCacheDataStore.contentKey("movie", "tt1") to
                CachedBestMatch(listOf("4K"), isCached = true, savedAtMs = System.currentTimeMillis())
        )
        return f
    }

    private fun LibraryViewModelTestFixture.typeCounts() =
        viewModel.uiState.value.availableTypeTabs.associate { it.key to it.count }

    private fun LibraryViewModelTestFixture.genreCounts() =
        viewModel.uiState.value.availableGenres.associate { it.key to it.count }

    private fun LibraryViewModelTestFixture.yearCounts() =
        viewModel.uiState.value.availableYears.associate { it.key to it.count }

    @Test
    fun `with Show at All every title is counted`() = runTest {
        val f = fixture()
        runCurrent()

        assertEquals(4, f.typeCounts()[LibraryTypeTab.ALL_KEY])
        assertEquals(3, f.typeCounts()["movie"])
        assertEquals(mapOf("Comedy" to 1, "Drama" to 3), f.genreCounts())
        assertEquals(mapOf("2021" to 1, "2020" to 3), f.yearCounts())
    }

    @Test
    fun `type counts apply the Show filter`() = runTest {
        val f = fixture()
        runCurrent()
        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.READY)
        runCurrent()

        assertEquals(1, f.viewModel.uiState.value.visibleItems.size)
        assertEquals(1, f.typeCounts()[LibraryTypeTab.ALL_KEY])
        assertEquals(1, f.typeCounts()["movie"])
        // The series tab stays offered, at the count picking it would show.
        assertEquals(0, f.typeCounts()["series"])
    }

    @Test
    fun `genre counts apply the Show filter`() = runTest {
        val f = fixture()
        runCurrent()
        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.READY)
        runCurrent()

        assertEquals(mapOf("Drama" to 1), f.genreCounts())
    }

    @Test
    fun `year counts apply the Show filter`() = runTest {
        val f = fixture()
        runCurrent()
        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.READY)
        runCurrent()

        assertEquals(mapOf("2020" to 1), f.yearCounts())
    }

    @Test
    fun `a chosen genre that Show hides stays chosen and listed at zero`() = runTest {
        val f = fixture()
        runCurrent()
        f.viewModel.onSelectGenre("Comedy")
        runCurrent()
        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.READY)
        runCurrent()

        val state = f.viewModel.uiState.value
        assertEquals("Comedy", state.selectedGenre)
        assertEquals(0, f.genreCounts()["Comedy"])
        assertEquals(0, state.visibleItems.size)
    }

    private fun entry(id: String, name: String, type: String, year: String, genre: String, listKey: String) = LibraryEntry(
        id = id,
        type = type,
        name = name,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = year,
        imdbRating = null,
        genres = listOf(genre),
        addonBaseUrl = null,
        listKeys = setOf(listKey),
        listAddedAt = mapOf(listKey to 1L)
    )
}
