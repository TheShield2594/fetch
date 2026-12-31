package com.fetch.desktop.search

import com.fetch.tv.data.tmdb.TmdbPersonHit
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.search.LibraryIds
import com.fetch.tv.domain.search.SearchTypeFilter
import com.fetch.tv.domain.search.libraryIdSet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchStateTest {
    private fun title(id: String, name: String, type: String = "movie", imdb: String? = null) = MetaPreview(
        id = id, type = ContentType.fromString(type), rawType = type, name = name, poster = "p", posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = "2010", imdbRating = null, genres = emptyList(), imdbId = imdb
    )

    private fun addon(name: String, ask: suspend (String) -> List<MetaPreview>) = SearchSource(
        CatalogRow(name, name, "https://$name.test", "top", "Top", ContentType.MOVIE, items = emptyList()), ask
    )

    private fun server(ask: suspend (String) -> List<MetaPreview>) = SearchSource.server("acc", "Plex · Home", "lib", "Films", "movie", ask)

    private fun TestScope.state(
        vararg sources: SearchSource,
        people: suspend (String) -> List<TmdbPersonHit> = { emptyList() },
        library: Set<String> = emptySet(),
        shown: (MetaPreview) -> Boolean = { true }
    ) = SearchState(this, { sources.toList() }, people, { library }, shown)

    private val inception = title("tt1375666", "Inception")

    @Test
    fun `a title several places have shows once, as the server's copy, naming them all`() = runTest {
        val search = state(
            addon("Cinemeta") { listOf(inception) },
            addon("TMDB") { listOf(inception, title("tt5295894", "Inception: The Cobol Job")) },
            server { listOf(title("srv1:acc:9", "Inception", imdb = "tt1375666")) }
        )
        search.search("inception")
        advanceUntilIdle()
        val results = search.results
        assertEquals(listOf("srv1:acc:9", "tt5295894"), results.rows.single().items.map { it.id })
        assertEquals("srv1:acc:9", results.top?.id)
        assertNull("a server isn't an addon", results.top?.sourceAddonBaseUrl)
        assertEquals("https://TMDB.test", results.rows.single().items.last().sourceAddonBaseUrl)
        assertEquals(listOf("Cinemeta", "TMDB", "Plex · Home"), results.topSources)
    }

    @Test
    fun `answers show as they come, and one that fails or never answers adds nothing`() = runTest {
        val slow = CompletableDeferred<List<MetaPreview>>()
        val search = state(
            addon("A") { slow.await() },
            addon("B") { listOf(inception) },
            addon("C") { error("HTTP 502") },
            server { awaitCancellation() }
        )
        search.search("inception")
        advanceTimeBy(SearchState.DEBOUNCE_MS + 10)
        assertEquals(listOf("B"), search.results.topSources)
        assertTrue(search.searching)
        slow.complete(listOf(inception))
        advanceUntilIdle()
        assertEquals(listOf("A", "B"), search.results.topSources)
        assertFalse(search.searching)
        assertFalse(search.failed)
    }

    @Test
    fun `everything failing is not the same as finding nothing`() = runTest {
        val broken = state(addon("A") { error("offline") })
        broken.search("inception")
        advanceUntilIdle()
        assertTrue(broken.failed)
        val empty = state(addon("A") { emptyList() })
        empty.search("inception")
        advanceUntilIdle()
        assertFalse(empty.failed)
        assertNull(empty.results.top)
    }

    @Test
    fun `filters narrow the results and are offered only when they would hold something`() = runTest {
        val dark = title("tt5753856", "Dark", "series")
        val library = libraryIdSet(listOf(LibraryIds("tt5753856", "series")))
        val search = state(addon("A") { if (it == "dark") listOf(dark, title("tt0118929", "Dark City")) else listOf(inception) }, library = library)
        search.search("dark")
        advanceUntilIdle()
        assertEquals(SearchTypeFilter.entries.toList(), search.results.filters)
        assertEquals(listOf("movie", "series"), search.results.rows.map { it.catalogId })
        search.filter = SearchTypeFilter.IN_LIBRARY
        assertEquals(listOf("tt5753856"), search.results.rows.flatMap { it.items }.map { it.id })
        search.filter = SearchTypeFilter.SERIES
        assertEquals("tt5753856", search.results.top?.id)
        // A search with no shows can't be stuck on Series.
        search.search("inception")
        advanceUntilIdle()
        assertEquals(SearchTypeFilter.ALL, search.results.filter)
        assertEquals("tt1375666", search.results.top?.id)
    }

    @Test
    fun `a source gone takes its results along, even one still answering`() = runTest {
        val late = CompletableDeferred<List<MetaPreview>>()
        val cinemeta = addon("Cinemeta") { listOf(inception) }
        var sources = listOf(cinemeta, server { late.await() })
        val asked = mutableListOf<String>()
        val search = SearchState(this, { sources }, { asked += it; emptyList() }, { emptySet() }, { true })
        search.search("inception")
        advanceTimeBy(SearchState.DEBOUNCE_MS + 10)
        search.sourcesChanged()
        assertEquals("nothing changed", listOf("Cinemeta"), search.results.topSources)
        sources = listOf(cinemeta)
        search.sourcesChanged()
        late.complete(listOf(title("srv1:acc:9", "Inception", imdb = "tt1375666")))
        advanceUntilIdle()
        assertEquals(listOf("Cinemeta"), search.results.topSources)
        assertEquals(2, asked.size)
        search.sourcesChanged()
        advanceUntilIdle()
        assertEquals("not asked again for nothing", 2, asked.size)
    }

    @Test
    fun `what the profile may not see is never the top result`() = runTest {
        val search = state(addon("A") { listOf(inception, title("tt5295894", "Inception: The Cobol Job")) }, shown = { it.id != "tt1375666" })
        search.search("inception")
        advanceUntilIdle()
        assertEquals("tt5295894", search.results.top?.id)
        assertEquals(1, search.results.rows.single().items.size)
    }

    @Test
    fun `people come with the results, and clearing the field clears both`() = runTest {
        val asked = mutableListOf<String>()
        val nolan = TmdbPersonHit(525, "Christopher Nolan", null, listOf("Inception"), preferCrew = true)
        val search = state(addon("A") { listOf(inception) }, people = { asked += it; listOf(nolan) })
        search.search("nol")
        advanceTimeBy(100)
        search.search(" nolan ")
        advanceUntilIdle()
        assertEquals(listOf("nolan"), asked)
        assertEquals(listOf(nolan), search.people)
        search.search("n")
        assertTrue(search.people.isEmpty())
        assertTrue(search.results.rows.isEmpty())
        assertFalse(search.searching)
    }

    @Test
    fun `failures that arrive together all count`() = runBlocking {
        // On several threads at once, as a scope that doesn't come back to one thread gives them.
        val sources = List(5_000) { addon("A$it") { error("down") } }
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val search = SearchState(scope, { sources }, { emptyList() }, { emptySet() }, { true })
            search.search("inception")
            withTimeout(30_000) { while (search.searching) delay(10) }
            assertTrue(search.failed)
        } finally {
            scope.cancel()
        }
    }
}
