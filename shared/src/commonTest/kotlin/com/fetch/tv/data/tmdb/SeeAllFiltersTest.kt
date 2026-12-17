package com.fetch.tv.data.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SeeAllFiltersTest {

    private data class T(val name: String, val year: Int?, val rating: Double?, val watched: Boolean = false)

    private fun run(items: List<T>, filters: DiscoverFilters) = DiscoverRules.filterLoaded(
        items, filters, year = { it.year }, rating = { it.rating }, title = { it.name }, isWatched = { it.watched }
    ).map { it.name }

    private val items = listOf(
        T("The Zebra", 2019, 7.5),
        T("Apple", 1995, null),
        T("An Mango", null, 8.1, watched = true),
        T("banana", 2023, 6.0)
    )

    @Test
    fun `the first year is four digits standing alone`() {
        assertEquals(2019, DiscoverRules.firstYear("2019–2022"))
        assertEquals(2001, DiscoverRules.firstYear(null, "2001-05-03"))
        assertEquals(1999, DiscoverRules.firstYear("12345 1999"))
        assertNull(DiscoverRules.firstYear("1700", "abc", null))
    }

    @Test
    fun `no filters keep the catalog's order`() {
        assertEquals(listOf("The Zebra", "Apple", "An Mango", "banana"), run(items, DiscoverFilters(hideWatched = false)))
    }

    @Test
    fun `year and rating keep only titles that have them`() {
        val filters = DiscoverFilters(yearRange = DiscoverYearRange(2010, 2019), hideWatched = false)
        assertEquals(listOf("The Zebra"), run(items, filters))
        assertEquals(listOf("The Zebra", "An Mango"), run(items, DiscoverFilters(minRating = 7, hideWatched = false)))
    }

    @Test
    fun `hide watched leaves out watched titles`() {
        assertEquals(listOf("The Zebra", "Apple", "banana"), run(items, DiscoverFilters(hideWatched = true)))
    }

    @Test
    fun `sorts put titles without the value last and drop articles`() {
        assertEquals(listOf("An Mango", "The Zebra", "banana", "Apple"), run(items, DiscoverFilters(sort = DiscoverSort.RATING, hideWatched = false)))
        assertEquals(listOf("banana", "The Zebra", "Apple", "An Mango"), run(items, DiscoverFilters(sort = DiscoverSort.NEWEST, hideWatched = false)))
        assertEquals(listOf("Apple", "banana", "An Mango", "The Zebra"), run(items, DiscoverFilters(sort = DiscoverSort.TITLE, hideWatched = false)))
    }
}
