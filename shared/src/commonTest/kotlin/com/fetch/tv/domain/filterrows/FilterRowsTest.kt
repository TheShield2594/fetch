package com.fetch.tv.domain.filterrows

import com.fetch.tv.data.mediaserver.client.ServerRowFilters
import com.fetch.tv.data.mediaserver.client.ServerRowSort
import com.fetch.tv.data.mediaserver.client.ServerRowWatched
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilterRowsTest {
    private val library = FilterRowSource.ServerLibrary("acc-1", "lib-m")
    private val catalog = FilterRowSource.AddonCatalog("com.linvo.cinemeta", "movie", "top")

    @Test
    fun `rows read back as they were written`() {
        val rows = listOf(
            FilterRow("a", "Unwatched sci-fi", library, ServerRowFilters(genre = "Sci-Fi", yearFrom = 1990, watched = ServerRowWatched.UNWATCHED, minRating = 7.0, sort = ServerRowSort.RATING, descending = false)),
            FilterRow("b", "Horror", catalog, ServerRowFilters(genre = "Horror"))
        )
        assertEquals(rows, FilterRows.decode(FilterRows.encode(rows)))
    }

    @Test
    fun `the desktop's file reads on any device`() {
        val text = """{"rows":[{"id":"b","title":"Horror","source":{"type":"addon","addonId":"com.linvo.cinemeta","catalogType":"movie","catalogId":"top"},"filters":{"genre":"Horror"}}]}"""
        assertEquals(listOf(FilterRow("b", "Horror", catalog, ServerRowFilters(genre = "Horror"))), FilterRows.decode(text))
    }

    @Test
    fun `a missing or broken file is no rows`() {
        assertTrue(FilterRows.decode(null).isEmpty())
        assertTrue(FilterRows.decode("not json").isEmpty())
    }

    @Test
    fun `saving a row with a known id replaces it in place`() {
        val first = FilterRow("a", "One", library)
        val second = FilterRow("b", "Two", catalog)
        val edited = first.copy(title = "Edited")
        assertEquals(listOf(edited, second), FilterRows.saved(listOf(first, second), edited))
        assertEquals(listOf(first, second), FilterRows.saved(listOf(first), second))
    }

    @Test
    fun `an addon row keeps only its genre and library years go the right way round`() {
        val addon = FilterRows.normalized(FilterRow("a", " Horror ", catalog, ServerRowFilters(genre = " Horror ", yearFrom = 2000, sort = ServerRowSort.TITLE)))
        assertEquals(FilterRow("a", "Horror", catalog, ServerRowFilters(genre = "Horror")), addon)
        val server = FilterRows.normalized(FilterRow("b", "Old", library, ServerRowFilters(genre = " ", yearFrom = 2010, yearTo = 1990)))
        assertEquals(ServerRowFilters(yearFrom = 1990, yearTo = 2010), server.filters)
    }

    @Test
    fun `only a random library row is one page`() {
        assertTrue(FilterRows.isOnePage(FilterRow("a", "Shuffle", library, ServerRowFilters(sort = ServerRowSort.RANDOM))))
        assertFalse(FilterRows.isOnePage(FilterRow("b", "Added", library)))
    }

    @Test
    fun `filter rows follow their source's row and the rest go last`() {
        val rows = listOf("top", "lib", "popular")
        val sources = mapOf("top" to catalog, "lib" to library)
        val extras = listOf(
            library to "lib filter",
            FilterRowSource.AddonCatalog("gone", "movie", "x") to "orphan",
            catalog to "top filter 1",
            catalog to "top filter 2"
        )
        assertEquals(
            listOf("top", "top filter 1", "top filter 2", "lib", "lib filter", "popular", "orphan"),
            FilterRows.placed(rows, extras) { sources[it] }
        )
    }
}
