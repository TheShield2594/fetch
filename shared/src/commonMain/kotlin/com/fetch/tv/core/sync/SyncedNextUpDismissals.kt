package com.fetch.tv.core.sync

import com.fetch.tv.data.local.NextUpDismissal
import com.fetch.tv.data.local.NextUpDismissals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * The shows a profile removed from Next Up, in its synced settings
 * (`trakt_settings.dismissed_next_up_keys`, a string set of [NextUpDismissal.encode] entries), read
 * and changed as the Android TV's `TraktSettingsDataStore` does: one entry per show, an entry of
 * any stored format found by the show's id.
 */
object SyncedNextUpDismissals {
    const val FEATURE = "trakt_settings"
    const val KEY = "dismissed_next_up_keys"

    fun from(settings: JsonObject?): NextUpDismissals =
        NextUpDismissals.fromStored(settings?.let(::stored).orEmpty().toSet())

    /** [settings] with [dismissal], in place of any earlier one for its show. */
    fun with(settings: JsonObject, dismissal: NextUpDismissal): JsonObject {
        val id = dismissal.contentId.trim()
        if (id.isEmpty()) return settings
        return write(settings, stored(settings).filterNot { NextUpDismissal.contentIdOf(it) == id } + dismissal.copy(contentId = id).encode())
    }

    /** [settings] without any dismissal of [contentId]; [settings] itself when it has none. */
    fun without(settings: JsonObject, contentId: String): JsonObject {
        val id = contentId.trim()
        val current = stored(settings)
        val kept = current.filterNot { NextUpDismissal.contentIdOf(it) == id }
        return if (id.isEmpty() || kept.size == current.size) settings else write(settings, kept)
    }

    private fun stored(settings: JsonObject): List<String> {
        val entry = ((settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject)?.get(KEY) as? JsonObject
        return (entry?.get("value") as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.contentOrNull }
    }

    private fun write(settings: JsonObject, keys: List<String>): JsonObject {
        val entry = buildJsonObject {
            put("type", "string_set")
            put("value", JsonArray(keys.distinct().map { JsonPrimitive(it) }))
        }
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        val feature = features[FEATURE] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to JsonObject(feature + (KEY to entry))))))
    }
}

/**
 * Dismissals made or cleared on a device before its website has them, by show: the encoded
 * [NextUpDismissal], or null for a show brought back. They count at once ([over]) and are applied
 * to the website's settings as they are then ([applyTo]).
 */
data class PendingNextUpDismissals(val byContentId: Map<String, String?> = emptyMap()) {
    val isEmpty: Boolean get() = byContentId.isEmpty()

    fun dismissing(dismissal: NextUpDismissal): PendingNextUpDismissals {
        val id = dismissal.contentId.trim()
        return if (id.isEmpty()) this else PendingNextUpDismissals(byContentId + (id to dismissal.copy(contentId = id).encode()))
    }

    fun restoring(contentId: String): PendingNextUpDismissals = PendingNextUpDismissals(byContentId + (contentId.trim() to null))

    fun over(synced: NextUpDismissals): NextUpDismissals {
        if (isEmpty) return synced
        val shows = synced.byContentId.toMutableMap()
        for ((id, encoded) in byContentId) {
            val dismissal = encoded?.let(NextUpDismissal::decode)
            if (dismissal == null) shows.remove(id) else shows[id] = dismissal
        }
        return NextUpDismissals(shows)
    }

    fun applyTo(settings: JsonObject): JsonObject = byContentId.entries.fold(settings) { changed, (id, encoded) ->
        val dismissal = encoded?.let(NextUpDismissal::decode)
        if (dismissal == null) SyncedNextUpDismissals.without(changed, id) else SyncedNextUpDismissals.with(changed, dismissal)
    }

    /** What is left once [sent] has been saved: an edit made for a show meanwhile stays. */
    fun after(sent: PendingNextUpDismissals): PendingNextUpDismissals =
        PendingNextUpDismissals(byContentId.filterNot { (id, encoded) -> id in sent.byContentId && sent.byContentId[id] == encoded })
}
