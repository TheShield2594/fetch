package com.fetch.tv.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The rows a profile pinned to the top of Home, in pin order
 * (`layout_settings.pinned_home_catalog_keys`: a JSON array of the Android TV's row keys, stored as
 * a string), read and changed as its `LayoutPreferenceDataStore` does. A pin whose row isn't here
 * now is kept.
 */
object SyncedHomeRowPins {
    const val FEATURE = "layout_settings"
    const val KEY = "pinned_home_catalog_keys"

    fun from(settings: JsonObject?): List<String> {
        val entry = ((settings?.get("features") as? JsonObject)?.get(FEATURE) as? JsonObject)?.get(KEY) as? JsonObject
        val raw = (entry?.get("value") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return emptyList()
        val keys = try {
            Json.parseToJsonElement(raw) as? JsonArray
        } catch (_: Exception) {
            null
        }
        return normalized(keys.orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { key -> key.isString }?.contentOrNull })
    }

    /** [settings] with [key] pinned below the rows already pinned, or no longer pinned. */
    fun withToggled(settings: JsonObject, key: String): JsonObject {
        val row = key.trim()
        if (row.isEmpty()) return settings
        val current = from(settings)
        return with(settings, if (row in current) current - row else current + row)
    }

    /**
     * [settings] with the pin [key] one place up ([by] -1) or down (+1) past the next pin of
     * [visible] (the pins whose rows are here now, in order); the others keep their places.
     */
    fun withMoved(settings: JsonObject, key: String, by: Int, visible: List<String>): JsonObject {
        val from = visible.indexOf(key)
        val neighbour = if (from < 0) null else visible.getOrNull(from + by)
        val pins = from(settings).toMutableList()
        val a = pins.indexOf(key)
        val b = pins.indexOf(neighbour)
        if (neighbour == null || a < 0 || b < 0) return settings
        pins[a] = neighbour
        pins[b] = key
        return with(settings, pins)
    }

    fun with(settings: JsonObject, keys: List<String>): JsonObject {
        val pins = normalized(keys)
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        val changed = if (pins.isEmpty()) feature - KEY else feature + (KEY to buildJsonObject {
            put("type", "string")
            put("value", JsonArray(pins.map { JsonPrimitive(it) }).toString())
        })
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to JsonObject(changed)))))
    }

    private fun normalized(keys: List<String>): List<String> = keys.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
