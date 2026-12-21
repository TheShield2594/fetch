package com.fetch.tv.data.lists

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A list kept on the device for one profile, for a profile with no Fetch website account, as the
 * Android TV's `LocalList` (core/tracking/LocalLists.kt): an id, a name, a [kind] of `watchlist`,
 * `collection` or `custom`, and its titles with the time each was added. The JSON keys are the
 * Android TV's, so a file written by either reads in the other (unknown keys are ignored).
 */
@Serializable
data class LocalList(
    val id: String,
    val name: String,
    val kind: String = LocalListKind.CUSTOM,
    val description: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val items: List<LocalListItem> = emptyList()
)

/** A title in a [LocalList]: the Android TV's `SavedLibraryItem`, with the fields a list shows. */
@Serializable
data class LocalListItem(
    val id: String,
    val type: String,
    val name: String = "",
    val poster: String? = null,
    val releaseInfo: String? = null,
    val addedAt: Long = 0L
)

object LocalListKind {
    const val WATCHLIST = "watchlist"
    const val COLLECTION = "collection"
    const val CUSTOM = "custom"
}

private const val LOCAL_LIST_KEY_PREFIX = "local:list:"

/** The key a local list has among a profile's lists (`local:list:<id>`), as on the Android TV. */
fun localListKey(listId: String): String = LOCAL_LIST_KEY_PREFIX + listId

fun localListIdFromKey(key: String): String? =
    key.takeIf { it.startsWith(LOCAL_LIST_KEY_PREFIX) }?.removePrefix(LOCAL_LIST_KEY_PREFIX)?.takeIf { it.isNotBlank() }

/**
 * Pure edits of a profile's local lists, as the Android TV's `LocalListsReducer`: the order of
 * the list is the order shown. A change to a list that isn't there fails.
 */
object LocalLists {
    const val MAX_NAME_LENGTH = 100
    const val FILE = "local_lists.json"

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true }
    private val serializer = ListSerializer(LocalList.serializer())

    /** The lists in [text]; none for a file that is missing or can't be read. */
    fun decode(text: String?): List<LocalList> {
        if (text.isNullOrBlank()) return emptyList()
        return sanitize(runCatching { json.decodeFromString(serializer, text) }.getOrDefault(emptyList()))
    }

    fun encode(lists: List<LocalList>): String = json.encodeToString(serializer, lists)

    /** Drops lists with no id or a repeated one, and titles repeated in a list; names a nameless list by its id. */
    fun sanitize(lists: List<LocalList>): List<LocalList> {
        val seen = mutableSetOf<String>()
        return lists.mapNotNull { list ->
            if (list.id.isBlank() || !seen.add(list.id)) return@mapNotNull null
            val keys = mutableSetOf<String>()
            list.copy(
                name = list.name.ifBlank { list.id },
                kind = list.kind.ifBlank { LocalListKind.CUSTOM },
                items = list.items.filter { it.id.isNotBlank() && it.type.isNotBlank() && keys.add(memberKey(it.id, it.type)) }
            )
        }
    }

    fun create(lists: List<LocalList>, id: String, name: String, description: String?, nowMs: Long): List<LocalList> =
        lists + LocalList(id = id, name = cleanName(name), description = cleanDescription(description), createdAt = nowMs, updatedAt = nowMs)

    fun update(lists: List<LocalList>, id: String, name: String, description: String?, nowMs: Long): List<LocalList> {
        val clean = cleanName(name)
        require(lists.any { it.id == id }) { LIST_NOT_FOUND }
        return lists.map { if (it.id == id) it.copy(name = clean, description = cleanDescription(description), updatedAt = nowMs) else it }
    }

    fun delete(lists: List<LocalList>, id: String): List<LocalList> {
        require(lists.any { it.id == id }) { LIST_NOT_FOUND }
        return lists.filterNot { it.id == id }
    }

    /**
     * [orderedIds] first in that order; lists it doesn't name keep their order after them, so a
     * reorder never drops a list made meanwhile.
     */
    fun reorder(lists: List<LocalList>, orderedIds: List<String>): List<LocalList> {
        val byId = lists.associateBy { it.id }
        val ordered = orderedIds.distinct().mapNotNull(byId::get)
        val named = ordered.mapTo(mutableSetOf()) { it.id }
        return ordered + lists.filterNot { it.id in named }
    }

    /** List [id] one place earlier ([up]) or later; unchanged at either end. */
    fun move(lists: List<LocalList>, id: String, up: Boolean): List<LocalList> {
        val from = lists.indexOfFirst { it.id == id }
        require(from >= 0) { LIST_NOT_FOUND }
        val to = if (up) from - 1 else from + 1
        if (to !in lists.indices) return lists
        return lists.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Adds [item] to, or takes it off, each list [desired] names by id; the others are left alone. */
    fun applyMembership(lists: List<LocalList>, item: LocalListItem, desired: Map<String, Boolean>, nowMs: Long): List<LocalList> {
        if (desired.isEmpty()) return lists
        val key = memberKey(item.id, item.type)
        return lists.map { list ->
            val wanted = desired[list.id] ?: return@map list
            val present = list.items.any { memberKey(it.id, it.type) == key }
            when {
                wanted && !present -> list.copy(items = list.items + item.copy(addedAt = nowMs), updatedAt = nowMs)
                !wanted && present -> list.copy(items = list.items.filterNot { memberKey(it.id, it.type) == key }, updatedAt = nowMs)
                else -> list
            }
        }
    }

    /** Whether each list holds the title, by list id. */
    fun membership(lists: List<LocalList>, itemId: String, itemType: String): Map<String, Boolean> {
        val key = memberKey(itemId, itemType)
        return lists.associate { list -> list.id to list.items.any { memberKey(it.id, it.type) == key } }
    }

    private fun cleanName(name: String): String {
        val trimmed = name.trim()
        require(trimmed.isNotBlank()) { "Give the list a name" }
        return trimmed.take(MAX_NAME_LENGTH)
    }

    private fun cleanDescription(description: String?): String? = description?.trim()?.takeIf { it.isNotBlank() }

    /** A show is the same title whether an addon calls it `series` or `tv`. */
    private fun memberKey(id: String, type: String): String {
        val kind = type.trim().lowercase().let { if (it == "tv" || it == "show") "series" else it }
        return "$kind:$id"
    }

    const val LIST_NOT_FOUND = "That list isn't there any more"
}
