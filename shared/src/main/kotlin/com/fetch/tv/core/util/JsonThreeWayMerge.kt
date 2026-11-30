package com.fetch.tv.core.util

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A recursive three-way merge of two JSON documents that both started from [base], for settings
 * whose value is a whole JSON document (stream ranking rules, stream badge rules) and so would
 * otherwise go to whichever side wrote last.
 *
 * Field by field: a field only one side changed takes that side's value; both changed it to the
 * same value, that value; both changed it differently, objects are merged again one level down,
 * arrays as described below, and anything else goes to [local]. A null argument is an absent
 * field; an absent field next to arrays reads as an empty array, which is what a serializer that
 * leaves out default values means by it.
 *
 * Arrays merge as sets: what a side added stays, what it removed goes, and an element both kept
 * is merged again. Elements are matched by value when they are primitives, and by their `id` (or
 * else `sourceUrl`) when every element is an object carrying one. An element one side removed
 * while the other changed it is kept when [local] changed it and dropped when [local] removed it.
 * The order is [remote]'s unless only [local] reordered, with each added element placed after the
 * one it followed on its side. Arrays that can't be matched this way (mixed elements, objects
 * without ids, repeated keys) go to [local] whole.
 */
object JsonThreeWayMerge {

    fun merge(base: JsonElement?, local: JsonElement?, remote: JsonElement?): JsonElement? {
        if (local == remote) return local
        if (local == base) return remote
        if (remote == base) return local
        if (local is JsonObject && remote is JsonObject) {
            return mergeObjects(base as? JsonObject, local, remote)
        }
        if (local is JsonArray && remote is JsonArray) {
            return mergeArrays(base as? JsonArray ?: EMPTY, local, remote) ?: local
        }
        return local
    }

    private val EMPTY = JsonArray(emptyList())

    private fun mergeObjects(base: JsonObject?, local: JsonObject, remote: JsonObject): JsonObject {
        val keys = LinkedHashSet<String>().apply {
            addAll(remote.keys)
            addAll(local.keys)
            base?.keys?.let(::addAll)
        }
        val merged = LinkedHashMap<String, JsonElement>()
        keys.forEach { key ->
            var b = base?.get(key)
            var l = local[key]
            var r = remote[key]
            if (b is JsonArray || l is JsonArray || r is JsonArray) {
                if (b == null) b = EMPTY
                if (l == null) l = EMPTY
                if (r == null) r = EMPTY
            }
            merge(b, l, r)?.let { merged[key] = it }
        }
        return JsonObject(merged)
    }

    /** Null when the elements can't be matched up, so the caller keeps [local]. */
    private fun mergeArrays(base: JsonArray, local: JsonArray, remote: JsonArray): JsonArray? {
        val keyOf = keyFunction(base + local + remote) ?: return null
        val baseByKey = byKey(base, keyOf) ?: return null
        val localByKey = byKey(local, keyOf) ?: return null
        val remoteByKey = byKey(remote, keyOf) ?: return null

        val kept = LinkedHashSet<String>()
        (localByKey.keys + remoteByKey.keys).forEach { key ->
            val inBase = key in baseByKey
            val inLocal = key in localByKey
            val inRemote = key in remoteByKey
            val keep = when {
                inLocal && inRemote -> true
                inLocal -> !inBase || localByKey[key] != baseByKey[key] // remote removed it
                else -> !inBase // only remote has it: added there, or removed here
            }
            if (keep) kept += key
        }

        val localOrder = localByKey.keys.toList()
        val remoteOrder = remoteByKey.keys.toList()
        val baseOrder = baseByKey.keys.toList()
        val (primary, secondary) = if (reordered(localOrder, baseOrder) && !reordered(remoteOrder, baseOrder)) {
            localOrder to remoteOrder
        } else {
            remoteOrder to localOrder
        }
        val order = primary.filterTo(mutableListOf()) { it in kept }
        secondary.forEachIndexed { index, key ->
            if (key !in kept || key in order) return@forEachIndexed
            val after = (index - 1 downTo 0).map { secondary[it] }.firstOrNull { it in order }
            order.add(if (after == null) 0 else order.indexOf(after) + 1, key)
        }

        return JsonArray(order.mapNotNull { key -> merge(baseByKey[key], localByKey[key], remoteByKey[key]) })
    }

    /** Whether the elements [side] shares with [base] are in a different order there. */
    private fun reordered(side: List<String>, base: List<String>): Boolean {
        val baseSet = base.toSet()
        val sideSet = side.toSet()
        return side.filter { it in baseSet } != base.filter { it in sideSet }
    }

    private fun byKey(array: JsonArray, keyOf: (JsonElement) -> String): Map<String, JsonElement>? {
        val map = LinkedHashMap<String, JsonElement>()
        array.forEach { element ->
            if (map.put(keyOf(element), element) != null) return null
        }
        return map
    }

    private fun keyFunction(elements: List<JsonElement>): ((JsonElement) -> String)? {
        if (elements.all { it is JsonPrimitive }) return { it.toString() }
        if (!elements.all { it is JsonObject }) return null
        for (field in ID_FIELDS) {
            val usable = elements.all { element ->
                val value = (element as JsonObject)[field] as? JsonPrimitive
                value != null && value.isString && value.content.isNotBlank()
            }
            if (usable) {
                // Addresses match the way StreamBadgeRules matches them: trimmed, any case.
                return if (field == "sourceUrl") {
                    { ((it as JsonObject)[field] as JsonPrimitive).content.trim().lowercase() }
                } else {
                    { ((it as JsonObject)[field] as JsonPrimitive).content }
                }
            }
        }
        return null
    }

    private val ID_FIELDS = listOf("id", "sourceUrl")
}
