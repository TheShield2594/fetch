package com.fetch.tv.data.skip

import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

private val skipJson = Json { ignoreUnknownKeys = true }

private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.trim()?.toDoubleOrNull() }
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

/** Reads [request]'s answer as JSON; null when it failed, wasn't 2xx or wasn't JSON. */
private suspend fun HttpTransport.json(request: HttpRequest): JsonElement? = try {
    val response = execute(request)
    if (!response.isSuccessful) null else skipJson.parseToJsonElement(response.body.ifBlank { "null" })
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

/** Whether [request] was answered with a success; false when it failed or wasn't reached. */
private suspend fun HttpTransport.sent(request: HttpRequest): Boolean = try {
    execute(request).isSuccessful
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

private fun base(url: String) = if (url.endsWith("/")) url else "$url/"

internal fun isImdbId(id: String?): Boolean = id != null && id.length > 2 && id.startsWith("tt") && id.drop(2).all { it in '0'..'9' }

/**
 * IntroDB (https://introdb.app), the source of intro, recap and credits times for anything with
 * an IMDb id, as on the other apps.
 */
class IntroDbSegments(private val http: HttpTransport, private val baseUrlOf: () -> String) {
    constructor(http: HttpTransport, baseUrl: String = DEFAULT_URL) : this(http, { baseUrl })

    /** The server asked now: a different one set in Settings applies to the next request. */
    private val base: String get() = base(baseUrlOf())

    /**
     * The known segments; empty when IntroDB has none or can't be reached. An episode has intro,
     * recap and credits; a movie ([season] or [episode] null) its credits and post-credits scene.
     */
    suspend fun segments(imdbId: String, season: Int?, episode: Int?): List<SkipSegment> {
        if (!isImdbId(imdbId)) return emptyList()
        val isEpisode = season != null && episode != null
        val query = if (isEpisode) "imdb_id=$imdbId&season=$season&episode=$episode" else "imdb_id=$imdbId&is_movie=true"
        val body = http.json(HttpRequest.get("${base}segments?$query", mapOf("Accept" to "application/json"))).obj() ?: return emptyList()
        return if (isEpisode) {
            listOfNotNull(
                body["intro"].segment(SkipSegmentKind.INTRO),
                body["recap"].segment(SkipSegmentKind.RECAP),
                body["outro"].segment(SkipSegmentKind.OUTRO),
            )
        } else {
            SkipSegment.movieSegments(body["outro"].segment(SkipSegmentKind.MOVIE_CREDITS), body["post_credits"].segment(SkipSegmentKind.POST_CREDITS))
        }
    }

    /**
     * Sends a marker you recorded to IntroDB's `submit` endpoint with your API key, as the Android
     * TV's SkipIntroRepository.submitMarker. False when IntroDB refused it, wasn't reached, or
     * has no such segment type for the title ([SkipMarkerRules.submissionType]).
     */
    suspend fun submit(apiKey: String, target: SkipMarkerTarget, kind: SkipSegmentKind, startSec: Double, endSec: Double): Boolean {
        val key = apiKey.trim()
        if (key.isEmpty() || !isImdbId(target.imdbId) || !startSec.isFinite() || !endSec.isFinite() || startSec < 0 || endSec <= startSec) return false
        val segmentType = SkipMarkerRules.submissionType(kind, target.isMovie) ?: return false
        val body = buildJsonObject {
            put("segment_type", segmentType)
            put("imdb_id", target.imdbId)
            if (target.isMovie) {
                put("is_movie", true)
            } else {
                put("season", target.season)
                put("episode", target.episode)
            }
            put("start_sec", startSec)
            put("end_sec", endSec)
        }.toString()
        return http.sent(HttpRequest("POST", "${base}submit", mapOf("X-API-Key" to key, "Accept" to "application/json"), body))
    }

    private fun JsonElement?.segment(kind: SkipSegmentKind): SkipSegment? {
        val times = obj() ?: return null
        val start = times["start_sec"].num() ?: times["start_ms"].num()?.div(1000.0) ?: return null
        val end = times["end_sec"].num() ?: times["end_ms"].num()?.div(1000.0) ?: return null
        if (!start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
        return SkipSegment(kind, start, end, PROVIDER)
    }

    companion object {
        const val DEFAULT_URL = "https://api.introdb.app/"
        const val PROVIDER = "introdb"
    }
}

/** AniSkip (api.aniskip.com), crowd-sourced anime openings and endings by MyAnimeList id. */
class AniSkipSegments(private val http: HttpTransport, baseUrl: String = DEFAULT_URL) {
    private val base = base(baseUrl)

    suspend fun segments(malId: Long, episode: Int): List<SkipSegment> {
        val types = listOf("op", "ed", "recap", "mixed-op", "mixed-ed").joinToString("&") { "${formUrlEncode("types[]")}=$it" }
        val body = http.json(HttpRequest.get("${base}skip-times/$malId/$episode?$types&episodeLength=0", mapOf("Accept" to "application/json")))
            .obj() ?: return emptyList()
        if ((body["found"] as? JsonPrimitive)?.booleanOrNull != true) return emptyList()
        return body["results"].arr().orEmpty().mapNotNull { element ->
            val result = element.obj() ?: return@mapNotNull null
            val interval = result["interval"].obj() ?: return@mapNotNull null
            val start = interval["startTime"].num() ?: return@mapNotNull null
            val end = interval["endTime"].num() ?: return@mapNotNull null
            val kind = SkipSegment.kindOf(result["skipType"].str() ?: return@mapNotNull null) ?: return@mapNotNull null
            if (start < 0 || end <= start) return@mapNotNull null
            SkipSegment(kind, start, end, PROVIDER, sourceId = result["skipId"].str())
        }
    }

    /** Reports the segment AniSkip gave [skipId] as wrong: a downvote, the Android TV's report. */
    suspend fun reportWrong(skipId: String): Boolean {
        // AniSkip's ids are UUIDs; anything else isn't put into the address.
        if (skipId.isBlank() || !skipId.all { it.isLetterOrDigit() || it == '-' }) return false
        val body = buildJsonObject { put("voteType", "downvote") }.toString()
        return http.sent(HttpRequest("POST", "${base}skip-times/$skipId/votes", mapOf("Accept" to "application/json"), body))
    }

    companion object {
        const val DEFAULT_URL = "https://api.aniskip.com/v2/"
        const val PROVIDER = "aniskip"
    }
}

/**
 * Anime-Skip (anime-skip.com), timestamps by AniList id through its GraphQL API, with the client
 * id the profile set up (synced from the website as on the other apps).
 */
class AnimeSkipSegments(private val http: HttpTransport, baseUrl: String = DEFAULT_URL) {
    private val base = base(baseUrl)
    private val showIds = HashMap<Long, List<String>>()

    private suspend fun query(clientId: String, query: String): JsonObject? {
        val body = buildJsonObject {
            put("query", query)
            put("variables", JsonObject(emptyMap()))
        }.toString()
        val request = HttpRequest("POST", "${base}graphql", mapOf("X-Client-ID" to clientId, "Accept" to "application/json"), body)
        return http.json(request).obj()?.get("data").obj()
    }

    suspend fun segments(clientId: String, anilistId: Long, episode: Int): List<SkipSegment> {
        for (showId in showIdsFor(clientId, anilistId)) {
            // Anime-Skip's own ids are UUIDs; anything else isn't put into a query.
            if (!showId.all { it.isLetterOrDigit() || it == '-' }) continue
            val data = query(clientId, "{ findEpisodesByShowId(showId: \"$showId\") { season number timestamps { at type { name } } } }") ?: continue
            val target = data["findEpisodesByShowId"].arr().orEmpty().mapNotNull { it.obj() }
                .firstOrNull { it["number"].str()?.trim()?.toIntOrNull() == episode } ?: continue
            val result = timestampsToSegments(target["timestamps"].arr().orEmpty().mapNotNull { ts ->
                val o = ts.obj() ?: return@mapNotNull null
                val at = o["at"].num() ?: return@mapNotNull null
                val name = o["type"].obj()?.get("name").str() ?: return@mapNotNull null
                at to name
            })
            if (result.isNotEmpty()) return result
        }
        return emptyList()
    }

    private suspend fun showIdsFor(clientId: String, anilistId: Long): List<String> {
        showIds[anilistId]?.let { return it }
        val data = query(clientId, "{ findShowsByExternalId(service: ANILIST, serviceId: \"$anilistId\") { id } }") ?: return emptyList()
        val ids = data["findShowsByExternalId"].arr().orEmpty().mapNotNull { it.obj()?.get("id").str() }
        // Several shows for one id can be a passing mix-up on Anime-Skip's side: asked again next time.
        if (ids.size <= 1) showIds[anilistId] = ids
        return ids
    }

    companion object {
        const val DEFAULT_URL = "https://api.anime-skip.com/"
        const val PROVIDER = "animeskip"

        /**
         * Anime-Skip marks where each part starts; a part runs to the next mark (or the end). Only
         * intros, credits and recaps are kept.
         */
        fun timestampsToSegments(timestamps: List<Pair<Double, String>>): List<SkipSegment> {
            val sorted = timestamps.sortedBy { it.first }
            return sorted.mapIndexedNotNull { i, (at, name) ->
                val end = sorted.getOrNull(i + 1)?.first ?: SkipSegment.OPEN_END
                val kind = when (name.lowercase()) {
                    "intro", "new intro", "mixed intro" -> SkipSegmentKind.INTRO
                    "credits", "new credits", "mixed credits" -> SkipSegmentKind.OUTRO
                    "recap" -> SkipSegmentKind.RECAP
                    else -> return@mapIndexedNotNull null
                }
                SkipSegment(kind, at, end, PROVIDER).takeIf { end > at }
            }
        }
    }
}

