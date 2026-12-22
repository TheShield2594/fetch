package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Home's rows in one order: built-in rows, lists, catalogs, and the ones pinned to the top. */
class HomeSectionsKitTest {
    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog"],"types":["movie"],
        "catalogs":[{"type":"movie","id":"one","name":"One"},{"type":"movie","id":"two","name":"Two"}]}"""

    @Test
    fun `lists go ahead of the catalogs - and a pinned catalog goes first`() {
        val scope = TestScope()
        val kit = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(200, manifest) }), scope, MemoryFiles(), MemorySecrets(),
            HttpTransport { error("offline") }, "Apple TV"
        )
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        val list = CatalogRow(CatalogSummary("trakt", "movie", "watchlist", "Watchlist"), "Watchlist", emptyList())
        val one = CatalogRow(CatalogSummary("org.example", "movie", "one", "One"), "One", emptyList())
        val two = CatalogRow(CatalogSummary("org.example", "movie", "two", "Two"), "Two", emptyList())
        fun order() = kit.homeSections(listOf(list, one, two), emptyList()).map { it.row?.title ?: it.key }
        val builtIn = listOf(HomeSectionKeys.LIVE_NOW, HomeSectionKeys.WATCHLIST, HomeSectionKeys.NEW_EPISODES)
        assertEquals(builtIn + listOf(HomeSectionKeys.SUGGESTIONS, "Watchlist", "One", "Two"), order())

        assertTrue(kit.canPinHomeRow(two.catalog))
        assertFalse(kit.canPinHomeRow(list.catalog))
        kit.toggleHomeRowPin(kit.homeRowKeyOf(two.catalog)) { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.isHomeRowPinned(two.catalog))
        assertEquals(listOf("Two") + builtIn + listOf(HomeSectionKeys.SUGGESTIONS, "Watchlist", "One"), order())
    }
}
