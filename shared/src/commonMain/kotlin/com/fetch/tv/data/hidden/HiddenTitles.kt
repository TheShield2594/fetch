package com.fetch.tv.data.hidden

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A title the profile said it isn't interested in. */
data class HiddenTitle(
    /** Every id it was seen under, the first its own. */
    val ids: List<String>,
    val type: String,
    val name: String,
    val poster: String? = null,
    /** When it was hidden, in epoch milliseconds. */
    val hiddenAt: Long = 0L
) {
    /** This title names [id] of [type]: a movie and a show can share "tmdb:1". */
    fun matches(id: String, type: String?): Boolean = HiddenTitles.sameKind(this.type, type) && id in ids
}

/**
 * The profile's "Not interested" titles and its "Hide watched" choice, in the Android TV's
 * `hidden_titles` settings feature (HiddenTitlesStore), which syncs through the website: one key
 * per title, `title:<kind>:<id>`, holding the title as JSON text, so the website's key-by-key
 * merge keeps a title hidden on one TV and another restored elsewhere; and `hide_watched`.
 */
object HiddenTitles {
    const val FEATURE = "hidden_titles"
    const val HIDE_WATCHED = "hide_watched"
    private const val PREFIX = "title:"

    /** Oldest titles past this go, as on the Android TV, keeping the synced settings small. */
    const val MAX_TITLES = 300

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private class Stored(
        val ids: List<String> = emptyList(),
        val type: String = "",
        val name: String = "",
        val poster: String? = null,
        val hiddenAt: Long = 0L
    )

    class State(val titles: List<HiddenTitle> = emptyList(), val hideWatched: Boolean = false)

    /** Movies apart from shows ("series", "tv" and "anime" are one kind); other types as they are. */
    private fun kind(type: String?): String? = when (val normalized = type?.trim()?.lowercase()) {
        null, "" -> null
        "series", "tv", "anime" -> "series"
        else -> normalized
    }

    internal fun sameKind(a: String?, b: String?): Boolean {
        val mine = kind(a) ?: return true
        val theirs = kind(b) ?: return true
        return mine == theirs
    }

    fun key(title: HiddenTitle) = "$PREFIX${kind(title.type) ?: "any"}:${title.ids.first()}"

    private fun overlaps(a: HiddenTitle, b: HiddenTitle) = sameKind(a.type, b.type) && a.ids.any { it in b.ids }

    private fun value(feature: JsonObject, key: String) = (feature[key] as? JsonObject)?.get("value") as? JsonPrimitive

    private fun decode(text: String?): HiddenTitle? {
        if (text.isNullOrBlank()) return null
        val stored = runCatching { json.decodeFromString(Stored.serializer(), text) }.getOrNull() ?: return null
        val ids = stored.ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) return null
        return HiddenTitle(ids, stored.type, stored.name.ifBlank { ids.first() }, stored.poster?.takeIf { it.isNotBlank() }, stored.hiddenAt)
    }

    private fun encode(title: HiddenTitle): String = buildJsonObject {
        put("ids", JsonArray(title.ids.map(::JsonPrimitive)))
        put("type", title.type)
        put("name", title.name)
        title.poster?.takeIf { it.isNotBlank() }?.let { put("poster", it) }
        put("hiddenAt", title.hiddenAt)
    }.toString()

    /** Whether [key] of the feature is one these rules know. */
    fun isKnownKey(key: String): Boolean = key == HIDE_WATCHED || key.startsWith(PREFIX)

    /** The feature out of a profile's settings blob, as the website syncs it. */
    fun feature(settings: JsonObject): JsonObject =
        (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject ?: JsonObject(emptyMap())

    /** [settings] with [feature] in place of its own. */
    fun withFeature(settings: JsonObject, feature: JsonObject): JsonObject {
        val features = settings["features"] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(settings + ("features" to JsonObject(features + (FEATURE to feature))))
    }

    /** Newest first; an entry that isn't a title is skipped, so one damaged entry hides nothing else. */
    fun read(feature: JsonObject): State {
        val titles = entries(feature).map { it.second }
            .sortedWith(compareByDescending<HiddenTitle> { it.hiddenAt }.thenBy { it.name })
        return State(titles, value(feature, HIDE_WATCHED)?.booleanOrNull == true)
    }

    private fun entries(feature: JsonObject) = feature.keys.filter { it.startsWith(PREFIX) }
        .mapNotNull { name -> decode(value(feature, name)?.contentOrNull)?.let { name to it } }

    /**
     * [feature] with [title] hidden: one entry, with the ids of any it overlaps, which go; the
     * oldest past [MAX_TITLES] go too.
     */
    fun hide(feature: JsonObject, title: HiddenTitle): JsonObject {
        if (title.ids.isEmpty()) return feature
        val overlapping = entries(feature).filter { (_, stored) -> overlaps(stored, title) }
        val merged = title.copy(ids = (title.ids + overlapping.flatMap { it.second.ids }).distinct())
        val kept = feature.toMutableMap()
        overlapping.forEach { kept.remove(it.first) }
        kept[key(merged)] = buildJsonObject { put("type", "string"); put("value", encode(merged)) }
        return trimmed(JsonObject(kept))
    }

    /** [feature] with only its newest [MAX_TITLES] titles: a sync's merge keeps every title either side had. */
    fun trimmed(feature: JsonObject): JsonObject {
        val all = entries(feature)
        if (all.size <= MAX_TITLES) return feature
        return JsonObject(feature - all.sortedBy { it.second.hiddenAt }.take(all.size - MAX_TITLES).map { it.first }.toSet())
    }

    /** [feature] without any entry for [title]. */
    fun restore(feature: JsonObject, title: HiddenTitle): JsonObject {
        val gone = entries(feature).filter { (name, stored) -> name == key(title) || overlaps(stored, title) }.map { it.first }.toSet()
        return JsonObject(feature.filterKeys { it !in gone })
    }

    /** Off is the default, stored as no key, as on the Android TV. */
    fun withHideWatched(feature: JsonObject, hide: Boolean): JsonObject =
        if (hide) JsonObject(feature + (HIDE_WATCHED to buildJsonObject { put("type", "boolean"); put("value", true) }))
        else JsonObject(feature - HIDE_WATCHED)
}
