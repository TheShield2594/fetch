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
import kotlin.test.assertTrue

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
    fun `collections are added renamed pinned moved and deleted keeping keys this app doesn't know`() {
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
    fun `folders are added edited moved and deleted`() {
        var edited = CollectionEdits.addFolder(stored, "a", CollectionFolder(id = "f3", title = "New", tileShape = PosterShape.LANDSCAPE))
        assertEquals(listOf("f1", "f2", "f3"), edited.collection("a").folders().ids())
        assertEquals(JsonPrimitive("LANDSCAPE"), edited.collection("a").folders()[2].jsonObject["tileShape"])

        edited = CollectionEdits.editFolder(edited, "a", "f1", "Marvel Studios", " 🦸 ", PosterShape.SQUARE, hideTitle = true)
        val folder = edited.collection("a").folders()[0].jsonObject
        assertEquals(JsonPrimitive("Marvel Studios"), folder["title"])
        assertEquals(JsonPrimitive("🦸"), folder["coverEmoji"])
        assertEquals(JsonPrimitive("SQUARE"), folder["tileShape"])
        assertEquals(JsonPrimitive("x"), folder["futureFolderKey"])
        assertNull(CollectionEdits.editFolder(edited, "a", "f1", emoji = "").collection("a").folders()[0].jsonObject["coverEmoji"])

        // Changing one field leaves the others as another device last saved them.
        val renamedElsewhere = CollectionEdits.editFolder(edited, "a", "f1", title = "Renamed elsewhere")
        val shaped = CollectionEdits.editFolder(renamedElsewhere, "a", "f1", shape = PosterShape.POSTER).collection("a").folders()[0].jsonObject
        assertEquals(JsonPrimitive("Renamed elsewhere"), shaped["title"])
        assertEquals(JsonPrimitive("POSTER"), shaped["tileShape"])
        assertEquals(JsonPrimitive(true), shaped["hideTitle"])

        assertEquals(listOf("f2", "f1", "f3"), CollectionEdits.moveFolder(edited, "a", "f1", 1).collection("a").folders().ids())
        assertEquals(listOf("f1", "f3"), CollectionEdits.deleteFolder(edited, "a", "f2").collection("a").folders().ids())
    }

    @Test
    fun `a folder's sources are added moved and removed in both of the formats the apps read`() {
        val tmdb = TmdbCollectionSource(TmdbCollectionSourceType.COLLECTION, "Star Wars", tmdbId = 10, sortBy = TmdbCollectionSort.ORIGINAL.value)
        var edited = CollectionEdits.addSource(stored, "a", "f1", tmdb)
        val folder = CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first()
        assertEquals(2, folder.sources.size)
        assertEquals(tmdb, folder.sources[1])
        assertEquals(JsonPrimitive("x"), edited.collection("a").folders()[0].jsonObject["futureFolderKey"])

        edited = CollectionEdits.moveSource(edited, "a", "f1", CollectionEdits.sourceKey(tmdb), -1)
        assertEquals(tmdb, CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first().sources[0])

        val cinemeta = AddonCatalogCollectionSource("cinemeta", "movie", "top")
        edited = CollectionEdits.removeSource(edited, "a", "f1", CollectionEdits.sourceKey(cinemeta))
        val left = CollectionsCodec.parse(edited).first { it.id == "a" }.folders.first()
        assertEquals(listOf(tmdb), left.sources)
        // The older catalogSources key no longer names the removed addon catalog.
        assertEquals(JsonArray(emptyList()), edited.collection("a").folders()[0].jsonObject["catalogSources"])

        val addon = AddonCatalogCollectionSource("cinemeta", "series", "top", addonUrl = "https://cinemeta/manifest.json")
        val withAddon = CollectionEdits.addSource(edited, "a", "f2", addon)
        assertEquals(listOf(addon), CollectionsCodec.parse(withAddon).first { it.id == "a" }.folders[1].sources)
    }

    @Test
    fun `a source is named by what it is so an edit changes it after another device adds one before it`() {
        val shown = AddonCatalogCollectionSource("cinemeta", "movie", "top")
        val other = AddonCatalogCollectionSource("other", "movie", "popular")
        // Another device put a source in front of the one this editor shows.
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","sources":[
              {"provider":"addon","addonId":"other","type":"movie","catalogId":"popular"},
              {"provider":"addon","addonId":"cinemeta","type":"movie","catalogId":"top"}]}]}]"""
        ) as JsonArray
        val removed = CollectionEdits.removeSource(stored, "a", "f1", CollectionEdits.sourceKey(shown))
        assertEquals(listOf(other), CollectionsCodec.parse(removed).first().folders.first().sources)
        // Gone already: nothing changes.
        assertEquals(stored, CollectionEdits.removeSource(stored, "a", "f1", "nothing|like|this"))
    }

    @Test
    fun `source edits keep keys this app doesn't know and sources it can't read`() {
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","sources":[
              {"provider":"addon","addonId":"cinemeta","type":"movie","catalogId":"top","futureSourceKey":1},
              {"provider":"tmdb","tmdbSourceType":"SOMETHING_NEW","tmdbId":5},
              {"provider":"addon","addonId":"x","type":"series","catalogId":"y"}]}]}]"""
        ) as JsonArray
        val readable = CollectionsCodec.parse(stored).first().folders.first().sources
        val removed = CollectionEdits.removeSource(stored, "a", "f1", CollectionEdits.sourceKey(readable[1]))
        val sources = removed.collection("a").folders()[0].jsonObject["sources"] as JsonArray
        assertEquals(2, sources.size)
        assertEquals(JsonPrimitive(1), sources[0].jsonObject["futureSourceKey"])
        assertEquals(JsonPrimitive("SOMETHING_NEW"), sources[1].jsonObject["tmdbSourceType"])
        assertEquals(1, (removed.collection("a").folders()[0].jsonObject["catalogSources"] as JsonArray).size)

        val moved = CollectionEdits.moveSource(stored, "a", "f1", CollectionEdits.sourceKey(readable[0]), 1)
        val movedSources = moved.collection("a").folders()[0].jsonObject["sources"] as JsonArray
        assertEquals(JsonPrimitive("SOMETHING_NEW"), movedSources[0].jsonObject["tmdbSourceType"])
        assertEquals(JsonPrimitive(1), movedSources[1].jsonObject["futureSourceKey"])
    }

    @Test
    fun `one addon at two addresses is two sources`() {
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","sources":[
              {"provider":"addon","addonId":"x","type":"movie","catalogId":"top","addonUrl":"https://one.example"},
              {"provider":"addon","addonId":"x","type":"movie","catalogId":"top","addonUrl":"https://two.example/"}]}]}]"""
        ) as JsonArray
        val readable = CollectionsCodec.parse(stored).first().folders.first().sources
        val removed = CollectionEdits.removeSource(stored, "a", "f1", CollectionEdits.sourceKey(readable[1]))
        assertEquals(listOf(readable[0]), CollectionsCodec.parse(removed).first().folders.first().sources)
    }

    @Test
    fun `two old entries for one catalog keep their own fields after an edit`() {
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","catalogSources":[
              {"addonId":"x","type":"movie","catalogId":"top","note":1},
              {"addonId":"x","type":"movie","catalogId":"top","note":2}]}]}]"""
        ) as JsonArray
        val added = CollectionEdits.addSource(stored, "a", "f1", AddonCatalogCollectionSource("y", "series", "new"))
        val legacy = added.collection("a").folders()[0].jsonObject["catalogSources"] as JsonArray
        assertEquals(listOf(JsonPrimitive(1), JsonPrimitive(2)), legacy.take(2).map { it.jsonObject["note"] })
        assertEquals(3, legacy.size)
    }

    @Test
    fun `an edit to the second copy of a source changes that copy`() {
        val a = AddonCatalogCollectionSource("a", "movie", "top")
        val b = AddonCatalogCollectionSource("b", "movie", "top")
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","sources":[
              {"provider":"addon","addonId":"a","type":"movie","catalogId":"top"},
              {"provider":"addon","addonId":"b","type":"movie","catalogId":"top"},
              {"provider":"addon","addonId":"a","type":"movie","catalogId":"top"}]}]}]"""
        ) as JsonArray
        val keys = CollectionEdits.sourceKeys(listOf(a, b, a))
        assertEquals(3, keys.toSet().size)
        fun sources(json: JsonArray) = CollectionsCodec.parse(json).first().folders.first().sources
        assertEquals(listOf(a, b), sources(CollectionEdits.removeSource(stored, "a", "f1", keys[2])))
        assertEquals(listOf(b, a), sources(CollectionEdits.removeSource(stored, "a", "f1", keys[0])))
        assertEquals(listOf(a, a, b), sources(CollectionEdits.moveSource(stored, "a", "f1", keys[2], -1)))
    }

    @Test
    fun `addresses that differ only in their path's case are two sources`() {
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","sources":[
              {"provider":"addon","addonId":"x","type":"movie","catalogId":"top","addonUrl":"https://Host.example/A"},
              {"provider":"addon","addonId":"x","type":"movie","catalogId":"top","addonUrl":"https://host.example/a"}]}]}]"""
        ) as JsonArray
        val readable = CollectionsCodec.parse(stored).first().folders.first().sources
        val keys = CollectionEdits.sourceKeys(readable)
        assertEquals(keys, keys.distinct())
        assertTrue(keys.none { "|#" in it })
        val removed = CollectionEdits.removeSource(stored, "a", "f1", keys[1])
        assertEquals(listOf(readable[0]), CollectionsCodec.parse(removed).first().folders.first().sources)
    }

    @Test
    fun `old entries stay with their own source when one is removed or moved`() {
        val stored = Json.parseToJsonElement(
            """[{"id":"a","title":"Movies","folders":[{"id":"f1","title":"Marvel","catalogSources":[
              {"addonId":"x","type":"movie","catalogId":"top","note":1},
              {"addonId":"y","type":"movie","catalogId":"new","note":3},
              {"addonId":"x","type":"movie","catalogId":"top","note":2}]}]}]"""
        ) as JsonArray
        val keys = CollectionEdits.sourceKeys(CollectionsCodec.parse(stored).first().folders.first().sources)
        fun notes(json: JsonArray) = (json.collection("a").folders()[0].jsonObject["catalogSources"] as JsonArray)
            .map { it.jsonObject["note"] }
        assertEquals(listOf(JsonPrimitive(3), JsonPrimitive(2)), notes(CollectionEdits.removeSource(stored, "a", "f1", keys[0])))
        assertEquals(listOf(JsonPrimitive(1), JsonPrimitive(3)), notes(CollectionEdits.removeSource(stored, "a", "f1", keys[2])))
        assertEquals(
            listOf(JsonPrimitive(2), JsonPrimitive(1), JsonPrimitive(3)),
            notes(CollectionEdits.moveSource(stored, "a", "f1", keys[2], -2))
        )
    }
}
