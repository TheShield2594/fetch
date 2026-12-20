package com.fetch.tv.core.addon

import kotlin.test.Test
import kotlin.test.assertEquals

class MetaAddonOrderTest {
    private val addons = listOf("cinemeta", "tmdb-meta", "catalog-addon")

    @Test
    fun preferringExternalMetaAsksTheAddonsInTheirOwnOrder() {
        assertEquals(addons, MetaAddonOrder.order(addons, { it }, originId = "catalog-addon", preferExternal = true))
    }

    @Test
    fun otherwiseTheCatalogsOwnAddonIsAskedFirst() {
        assertEquals(
            listOf("catalog-addon", "cinemeta", "tmdb-meta"),
            MetaAddonOrder.order(addons, { it }, originId = "catalog-addon", preferExternal = false)
        )
    }

    @Test
    fun aTitleWithNoKnownCatalogKeepsTheAddonsOrder() {
        assertEquals(addons, MetaAddonOrder.order(addons, { it }, originId = null, preferExternal = false))
        assertEquals(addons, MetaAddonOrder.order(addons, { it }, originId = "gone", preferExternal = false))
    }
}
