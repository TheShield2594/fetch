package com.fetch.tv.ui.screens.library

import com.fetch.tv.MainDispatcherRule
import com.fetch.tv.data.local.StoredLibraryFilters
import com.fetch.tv.data.mdblist.MdbListLibraryProjection
import com.fetch.tv.data.mdblist.MdbListLibrarySnapshot
import com.fetch.tv.data.mdblist.decodeMdbListLibraryPage
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The Library's Show, Genre and Year filters are remembered per profile, as Discover's are (#851). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibraryStoredFiltersTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private fun LibraryViewModelTestFixture.withItems(): LibraryViewModelTestFixture {
        val entries = decodeMdbListLibraryPage("""[
            {"id":1,"mediatype":"movie","title":"One"},
            {"id":2,"mediatype":"movie","title":"Two"}
        ]""").items
        items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(itemsByList = mapOf(tab.key to entries))).entries
        return this
    }

    @Test
    fun `the Show filter last used on the profile comes back`() = runTest {
        val f = LibraryViewModelTestFixture(storedFilters = StoredLibraryFilters(watchedFilter = "unwatched"))
        runCurrent()

        assertEquals(LibraryWatchedFilter.UNWATCHED, f.viewModel.uiState.value.selectedWatchedFilter)
    }

    @Test
    fun `a stored genre is kept while the list loads and dropped once the list lacks it`() = runTest {
        val f = LibraryViewModelTestFixture(storedFilters = StoredLibraryFilters(genre = "Western"))
        runCurrent()
        assertEquals("Western", f.viewModel.uiState.value.selectedGenre)

        f.withItems()
        runCurrent()

        assertNull(f.viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `picks are saved, and Ready to play is not`() = runTest {
        val f = LibraryViewModelTestFixture().withItems()
        runCurrent()

        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.WATCHED)
        runCurrent()
        assertEquals("watched", f.savedFilters?.watchedFilter)

        // Ready to play is a toggle beside Show now: turning it on leaves the saved Show alone
        // and saves nothing of its own.
        f.viewModel.onToggleReadyOnly()
        runCurrent()
        assertEquals("watched", f.savedFilters?.watchedFilter)

        f.viewModel.onClearFilters()
        runCurrent()
        assertEquals(StoredLibraryFilters(), f.savedFilters)
    }

    @Test
    fun `a Show pick during a slow restore keeps the stored genre, on screen and on disk`() = runTest {
        val read = kotlinx.coroutines.CompletableDeferred<Unit>()
        val f = LibraryViewModelTestFixture(
            storedFilters = StoredLibraryFilters(watchedFilter = "unwatched", genre = "Western"),
            filtersRead = read
        )
        runCurrent()

        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.WATCHED)
        runCurrent()
        read.complete(Unit)
        runCurrent()

        assertEquals(LibraryWatchedFilter.WATCHED, f.viewModel.uiState.value.selectedWatchedFilter)
        assertEquals("Western", f.viewModel.uiState.value.selectedGenre)
        assertEquals(StoredLibraryFilters(watchedFilter = "watched", genre = "Western"), f.storedState)
    }

    @Test
    fun `a restored genre is checked against its own profile's list, not the previous profile's`() = runTest {
        val f = LibraryViewModelTestFixture()
        fun entry(id: String, genres: List<String>) = com.fetch.tv.domain.model.LibraryEntry(
            id = id, type = "movie", name = id, poster = null, background = null, logo = null,
            description = null, releaseInfo = null, imdbRating = null, genres = genres,
            addonBaseUrl = null, listKeys = setOf(f.tab.key)
        )
        // Profile 1's library, with Westerns, is on screen.
        f.items.value = listOf(entry("a1", listOf("Western")), entry("a2", listOf("Drama")))
        runCurrent()

        // Profile 2 remembers Western. Its restore lands while profile 1's titles still show.
        f.itemsProfile = 1
        f.storedState = StoredLibraryFilters(genre = "Western")
        f.profile.value = 2
        runCurrent()

        // Another of profile 1's lists, without Westerns: validation drops the genre for now.
        f.items.value = listOf(entry("a2", listOf("Drama")))
        runCurrent()
        assertNull(f.viewModel.uiState.value.selectedGenre)

        // Profile 2's own library has Westerns: the genre is back.
        f.itemsProfile = 2
        f.items.value = listOf(entry("b1", listOf("Western")), entry("b2", listOf("Comedy")))
        runCurrent()
        assertEquals("Western", f.viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `a restored genre its own profile's list lacks is dropped and stays dropped`() = runTest {
        val f = LibraryViewModelTestFixture()
        fun entry(id: String, genres: List<String>) = com.fetch.tv.domain.model.LibraryEntry(
            id = id, type = "movie", name = id, poster = null, background = null, logo = null,
            description = null, releaseInfo = null, imdbRating = null, genres = genres,
            addonBaseUrl = null, listKeys = setOf(f.tab.key)
        )
        f.itemsProfile = 1
        f.items.value = listOf(entry("a1", listOf("Western")))
        runCurrent()
        f.storedState = StoredLibraryFilters(genre = "Western")
        f.profile.value = 2
        runCurrent()

        f.itemsProfile = 2
        f.items.value = listOf(entry("b1", listOf("Comedy")))
        runCurrent()
        assertNull(f.viewModel.uiState.value.selectedGenre)

        // A later list with Westerns doesn't bring back a filter the profile's library never had.
        f.items.value = listOf(entry("b1", listOf("Comedy")), entry("b2", listOf("Western")))
        runCurrent()
        assertNull(f.viewModel.uiState.value.selectedGenre)
    }

    @Test
    fun `a genre picked while the restored one waits is kept`() = runTest {
        val f = LibraryViewModelTestFixture()
        fun entry(id: String, genres: List<String>) = com.fetch.tv.domain.model.LibraryEntry(
            id = id, type = "movie", name = id, poster = null, background = null, logo = null,
            description = null, releaseInfo = null, imdbRating = null, genres = genres,
            addonBaseUrl = null, listKeys = setOf(f.tab.key)
        )
        f.itemsProfile = 1
        f.items.value = listOf(entry("a1", listOf("Drama")))
        runCurrent()
        f.storedState = StoredLibraryFilters(genre = "Western")
        f.profile.value = 2
        runCurrent()

        f.viewModel.onSelectGenre("Drama")
        runCurrent()
        f.itemsProfile = 2
        f.items.value = listOf(entry("b1", listOf("Western")), entry("b2", listOf("Drama")))
        runCurrent()

        assertEquals("Drama", f.viewModel.uiState.value.selectedGenre)
    }
}
