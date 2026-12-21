package com.fetch.tv.domain.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SearchHistoryTest {

    @Test
    fun `a search goes first and once - case aside`() {
        assertEquals(listOf("Dune", "matrix"), SearchHistory.add(listOf("matrix", "dune"), "Dune"))
    }

    @Test
    fun `a longer form of an earlier query replaces it`() {
        assertEquals(listOf("frieren", "dune"), SearchHistory.add(listOf("fri", "fr", "dune"), "frieren"))
    }

    @Test
    fun `at most eight are kept`() {
        val many = (1..10).map { "query $it" }
        val added = SearchHistory.add(many, "new")
        assertEquals(8, added.size)
        assertEquals("new", added.first())
    }

    @Test
    fun `a blank query changes nothing`() {
        assertEquals(listOf("a b"), SearchHistory.add(listOf(" a b ", ""), "  "))
    }

    @Test
    fun `removing takes it out whatever its case`() {
        assertEquals(listOf("dune"), SearchHistory.remove(listOf("Matrix", "dune"), "matrix "))
    }

    @Test
    fun `suggestions rank the same - then prefix - then contains - then words`() {
        val names = listOf("The Wolf of Wall Street", "Wall Street Kid", "Wall-E", "Big Wall Street", "Wall Street")
        assertEquals(
            listOf("Wall Street", "Wall Street Kid", "The Wolf of Wall Street", "Big Wall Street"),
            SearchSuggestions.ranked(names, "wall street")
        )
        assertEquals(listOf("The Wolf of Wall Street"), SearchSuggestions.ranked(names, "wolf wall"))
    }

    @Test
    fun `two query words cannot both match one title word`() {
        assertNull(SearchSuggestions.rank("Batman", "bat bat"))
    }

    @Test
    fun `titles of the same rank keep the addon's order`() {
        assertEquals(listOf("Jurassic World", "Jurassic Park"), SearchSuggestions.ranked(listOf("Jurassic World", "Jurassic Park"), "juras"))
    }

    @Test
    fun `catalogs' titles interleave by position`() {
        assertEquals(listOf("a1", "b1", "a2", "b2", "a3"), SearchSuggestions.interleaved(listOf(listOf("a1", "a2", "a3"), listOf("b1", "b2", "a1"))))
    }
}
