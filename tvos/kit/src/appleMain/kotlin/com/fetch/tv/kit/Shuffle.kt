package com.fetch.tv.kit

import com.fetch.tv.data.website.device.DeviceFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Whether a show plays a shuffled episode ([enabled]), and from which episodes: every one
 * ([includeWatched]) or those not watched yet. Saved per show and profile, as the Android TV's
 * `EpisodeShuffleStore`.
 */
class ShuffleSummary(val enabled: Boolean, val includeWatched: Boolean)

/**
 * A shuffled episode ([episode]; null when there is none to pick from), with how many episodes
 * each choice shuffles: those not watched yet ([unwatched]) and all of them ([all]).
 */
class ShufflePick(val episode: EpisodeSummary?, val unwatched: Int, val all: Int)

/** Shuffle for shows: on while the profile's synced Layout setting has it, as on the Android TV. */
internal object SyncedShuffle {
    const val FEATURE = "layout_settings"
    const val KEY = "random_episode_enabled"

    /** From a profile's synced settings (`{"features":{...}}`); off unless turned on. */
    fun available(settings: JsonObject): Boolean {
        val layout = (settings["features"] as? JsonObject)?.get(FEATURE) as? JsonObject
        val value = (layout?.get(KEY) as? JsonObject)?.get("value") as? JsonPrimitive
        return value?.booleanOrNull ?: false
    }
}

/**
 * A show's shuffle as saved. [removedAt]: when its caught-up card was last removed from Continue
 * Watching (0 for never); it comes back once the show is watched after that.
 */
@Serializable
internal data class SavedShuffle(val enabled: Boolean = false, val includeWatched: Boolean = false, val removedAt: Long = 0L)

/**
 * The shows each profile shuffles, in `shuffle/<profile>.json`: by its website id, so a profile
 * the website puts in another's slot doesn't take its choices (a local one by its slot).
 */
internal class ShuffleShows(private val files: DeviceFiles) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), SavedShuffle.serializer())

    fun of(profile: String): Map<String, SavedShuffle> =
        files.read(path(profile))?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    /**
     * Notes that show [contentId]'s caught-up card was removed from Continue Watching at [at].
     * False when that couldn't be saved (or the show no longer shuffles), so the card stays.
     */
    fun removeCard(profile: String, contentId: String, at: Long): Boolean {
        val saved = of(profile)[contentId] ?: return false
        return save(profile, contentId, saved.copy(removedAt = at))
    }

    /** Saves [settings] for show [contentId]; false when the file didn't take it (read back to check). */
    fun save(profile: String, contentId: String, settings: SavedShuffle): Boolean {
        val shows = of(profile) - contentId
        val kept = if (settings == SavedShuffle()) shows else shows + (contentId to settings)
        val text = if (kept.isEmpty()) null else json.encodeToString(serializer, kept)
        files.write(path(profile), text)
        return files.read(path(profile)) == text
    }

    private fun path(profile: String) = "shuffle/${profile.filter { it.isLetterOrDigit() || it == '-' || it == '_' }}.json"
}
