package com.fetch.tv.ui.screens.addon

import com.fetch.tv.domain.model.HomeBuiltInRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "Follow addon order": where a collection or built-in row moves, and whether it can (#815). */
class CatalogOrderFreeRowMoveTest {

    private val watchlist = HomeBuiltInRow.WATCHLIST.key
    private val newEpisodes = HomeBuiltInRow.NEW_EPISODES.key

    @Test
    fun `two built-in rows alone swap with each other`() {
        val keys = listOf(watchlist, newEpisodes)
        val addons = listOf("", "")
        assertEquals(1, freeRowMoveTarget(keys, addons, 0, 1))
        assertEquals(0, freeRowMoveTarget(keys, addons, 1, -1))
        assertNull(freeRowMoveTarget(keys, addons, 0, -1))
        assertNull(freeRowMoveTarget(keys, addons, 1, 1))
    }

    @Test
    fun `a free row steps past a free neighbour and jumps a whole addon block`() {
        val keys = listOf(watchlist, "collection_x", "a_1", "a_2", newEpisodes, "b_1")
        val addons = listOf("", "", "A", "A", "", "B")
        // Next to another free row: one step.
        assertEquals(1, freeRowMoveTarget(keys, addons, 0, 1))
        assertEquals(0, freeRowMoveTarget(keys, addons, 1, -1))
        // Next to an addon block: past all of it.
        assertEquals(3, freeRowMoveTarget(keys, addons, 1, 1))
        assertEquals(2, freeRowMoveTarget(keys, addons, 4, -1))
        assertEquals(5, freeRowMoveTarget(keys, addons, 4, 1))
        assertNull(freeRowMoveTarget(keys, addons, 0, -1))
    }
}
