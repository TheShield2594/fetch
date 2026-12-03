package com.fetch.tv.data.website

import org.junit.Assert.assertEquals
import org.junit.Test

/** A website list row with both films and shows keeps the list's own order (#1189). */
class FetchListSourceOrderTest {
    private fun meta(type: String, id: String) = WebsiteMeta(id = id, type = type, name = id)
    private fun item(type: String, id: String) = WebsiteListItem(type = type, imdbId = id)

    @Test
    fun `a mixed list in a hand-arranged order comes out in that order`() {
        // Read per type: all films, then all shows.
        val metas = listOf(meta("movie", "tt1"), meta("movie", "tt3"), meta("series", "tt2"))
        val order = listOf(item("movie", "tt1"), item("series", "tt2"), item("movie", "tt3"))

        val result = FetchListSourceResolver.inListOrder(metas, order)

        assertEquals(listOf("tt1", "tt2", "tt3"), result.map { it.id })
    }

    @Test
    fun `a title missing from the list's items keeps its place after the rest`() {
        val metas = listOf(meta("movie", "tt9"), meta("movie", "tt1"), meta("series", "tt2"))
        val order = listOf(item("series", "tt2"), item("movie", "tt1"))

        val result = FetchListSourceResolver.inListOrder(metas, order)

        assertEquals(listOf("tt2", "tt1", "tt9"), result.map { it.id })
    }

    @Test
    fun `a film and a show sharing an id are placed by their own type`() {
        val metas = listOf(meta("movie", "tt1"), meta("series", "tt1"))
        val order = listOf(item("series", "tt1"), item("movie", "tt1"))

        val result = FetchListSourceResolver.inListOrder(metas, order)

        assertEquals(listOf("series", "movie"), result.map { it.type })
    }
}
