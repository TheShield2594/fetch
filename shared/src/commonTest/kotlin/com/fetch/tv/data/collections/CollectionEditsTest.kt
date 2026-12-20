package com.fetch.tv.data.collections

import com.fetch.tv.domain.model.AddonCatalogCollectionSource
import com.fetch.tv.domain.model.CollectionFolder
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.TmdbCollectionSort
import com.fetch.tv.domain.model.TmdbCollectionSource
import com.fetch.tv.domain.model.TmdbCollectionSourceType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CollectionEditsTest {

    private val stored = Json.parseToJsonElement(
        """[
          {"id":"a","title":"Movies","pinToTop":false,"futureKey":7,"folders":[
            {"id":"f1","title":"Marvel","tileShape":"POSTER","futureFolderKey":"x",
             "sources":[{"provider":"addon","addonId":"cinemeta","type":"movie","catalogId":"top"}],
             "catalogSources":[{"addonId":"cinemeta","type":"movie","catalogId":"top"}]},
            {"id":"f2","title":"DC"}]},
          {"id":"b","title":"Shows","folders":[]}
        ]"""
    ) as JsonArray

    private fun JsonArray.ids() = map { it.jsonObject["id"].toString().trim('"') }
    private fun JsonArray.collection(id: String) = first { it.jsonObject["id"] == JsonPrimitive(id) }.jsonObject
    private fun JsonObject.folders() = this["folders"] as JsonArray

    @Test
    fun `collections are added, renamed, pinned, moved and deleted, keeping keys this app doesn't know`() {
        var edited = CollectionEdits.addCollection(stored, "c", " Kids ")
        assertEquals(listOf("a", "b", "c"), edited.ids())
        assertEquals(JsonPrimitive("Kids"), edited.collection("c")["title"])

        edited = CollectionEdits.renameCollection(edited, "a", "Films")
        edited = CollectionEdits.setPinned(edited, "a", true)
        assertEquals(JsonPrimitive("Films"), edited.collection("a")["title"])
        assertEquals(JsonPrimitive(true), edited.collection("a")["pinToTop"])
        assertEquals(JsonPrimitive(7), edited.collection("a")["futureKey"])

        assertEquals(listOf("b", "a", "c"), CollectionEdits.moveCollection(edited, "a", 1).ids())
        assertEquals(listOf("c", "a", "b"), CollectionEdits.moveCollection(edited, "c", -5).ids())
        assertEquals(listOf("a", "c"), CollectionEdits.deleteCollection(edited, "b").ids())
        // Something gone meanwhile: nothing changes.
        assertEquals(edited, CollectionEdits.renameCollection(edited, "gone", "x"))
    }

    @Test
    fun `folders are added, edited, moved and deleted`() {
        var edited = CollectionEdits.addFolder(stored, "a", CollectionFolder(id = "f3", title = "New", tileShape = PosterShape.LANDSCAPE))
        assertEquals(listOf("f1", "f2", "f3"), edited.collection("a").folders().ids())
        assertEquals(JsonPrimitive("LANDSCAPE"), edited.collection("a").folders()[2].jsonObject["tileShape"])

        edited = CollectionEdits.editFolder(edited, "a", "f1", "Marvel Studios", " 🦸 ", PosterShape.SQUARE, hideTitle = true)
        val folder = edited.collection("a").folders()[0].jsonObject
        assertEquals(JsonPrimitive("Marvel Studios"), folder["title"])
        assertEquals(JsonPrimitive("🦸"), folder["coverEmoji"])
        assertEquals(JsonPrimitive("SQUARE"), folder["tileShape"])
        assertEquals(JsonPrimitive("x"), folder["futureFolderKey"])
        assertNull(CollectionEdits.editFolder(edited, "a", "f1", "M", "", PosterShape.SQUARE, false).collection("a").folders()[0].jsonObject["coverEmoji"])

        assertEquals(listOf("f2", "f1", "f3"), CollectionEdits.moveFolder(edited, "a", "f1", 1).collection("a").folders().ids())
        assertEquals(listOf("f1", "f3"), CollectionEdits.deleteFolder(edited, "a", "f2").collection("a").folders().ids())
    }

    @Test
    fun `a folder's sources are added, moved and removed in both of the formats the apps read`() {
        val tmdb = TmdbCollectionSource(TmdbCollectionSourceType.COLLECTION, "Star Wars", tmdbId = 10, sortBy = TmdbCollectionSort.ORIGINAL.value)
        var edited = CollectionEdits.addSource(stored, "a", "f1", tmdb)
        val folder = CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first()
        assertEquals(2, folder.sources.size)
        assertEquals(tmdb, folder.sources[1])
        assertEquals(JsonPrimitive("x"), edited.collection("a").folders()[0].jsonObject["futureFolderKey"])

        edited = CollectionEdits.moveSource(edited, "a", "f1", 1, -1)
        assertEquals(tmdb, CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first().sources[0])

        edited = CollectionEdits.removeSource(edited, "a", "f1", 1)
        val left = CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first()
        assertEquals(listOf(tmdb), left.sources)
        // The older catalogSources key no longer names the removed addon catalog.
        assertEquals(JsonArray(emptyList()), edited.collection("a").folders()[0].jsonObject["catalogSources"])

        val addon = AddonCatalogCollectionSource("cinemeta", "series", "top", addonUrl = "https://cinemeta/manifest.json")
        val withAddon = CollectionEdits.addSource(edited, "a", "f2", addon)
        assertEquals(listOf(addon), CollectionsCodec.parse(withAddon).first { it.id == "a" }.folders[1].sources)
    }
}
