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

    /**
     * A folder's title, emoji, tile shape and whether its title shows under the tile; null
     * leaves that field as it is (so a change here doesn't undo another device's change to
     * another field). An empty [emoji] removes it.
     */
    fun editFolder(
        collections: JsonArray,
        collectionId: String,
        folderId: String,
        title: String? = null,
        emoji: String? = null,
        shape: PosterShape? = null,
        hideTitle: Boolean? = null
    ): JsonArray = editFolderJson(collections, collectionId, folderId) { folder ->
        var edited = folder
        title?.trim()?.takeIf { it.isNotEmpty() }?.let { edited = edited.with("title", JsonPrimitive(it)) }
        emoji?.let { edited = edited.with("coverEmoji", it.trim().takeIf(String::isNotEmpty)?.let(::JsonPrimitive)) }
        shape?.let { edited = edited.with("tileShape", JsonPrimitive(it.name)) }
        hideTitle?.let { edited = edited.with("hideTitle", JsonPrimitive(it)) }
        edited
    }

    fun addSource(collections: JsonArray, collectionId: String, folderId: String, source: CollectionSource): JsonArray =
        editSources(collections, collectionId, folderId) { it + encodeSource(source) }

    /** Removes the source named [key] (from [sourceKeys]). */
    fun removeSource(collections: JsonArray, collectionId: String, folderId: String, key: String): JsonArray =
        editSources(collections, collectionId, folderId) { sources ->
            val index = indexOf(sources, key)
            if (index < 0) sources else sources.filterIndexed { i, _ -> i != index }
        }

    /** Moves the source named [key] (from [sourceKeys]) [by] places (negative: up). */
    fun moveSource(collections: JsonArray, collectionId: String, folderId: String, key: String, by: Int): JsonArray =
        editSources(collections, collectionId, folderId) { sources ->
            val index = indexOf(sources, key)
            if (index < 0) sources else moved(sources, index, by)
        }

    /**
     * What a source is, whatever its place in the folder: an edit names a source by this, so
     * it changes the same source after another device adds or moves others.
     */
    fun sourceKey(source: CollectionSource): String = fieldsKey(encodeSource(source))

    /**
     * Each of a folder's sources' names for an edit: its [sourceKey], with "|#2", "|#3"… on a
     * second and later copy of the same source, so an edit to a copy changes that copy.
     */
    fun sourceKeys(sources: List<CollectionSource>): List<String> {
        val seen = mutableMapOf<String, Int>()
        return sources.map { source ->
            val key = sourceKey(source)
            val count = (seen[key] ?: 0) + 1
            seen[key] = count
            if (count == 1) key else "$key|#$count"
        }
    }

    /** Where the source named [key] (from [sourceKeys]) is in [sources], or -1. */
    private fun indexOf(sources: List<JsonElement>, key: String): Int {
        // A raw key ends in an address or nothing, never "|#": the suffix can't be mistaken.
        val copy = COPY.find(key)
        val base = copy?.let { key.substring(0, it.range.first) } ?: key
        var left = copy?.groupValues?.get(1)?.toIntOrNull() ?: 1
        sources.forEachIndexed { i, source ->
            if (rawSourceKey(source) == base && --left == 0) return i
        }
        return -1
    }

    /** [sourceKey] of a source as the website stores it, which may hold keys this app doesn't know. */
    fun rawSourceKey(source: JsonElement): String {
        val folder = JsonObject(mapOf("id" to JsonPrimitive("_"), "title" to JsonPrimitive(""), "sources" to JsonArray(listOf(source))))
        val parsed = runCatching {
            CollectionsCodec.parse(JsonArray(listOf(JsonObject(mapOf("id" to JsonPrimitive("_"), "folders" to JsonArray(listOf(folder)))))))
                .firstOrNull()?.folders?.firstOrNull()?.sources?.singleOrNull()
        }.getOrNull()
        return parsed?.let(::sourceKey) ?: fieldsKey(source)
    }

    /** A web address as one key: its scheme and host in lower case, its path and query as written. */
    private fun addressKey(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme != "https" && scheme != "http") return ""
        val rest = trimmed.substringAfter("://")
        val hostEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        return "$scheme://" + rest.substring(0, hostEnd).lowercase() + rest.substring(hostEnd)
    }

    private fun fieldsKey(source: JsonElement): String {
        val obj = source as? JsonObject ?: return source.toString()
        fun field(key: String) = (obj[key] as? JsonPrimitive)?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.content.orEmpty()
        return listOf(
            field("provider").ifEmpty { "addon" }.lowercase(),
            field("addonId"), field("type"), field("catalogId"), field("genre"),
            field("tmdbSourceType").uppercase(), field("tmdbId"), field("traktListId"), field("listId"),
            field("mediaType").uppercase(),
            // Two copies of one addon at different addresses are different sources.
            addressKey(field("addonUrl"))
        ).joinToString("|")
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
     * A folder's sources as the website stores them, so a source's keys this app doesn't know
     * (and sources it can't read at all) stay as they were. The older `catalogSources` list
     * is kept in step with the addon sources, for apps that read only that.
     */
    private fun editSources(
        collections: JsonArray,
        collectionId: String,
        folderId: String,
        edit: (List<JsonElement>) -> List<JsonElement>
    ): JsonArray = editFolderJson(collections, collectionId, folderId) { folder ->
        val legacy = (folder["catalogSources"] as? JsonArray).orEmpty()
        val sources = (folder["sources"] as? JsonArray)
            ?: legacy.map { if (it is JsonObject && "provider" !in it) JsonObject(mapOf("provider" to JsonPrimitive("addon")) + it) else it }
        val edited = edit(sources)
        if (edited == sources) return@editFolderJson folder
        // Each legacy entry is paired with its source before the edit (the n-th source of a
        // catalog with the n-th entry for it), and stays with that source wherever it goes.
        val unused = legacy.filterIsInstance<JsonObject>().groupByTo(mutableMapOf()) { catalogKey(it) }
            .mapValues { (_, entries) -> ArrayDeque(entries) }
        val paired = sources.map { source -> source to (addonCatalog(source)?.let { unused[catalogKey(it)]?.removeFirstOrNull() }) }
        val taken = BooleanArray(paired.size)
        val catalogSources = edited.mapNotNull { source ->
            val obj = addonCatalog(source) ?: return@mapNotNull null
            // The same source as before the edit (the very element, not an equal one).
            val before = paired.indices.firstOrNull { !taken[it] && paired[it].first === source }
            before?.let { taken[it] = true }
            before?.let { paired[it].second }
                ?: JsonObject(obj.filterKeys { it in setOf("addonId", "type", "catalogId", "genre") })
        }
        folder.with("sources", JsonArray(edited)).with("catalogSources", JsonArray(catalogSources))
    }

    /** [source] when it is an addon catalog the older `catalogSources` list can hold. */
    private fun addonCatalog(source: JsonElement): JsonObject? {
        val obj = source as? JsonObject ?: return null
        if (fieldsKey(obj).substringBefore('|') != "addon") return null
        if (listOf("addonId", "type", "catalogId").any { (obj[it] as? JsonPrimitive)?.content.isNullOrEmpty() }) return null
        return obj
    }

    private fun catalogKey(source: JsonObject): String =
        listOf("addonId", "type", "catalogId", "genre").joinToString("|") { key ->
            (source[key] as? JsonPrimitive)?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.content.orEmpty()
        }

    private fun encodeSource(source: CollectionSource): JsonElement =
        (encodeFolder(CollectionFolder(id = "_", title = "", sources = listOf(source)))["sources"] as JsonArray).first()

    private fun encodeCollection(collection: Collection): JsonObject =
        (CollectionsCodec.encodeElement(listOf(collection)) as JsonArray).first() as JsonObject

    private fun encodeFolder(folder: CollectionFolder): JsonObject =
        encodeCollection(Collection(id = "_", title = "", folders = listOf(folder))).folders().first() as JsonObject

    private val COPY = Regex("""\|#(\d+)$""")

    private fun <T> moved(items: List<T>, by: Int, pick: (T) -> Boolean): List<T> {
        val index = items.indexOfFirst(pick)
        if (index < 0) return items
        return moved(items, index, by)
    }

    private fun <T> moved(items: List<T>, index: Int, by: Int): List<T> {
        val target = (index + by).coerceIn(0, items.lastIndex)
        if (target == index) return items
        return items.toMutableList().apply { add(target, removeAt(index)) }
    }
}
