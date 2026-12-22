package com.fetch.tv.kit

import com.fetch.tv.data.hidden.HiddenTitle
import com.fetch.tv.data.hidden.HiddenTitles as Shared
import kotlinx.serialization.json.JsonObject

/** A title the profile said it isn't interested in: every id it was seen under, the first its own. */
class HiddenTitleSummary(
    val ids: List<String>,
    val type: String,
    val name: String,
    val poster: String?,
    /** When it was hidden, in epoch milliseconds. */
    val hiddenAt: Long
)

/** The shared rules ([Shared]) for the titles as Swift sees them. */
internal object HiddenTitles {
    const val FEATURE = Shared.FEATURE
    const val HIDE_WATCHED = Shared.HIDE_WATCHED
    const val MAX_TITLES = Shared.MAX_TITLES

    class State(val titles: List<HiddenTitleSummary>, val hideWatched: Boolean)

    private fun HiddenTitleSummary.shared() = HiddenTitle(ids, type, name, poster, hiddenAt)

    fun key(title: HiddenTitleSummary) = Shared.key(title.shared())

    /** [title] names [id] of [type]: a movie and a show can share "tmdb:1". */
    fun matches(title: HiddenTitleSummary, id: String, type: String?): Boolean = title.shared().matches(id, type)

    fun feature(settings: JsonObject): JsonObject = Shared.feature(settings)

    fun withFeature(settings: JsonObject, feature: JsonObject): JsonObject = Shared.withFeature(settings, feature)

    fun read(feature: JsonObject): State = Shared.read(feature).let { state ->
        State(state.titles.map { HiddenTitleSummary(it.ids, it.type, it.name, it.poster, it.hiddenAt) }, state.hideWatched)
    }

    fun hide(feature: JsonObject, title: HiddenTitleSummary): JsonObject = Shared.hide(feature, title.shared())

    fun restore(feature: JsonObject, title: HiddenTitleSummary): JsonObject = Shared.restore(feature, title.shared())

    fun withHideWatched(feature: JsonObject, hide: Boolean): JsonObject = Shared.withHideWatched(feature, hide)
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
