package com.fetch.tv.kit

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** A title the profile said it isn't interested in: every id it was seen under, the first its own. */
class HiddenTitleSummary(
    val ids: List<String>,
    val type: String,
    val name: String,
    val poster: String?,
    /** When it was hidden, in epoch milliseconds. */
    val hiddenAt: Long
)

/**
 * The profile's "Not interested" titles and its "Hide watched" choice, in the Android TV's
 * `hidden_titles` settings feature (HiddenTitlesStore), which syncs through the website: one key
 * per title, `title:<kind>:<id>`, holding the title as JSON text, so the website's key-by-key
 * merge keeps a title hidden on one TV and another restored elsewhere; and `hide_watched`.
 */
internal object HiddenTitles {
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

    class State(val titles: List<HiddenTitleSummary>, val hideWatched: Boolean)

    /** Movies apart from shows ("series", "tv" and "anime" are one kind); other types as they are. */
    private fun kind(type: String?): String? = when (val normalized = type?.trim()?.lowercase()) {
        null, "" -> null
        "series", "tv", "anime" -> "series"
        else -> normalized
    }

    private fun sameKind(a: String?, b: String?): Boolean {
        val mine = kind(a) ?: return true
        val theirs = kind(b) ?: return true
        return mine == theirs
    }

    fun key(title: HiddenTitleSummary) = "$PREFIX${kind(title.type) ?: "any"}:${title.ids.first()}"

    /** [title] names [id] of [type]: a movie and a show can share "tmdb:1". */
    fun matches(title: HiddenTitleSummary, id: String, type: String?): Boolean =
        sameKind(title.type, type) && id in title.ids

    private fun overlaps(a: HiddenTitleSummary, b: HiddenTitleSummary) =
        sameKind(a.type, b.type) && a.ids.any { it in b.ids }

    private fun value(feature: JsonObject, key: String) = (feature[key] as? JsonObject)?.get("value") as? JsonPrimitive

    private fun decode(text: String?): HiddenTitleSummary? {
        if (text.isNullOrBlank()) return null
        val stored = runCatching { json.decodeFromString(Stored.serializer(), text) }.getOrNull() ?: return null
        val ids = stored.ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (ids.isEmpty()) return null
        return HiddenTitleSummary(ids, stored.type, stored.name.ifBlank { ids.first() }, stored.poster?.takeIf { it.isNotBlank() }, stored.hiddenAt)
    }

    private fun encode(title: HiddenTitleSummary): String = buildJsonObject {
        put("ids", kotlinx.serialization.json.JsonArray(title.ids.map(::JsonPrimitive)))
        put("type", title.type)
        put("name", title.name)
        title.poster?.takeIf { it.isNotBlank() }?.let { put("poster", it) }
        put("hiddenAt", title.hiddenAt)
    }.toString()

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
        val titles = feature.entries.filter { it.key.startsWith(PREFIX) }
            .mapNotNull { entry -> decode(value(feature, entry.key)?.contentOrNull) }
            .sortedWith(compareByDescending<HiddenTitleSummary> { it.hiddenAt }.thenBy { it.name })
        return State(titles, value(feature, HIDE_WATCHED)?.booleanOrNull == true)
    }

    private fun entries(feature: JsonObject) = feature.keys.filter { it.startsWith(PREFIX) }
        .mapNotNull { name -> decode(value(feature, name)?.contentOrNull)?.let { name to it } }

    /**
     * [feature] with [title] hidden: one entry, with the ids of any it overlaps, which go; the
     * oldest past [MAX_TITLES] go too.
     */
    fun hide(feature: JsonObject, title: HiddenTitleSummary): JsonObject {
        if (title.ids.isEmpty()) return feature
        val overlapping = entries(feature).filter { (_, stored) -> overlaps(stored, title) }
        val merged = HiddenTitleSummary(
            (title.ids + overlapping.flatMap { it.second.ids }).distinct(), title.type, title.name, title.poster, title.hiddenAt
        )
        val kept = feature.toMutableMap()
        overlapping.forEach { kept.remove(it.first) }
        kept[key(merged)] = buildJsonObject { put("type", "string"); put("value", encode(merged)) }
        val all = entries(JsonObject(kept))
        if (all.size > MAX_TITLES) {
            all.sortedBy { it.second.hiddenAt }.take(all.size - MAX_TITLES).forEach { kept.remove(it.first) }
        }
        return JsonObject(kept)
    }

    /** [feature] without any entry for [title]. */
    fun restore(feature: JsonObject, title: HiddenTitleSummary): JsonObject {
        val gone = entries(feature).filter { (name, stored) -> name == key(title) || overlaps(stored, title) }.map { it.first }.toSet()
        return JsonObject(feature.filterKeys { it !in gone })
    }

    /** Off is the default, stored as no key, as on the Android TV. */
    fun withHideWatched(feature: JsonObject, hide: Boolean): JsonObject =
        if (hide) JsonObject(feature + (HIDE_WATCHED to buildJsonObject { put("type", "boolean"); put("value", true) }))
        else JsonObject(feature - HIDE_WATCHED)
}

/**
 * A profile's hidden-title edits not yet on the website, in the order they were made. A save
 * applies all of them to the website's copy, so an edit whose save failed goes with the next one
 * instead of being lost, and the last choice made is the one kept.
 */
internal typealias PendingHiddenEdits = PendingEdits<JsonObject>

/** Edits to a synced value not yet on the website, in the order made. */
internal class PendingEdits<T> {
    private val edits = ArrayList<(T) -> T>()

    fun add(edit: (T) -> T) {
        edits += edit
    }

    /** The edits to send now, in order. */
    fun toSend(): List<(T) -> T> = edits.toList()

    /** The first [sent] edits reached the website: true when none are left. */
    fun settled(sent: Int): Boolean {
        repeat(minOf(sent, edits.size)) { edits.removeAt(0) }
        return edits.isEmpty()
    }

    fun isEmpty() = edits.isEmpty()
}

/** [feature] with every one of [edits] applied, in order. */
internal fun applyHiddenEdits(feature: JsonObject, edits: List<(JsonObject) -> JsonObject>): JsonObject =
    edits.fold(feature) { current, edit -> edit(current) }
