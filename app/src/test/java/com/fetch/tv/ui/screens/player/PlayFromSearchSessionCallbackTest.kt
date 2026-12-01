package com.fetch.tv.ui.screens.player

import androidx.media3.common.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayFromSearchSessionCallbackTest {
    private fun searchItem(query: String?) = MediaItem.Builder()
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
        .build()

    @Test
    fun aPlayFromSearchRequestGivesItsWords() {
        assertEquals("the expanse", sessionSearchQuery(listOf(searchItem("  the expanse "))))
    }

    @Test
    fun itemsWithoutAQueryAreNotASearch() {
        assertNull(sessionSearchQuery(listOf(MediaItem.Builder().setMediaId("tt1").build())))
        assertNull(sessionSearchQuery(listOf(searchItem("   "))))
        assertNull(sessionSearchQuery(emptyList()))
    }

    @Test
    fun theFirstQueryWins() {
        assertEquals("dune", sessionSearchQuery(listOf(searchItem(null), searchItem("dune"), searchItem("arrival"))))
    }
}
