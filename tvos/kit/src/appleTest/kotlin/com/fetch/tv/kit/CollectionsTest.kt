package com.fetch.tv.kit

import com.fetch.tv.data.collections.CollectionsCodec
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.CollectionFolder
import com.fetch.tv.domain.model.FetchListCollectionSource
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbCollectionSource
import com.fetch.tv.domain.model.TmdbCollectionSourceType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CollectionsTest {

    private val twoSources = CollectionFolder(
        id = "f1",
        title = "Favourites",
        coverImageUrl = "https://example.com/cover.jpg",
        tileShape = PosterShape.LANDSCAPE,
        sources = listOf(
            FetchListCollectionSource("l1", "Weekend"),
            TmdbCollectionSource(TmdbCollectionSourceType.NETWORK, "HBO", 49)
        )
    )

    @Test
    fun `a folder with several sources gets an All tab first - unless the collection drops it`() {
        val collection = Collection("c1", "Mine", folders = listOf(twoSources))
        assertEquals(listOf(-1 to "All", 0 to "Weekend", 1 to "HBO"), folderTabs(collection, twoSources, emptyList()).map { it.index to it.label })
        val noAll = collection.copy(showAllTab = false)
        assertEquals(listOf(0, 1), folderTabs(noAll, twoSources, emptyList()).map { it.index })
        val single = twoSources.copy(sources = twoSources.sources.take(1))
        assertEquals(listOf(0), folderTabs(collection, single, emptyList()).map { it.index })
    }

    @Test
    fun `pinned collections come first - the rest keep the website's order`() {
        val ordered = orderCollections(listOf(Collection("a", "A"), Collection("b", "B", pinToTop = true), Collection("c", "C")))
        assertEquals(listOf("b", "a", "c"), ordered.map { it.id })
    }

    @Test
    fun `the website's collections read into folder tiles`() {
        val json = CollectionsCodec.encodeElement(listOf(Collection("c1", "Mine", folders = listOf(twoSources))))
        val summary = CollectionsCodec.parse(json).single().toSummary()
        val folder = summary.folders.single()
        assertEquals("c1", folder.collectionId)
        assertEquals("landscape", folder.shape)
        assertEquals("https://example.com/cover.jpg", folder.cover)
    }

    @Test
    fun `an addon's manifest URL and its base are the same address`() {
        val base = addonAddress("https://Addon.example.com/abc/")
        assertEquals(base, addonAddress("https://addon.example.com/abc/manifest.json"))
        assertEquals(base, addonAddress(" https://addon.example.com/abc "))
        assertNotEquals(base, addonAddress("https://addon.example.com/other/manifest.json"))
    }
}
