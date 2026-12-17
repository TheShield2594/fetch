package com.fetch.tv.data.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DiscoverMemoryTest {

    @Test
    fun `filters round trip through their stored form`() {
        val filters = DiscoverFilters(DiscoverYearRange(null, 1979), 7, DiscoverSort.NEWEST, hideWatched = false)
        val saved = SavedDiscoverFilters.of("Drama", filters)
        assertEquals("..1979", saved.yearRange)
        assertEquals(DiscoverYearRange(null, 1979), saved.year)
        assertEquals(DiscoverSort.NEWEST, saved.sortValue)
        assertEquals("Drama", saved.genre)
        assertEquals(false, saved.hideWatched)
        assertNull(SavedDiscoverFilters.of(" ", DiscoverFilters()).genre)
        assertNull(SavedDiscoverFilters(sort = "BOGUS", yearRange = "x").year)
        assertEquals(DiscoverSort.CATALOG, SavedDiscoverFilters(sort = "BOGUS").sortValue)
    }

    @Test
    fun `each type keeps its own filters and the last type browsed`() {
        val memory = DiscoverMemory()
            .with("movie", SavedDiscoverFilters(minRating = 8))
            .with("Series", SavedDiscoverFilters(sort = "TITLE"))
        assertEquals("Series", memory.type)
        assertEquals(8, memory.filtersOf("movie")?.minRating)
        assertEquals("TITLE", memory.filtersOf("series")?.sort)
        assertNull(memory.filtersOf("anime"))
    }

    @Test
    fun `memory saved for another profile reads as nothing`() {
        val memory = DiscoverMemory().with("movie", SavedDiscoverFilters(genre = "Comedy"))
        val raw = DiscoverMemory.encode(memory, "website:p1")
        assertEquals(memory, DiscoverMemory.decode(raw, "website:p1"))
        assertEquals(DiscoverMemory(), DiscoverMemory.decode(raw, "website:p2"))
        assertEquals(DiscoverMemory(), DiscoverMemory.decode("not json", "website:p1"))
        assertEquals(DiscoverMemory(), DiscoverMemory.decode(null, "website:p1"))
    }
}
