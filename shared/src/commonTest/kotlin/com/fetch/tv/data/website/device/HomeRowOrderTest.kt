package com.fetch.tv.data.website.device

import com.fetch.tv.data.website.api.WebsiteHomeRow
import com.fetch.tv.data.website.device.HomeRowOrder.Row
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeRowOrderTest {
    private val a1 = Row.catalog("a", "movie", "1")
    private val a2 = Row.catalog("a", "Series", "2")
    private val b1 = Row.catalog("b", "movie", "1")
    private val folder = Row.collection("x y")
    private val live = Row.builtIn(DeviceHomeRows.LIVE_NOW)
    private val watchlist = Row.builtIn(DeviceHomeRows.WATCHLIST)
    private val newEpisodes = Row.builtIn(DeviceHomeRows.NEW_EPISODES)
    private val catalogs = listOf(a1, a2, b1)

    private fun layout(vararg rows: Row) = rows.map { WebsiteHomeRow(it.key) }
    private fun order(layout: List<WebsiteHomeRow>, follow: Boolean = false) = HomeRowOrder.arranged(catalogs, listOf(folder), layout, follow)

    @Test
    fun pinKeysAreTheAndroidTvsRowKeys() {
        assertEquals("a_series_2", a2.pinKey)
        assertEquals("collection_x y", folder.pinKey)
        assertEquals("builtin_live_now", live.pinKey)
    }

    @Test
    fun aNewHomeHasBuiltInRowsThenCatalogsThenFolders() {
        assertEquals(listOf(live, watchlist, newEpisodes, a1, a2, b1, folder), order(emptyList()))
        assertEquals(listOf(live, watchlist, newEpisodes, a1, a2, b1, folder), order(emptyList(), follow = true))
    }

    @Test
    fun theLayoutPlacesEveryKindOfRowAndABuiltInRowNobodyPlacedStaysFirst() {
        val saved = listOf(WebsiteHomeRow(live.key, placed = false)) + layout(b1, watchlist, folder, a1)
        assertEquals(listOf(live, newEpisodes, b1, watchlist, folder, a1, a2), order(saved))
    }

    @Test
    fun followingTheAddonsKeepsTheirCatalogsTogether() {
        assertEquals(
            listOf(live, newEpisodes, a1, a2, folder, b1, watchlist),
            order(layout(a1, folder, a2, b1, watchlist), follow = true)
        )
    }

    @Test
    fun pinsComeFirstInPinOrderAndSkipRowsThatAreGone() {
        assertEquals(
            listOf(b1, folder, live, watchlist, newEpisodes, a1, a2),
            HomeRowOrder.withPins(order(emptyList()), listOf("gone_movie_9", b1.pinKey, folder.pinKey))
        )
    }

    @Test
    fun aRowMovesPastItsNeighbourAndPinnedRowsKeepTheirSlots() {
        val rows = listOf(a1, a2, b1, folder)
        assertEquals(listOf(a1, a2, folder, b1), HomeRowOrder.moved(rows, folder.key, -1, emptySet(), false))
        assertEquals(listOf(b1, a2, a1, folder), HomeRowOrder.moved(rows, a1.key, 1, setOf(a2.key), false))
        assertNull(HomeRowOrder.moved(rows, a1.key, -1, emptySet(), false))
        assertNull(HomeRowOrder.moved(rows, a2.key, 1, setOf(a2.key), false))
    }

    @Test
    fun followingTheAddonsAFolderPassesAWholeAddonAndCatalogsStay() {
        val rows = listOf(watchlist, folder, a1, a2, b1)
        assertEquals(listOf(watchlist, a1, a2, folder, b1), HomeRowOrder.moved(rows, folder.key, 1, emptySet(), true))
        assertEquals(listOf(folder, watchlist, a1, a2, b1), HomeRowOrder.moved(rows, folder.key, -1, emptySet(), true))
        assertNull(HomeRowOrder.moved(rows, a1.key, 1, emptySet(), true))
    }

    @Test
    fun aSavedOrderKeepsTheWebsitesOwnRowsWhereTheyAre() {
        val saved = listOf(
            WebsiteHomeRow("builtin:continue_watching", source = "builtin"),
            WebsiteHomeRow(watchlist.key, defaultTitle = "Watchlist", title = "Watchlist", placed = false),
            WebsiteHomeRow(a1.key, title = "Films", defaultTitle = "Popular"),
            WebsiteHomeRow("list:1"),
            WebsiteHomeRow(b1.key, hidden = true)
        )
        val rows = HomeRowOrder.arranged(listOf(a1, b1), emptyList(), saved, false)
        assertEquals(listOf(live, watchlist, newEpisodes, a1, b1), rows)
        val moved = HomeRowOrder.withOrder(saved, HomeRowOrder.moved(rows, b1.key, -1, emptySet(), false)!!)
        assertEquals(
            listOf(
                WebsiteHomeRow("builtin:continue_watching"),
                WebsiteHomeRow(live.key), WebsiteHomeRow(watchlist.key), WebsiteHomeRow(newEpisodes.key),
                WebsiteHomeRow(b1.key, hidden = true),
                WebsiteHomeRow("list:1"),
                WebsiteHomeRow(a1.key, title = "Films")
            ),
            moved
        )
    }
}
