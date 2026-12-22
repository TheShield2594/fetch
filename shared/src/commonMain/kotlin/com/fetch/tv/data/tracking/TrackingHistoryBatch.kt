package com.fetch.tv.data.tracking

import com.fetch.tv.core.util.epochMillisToIsoInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// POST sync/history with many titles: Trakt and Simkl take the same body and answer.

/** [marks] as `movies` and `shows`, each show once with its seasons' episodes; [media] names a title as the service wants it. */
internal fun historyBody(marks: List<HistoryMark>, media: (TrackedItem) -> Map<String, JsonElement>): JsonObject = buildJsonObject {
    val (movies, episodes) = marks.partition { it.item.isMovie }
    if (movies.isNotEmpty()) put("movies", JsonArray(movies.map { JsonObject(media(it.item) + it.watchedAt()) }))
    if (episodes.isNotEmpty()) put("shows", JsonArray(episodes.groupBy { it.item.imdbId }.values.map { ofShow ->
        val seasons = ofShow.groupBy { it.item.season }.map { (season, inSeason) ->
            buildJsonObject {
                put("number", season)
                put("episodes", JsonArray(inSeason.map { JsonObject(mapOf("number" to JsonPrimitive(it.item.episode)) + it.watchedAt()) }))
            }
        }
        JsonObject(media(ofShow.first().item) + ("seasons" to JsonArray(seasons)))
    }))
}

private fun HistoryMark.watchedAt(): Map<String, JsonElement> =
    watchedAtMs?.let { mapOf("watched_at" to JsonPrimitive(epochMillisToIsoInstant(it))) }.orEmpty()

/**
 * How many of [marks] the answer lists under `not_found`: a movie, a whole show (every one of its
 * episodes) or a show's named episodes. An answer that can't be read lists none.
 */
internal fun historyNotFound(answer: String, marks: List<HistoryMark>): Int {
    val notFound = try {
        (Json.parseToJsonElement(answer) as? JsonObject)?.get("not_found") as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return 0
    val movies = notFound.entries("movies").mapNotNullTo(mutableSetOf()) { it.imdb() }
    val shows = notFound.entries("shows").mapNotNull { show -> show.imdb()?.let { it to show.episodes() } }
    return marks.count { mark ->
        val item = mark.item
        if (item.isMovie) item.imdbId in movies
        else shows.any { (imdb, episodes) -> imdb == item.imdbId && (episodes.isEmpty() || (item.season to item.episode) in episodes) }
    }
}

private fun JsonObject.entries(name: String): List<JsonObject> = (this[name] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.imdb(): String? = ((this["ids"] as? JsonObject)?.get("imdb") as? JsonPrimitive)?.contentOrNull

private fun JsonObject.number(): Int? = (this["number"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonObject.episodes(): Set<Pair<Int?, Int?>> = entries("seasons").flatMapTo(mutableSetOf()) { season ->
    season.entries("episodes").map { season.number() to it.number() }
}
