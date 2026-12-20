package com.fetch.tv.data.collections

import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.CollectionFolder
import com.fetch.tv.domain.model.CollectionSource
import com.fetch.tv.domain.model.PosterShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * Edits to a profile's collections in the format the website stores them (the Android TV's
 * `collections` JSON), made on that JSON so whatever a newer app wrote that this one doesn't
 * know stays as it was. Each edit names collections and folders by id, so it applies as well
 * to a copy another device has changed meanwhile: saving retries it on the website's latest.
 * An edit of something no longer there changes nothing.
 */
object CollectionEdits {

    fun addCollection(collections: JsonArray, id: String, title: String): JsonArray =
        JsonArray(collections + encodeCollection(Collection(id = id, title = title.trim())))

    fun renameCollection(collections: JsonArray, id: String, title: String): JsonArray =
        editCollection(collections, id) { it.with("title", JsonPrimitive(title.trim())) }

    fun setPinned(collections: JsonArray, id: String, pinned: Boolean): JsonArray =
        editCollection(collections, id) { it.with("pinToTop", JsonPrimitive(pinned)) }

    fun deleteCollection(collections: JsonArray, id: String): JsonArray =
        JsonArray(collections.filterNot { it.id() == id })

    /** Moves collection [id] [by] places (negative: up), within the list. */
    fun moveCollection(collections: JsonArray, id: String, by: Int): JsonArray = JsonArray(moved(collections, by) { it.id() == id })

    fun addFolder(collections: JsonArray, collectionId: String, folder: CollectionFolder): JsonArray =
        editCollection(collections, collectionId) { collection ->
            collection.with("folders", JsonArray(collection.folders() + encodeFolder(folder)))
        }

    fun deleteFolder(collections: JsonArray, collectionId: String, folderId: String): JsonArray =
        editCollection(collections, collectionId) { collection ->
            collection.with("folders", JsonArray(collection.folders().filterNot { it.id() == folderId }))
        }

    fun moveFolder(collections: JsonArray, collectionId: String, folderId: String, by: Int): JsonArray =
        editCollection(collections, collectionId) { collection ->
            collection.with("folders", JsonArray(moved(collection.folders(), by) { it.id() == folderId }))
        }

    /** A folder's title, emoji, tile shape and whether its title shows under the tile. */
    fun editFolder(
        collections: JsonArray,
        collectionId: String,
        folderId: String,
        title: String,
        emoji: String?,
        shape: PosterShape,
        hideTitle: Boolean
    ): JsonArray = editFolderJson(collections, collectionId, folderId) { folder ->
        folder.with("title", JsonPrimitive(title.trim()))
            .with("coverEmoji", emoji?.trim()?.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive))
            .with("tileShape", JsonPrimitive(shape.name))
            .with("hideTitle", JsonPrimitive(hideTitle))
    }

    fun addSource(collections: JsonArray, collectionId: String, folderId: String, source: CollectionSource): JsonArray =
        editSources(collections, collectionId, folderId) { it + source }

    fun removeSource(collections: JsonArray, collectionId: String, folderId: String, index: Int): JsonArray =
        editSources(collections, collectionId, folderId) { sources -> sources.filterIndexed { i, _ -> i != index } }

    fun moveSource(collections: JsonArray, collectionId: String, folderId: String, index: Int, by: Int): JsonArray =
        editSources(collections, collectionId, folderId) { sources ->
            val target = (index + by).coerceIn(0, sources.lastIndex.coerceAtLeast(0))
            if (index !in sources.indices || target == index) sources
            else sources.toMutableList().apply { add(target, removeAt(index)) }
        }

    // --- JSON ---

    private fun JsonElement.id(): String? = (this as? JsonObject)?.get("id")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

    private fun JsonObject.folders(): List<JsonElement> = (this["folders"] as? JsonArray).orEmpty()

    private fun JsonObject.with(key: String, value: JsonElement?): JsonObject =
        JsonObject(if (value == null) this - key else this + (key to value))

    private fun editCollection(collections: JsonArray, id: String, edit: (JsonObject) -> JsonObject): JsonArray =
        JsonArray(collections.map { element -> if (element is JsonObject && element.id() == id) edit(element) else element })

    private fun editFolderJson(collections: JsonArray, collectionId: String, folderId: String, edit: (JsonObject) -> JsonObject): JsonArray =
        editCollection(collections, collectionId) { collection ->
            collection.with("folders", JsonArray(collection.folders().map { f -> if (f is JsonObject && f.id() == folderId) edit(f) else f }))
        }

    /**
     * A folder's sources, read and written through [CollectionsCodec] (which keeps `sources`
     * and the older `catalogSources` in step); the folder's other keys stay as they were.
     */
    private fun editSources(
        collections: JsonArray,
        collectionId: String,
        folderId: String,
        edit: (List<CollectionSource>) -> List<CollectionSource>
    ): JsonArray = editFolderJson(collections, collectionId, folderId) { folder ->
        val parsed = CollectionsCodec.parse(JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("_"), "folders" to JsonArray(listOf(folder)))))))
            .firstOrNull()?.folders?.firstOrNull() ?: return@editFolderJson folder
        val encoded = encodeFolder(parsed.copy(sources = edit(parsed.sources)))
        folder.with("sources", encoded["sources"]).with("catalogSources", encoded["catalogSources"])
    }

    private fun encodeCollection(collection: Collection): JsonObject =
        (CollectionsCodec.encodeElement(listOf(collection)) as JsonArray).first() as JsonObject

    private fun encodeFolder(folder: CollectionFolder): JsonObject =
        encodeCollection(Collection(id = "_", title = "", folders = listOf(folder))).folders().first() as JsonObject

    private fun <T> moved(items: List<T>, by: Int, pick: (T) -> Boolean): List<T> {
        val index = items.indexOfFirst(pick)
        if (index < 0) return items
        val target = (index + by).coerceIn(0, items.lastIndex)
        if (target == index) return items
        return items.toMutableList().apply { add(target, removeAt(index)) }
    }
}
