package com.fetch.tv.core.sync

import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.AddonResource
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCatalogSyncSupportTest {

    @Test
    fun `manifest case is synced while old order disabled flags and titles survive`() {
        val addon = testAddon(
            id = "aio-metadata",
            baseUrl = "https://example.com/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(type = ContentType.MOVIE, id = "movies", name = "Movies"),
                CatalogDescriptor(type = ContentType.SERIES, rawType = "Series", id = "series-list", name = "Series")
            )
        )
        val oldKey = "aio-metadata_series_series-list"
        val payload = buildHomeCatalogSyncPayload(
            addons = listOf(addon),
            collections = emptyList(),
            localState = LocalHomeCatalogSettingsState(
                orderKeys = listOf(oldKey),
                disabledKeys = setOf(oldKey),
                customTitles = mapOf(oldKey to "My shows")
            )
        )

        assertEquals("series-list", payload.catalogItems.first().catalogId)
        assertEquals("Series", payload.catalogItems.first().type)
        assertEquals("My shows", payload.catalogItems.first().customTitle)
        assertFalse(payload.catalogItems.first().enabled)
        assertEquals(oldKey, homeCatalogKey("aio-metadata", "Series", "series-list"))
        assertEquals(
            homeLegacyDisabledCatalogKey(addon.baseUrl, "series", "series-list", "Series"),
            homeLegacyDisabledCatalogKey(addon.baseUrl, "Series", "series-list", "Series")
        )
    }

    @Test
    fun `build payload keeps disabled catalog when only legacy disable key exists`() {
        val addon = testAddon(
            id = "com.test.addon",
            baseUrl = "https://example.com/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(
                    type = ContentType.MOVIE,
                    id = "top",
                    name = "Top",
                    showInHome = true,
                    hasExplicitShowInHome = true
                )
            )
        )

        val payload = buildHomeCatalogSyncPayload(
            addons = listOf(addon),
            collections = emptyList(),
            localState = LocalHomeCatalogSettingsState(
                disabledKeys = setOf(
                    homeLegacyDisabledCatalogKey(
                        addonBaseUrl = addon.baseUrl,
                        type = "movie",
                        catalogId = "top",
                        catalogName = "Top"
                    )
                )
            )
        )

        assertEquals(1, payload.catalogItems.size)
        assertEquals("com.test.addon", payload.catalogItems.single().addonId)
        assertFalse(payload.catalogItems.single().enabled)
    }

    @Test
    fun `build payload includes all visible catalogs even when saved order is empty`() {
        val firstAddon = testAddon(
            id = "com.test.first",
            baseUrl = "https://first.example/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(
                    type = ContentType.MOVIE,
                    id = "top",
                    name = "Top",
                    showInHome = true,
                    hasExplicitShowInHome = true
                )
            )
        )
        val secondAddon = testAddon(
            id = "com.test.second",
            baseUrl = "https://second.example/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(
                    type = ContentType.SERIES,
                    id = "latest",
                    name = "Latest",
                    showInHome = true,
                    hasExplicitShowInHome = true
                )
            )
        )

        val payload = buildHomeCatalogSyncPayload(
            addons = listOf(firstAddon, secondAddon),
            collections = emptyList(),
            localState = LocalHomeCatalogSettingsState()
        )

        assertEquals(
            listOf(
                homeCatalogKey("com.test.first", "movie", "top"),
                homeCatalogKey("com.test.second", "series", "latest")
            ),
            payload.catalogItems.map { homeCatalogKey(it.addonId, it.type, it.catalogId) }
        )
        assertTrue(payload.catalogItems.all { it.enabled })
    }

    @Test
    fun `build payload carries hide unreleased content setting`() {
        val payload = buildHomeCatalogSyncPayload(
            addons = emptyList(),
            collections = emptyList(),
            localState = LocalHomeCatalogSettingsState(hideUnreleasedContent = true)
        )

        assertTrue(payload.hideUnreleasedContent)
        assertEquals(emptyList<SyncCatalogItem>(), payload.catalogItems)
    }

    @Test
    fun `build payload excludes catalogs from disabled addons`() {
        val addon = testAddon(
            id = "com.test.disabled",
            baseUrl = "https://disabled.example/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(
                    type = ContentType.MOVIE,
                    id = "top",
                    name = "Top",
                    showInHome = true,
                    hasExplicitShowInHome = true
                )
            )
        ).copy(enabled = false)

        val payload = buildHomeCatalogSyncPayload(
            addons = listOf(addon),
            collections = emptyList(),
            localState = LocalHomeCatalogSettingsState()
        )

        assertEquals(emptyList<SyncCatalogItem>(), payload.catalogItems)
    }

    @Test
    fun `build payload appends collections after catalogs and preserves disabled collections`() {
        val addon = testAddon(
            id = "com.test.addon",
            baseUrl = "https://example.com/manifest.json",
            catalogs = listOf(
                CatalogDescriptor(
                    type = ContentType.MOVIE,
                    id = "top",
                    name = "Top",
                    showInHome = true,
                    hasExplicitShowInHome = true
                )
            )
        )
        val collection = Collection(id = "col-1", title = "Favorites")

        val payload = buildHomeCatalogSyncPayload(
            addons = listOf(addon),
            collections = listOf(collection),
            localState = LocalHomeCatalogSettingsState(
                disabledKeys = setOf(homeCollectionKey("col-1"))
            )
        )

        assertEquals(2, payload.catalogItems.size)
        assertTrue(payload.catalogItems.last().isCollection)
        assertEquals("col-1", payload.catalogItems.last().collectionId)
        assertFalse(payload.catalogItems.last().enabled)
    }

    private fun testAddon(
        id: String,
        baseUrl: String,
        catalogs: List<CatalogDescriptor>
    ): Addon {
        return Addon(
            id = id,
            name = id,
            displayName = id,
            version = "1.0.0",
            description = null,
            logo = null,
            baseUrl = baseUrl,
            catalogs = catalogs,
            types = listOf(ContentType.MOVIE, ContentType.SERIES),
            resources = listOf(AddonResource(name = "catalog", types = emptyList(), idPrefixes = null))
        )
    }

    /** What the payload says beyond the built-in rows, which are always in it. */
    private val SyncHomeCatalogPayload.catalogItems: List<SyncCatalogItem>
        get() = items.filter { it.builtIn.isEmpty() }

    @Test
    fun `built-in rows go where Home has them, on or off`() {
        val payload = buildHomeCatalogSyncPayload(
            addons = emptyList(),
            collections = listOf(Collection(id = "c1", title = "Mine")),
            localState = LocalHomeCatalogSettingsState(
                orderKeys = listOf("collection_c1", "builtin_live_now"),
                disabledKeys = setOf("builtin_live_now")
            )
        )
        assertEquals(
            listOf("builtin_watchlist" to true, "builtin_new_episodes" to true, "collection_c1" to true, "builtin_live_now" to false),
            payload.items.map { it.homeKey to it.enabled }
        )
        assertTrue(payload.hasOwnRows)
        assertFalse(buildHomeCatalogSyncPayload(emptyList(), emptyList(), LocalHomeCatalogSettingsState()).hasOwnRows)
    }
}
