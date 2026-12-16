package com.fetch.tv.data.anime

import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** The AniList account a token signs in to. */
data class AniListViewer(val id: Long, val name: String)

/**
 * The AniList GraphQL calls the Apple TV makes, as the Android TV's `AniListApi` makes them, on
 * [HttpTransport]. A 401 (or a GraphQL error with status 401) throws [TrackingAuthException];
 * any other failure [TrackingException]. Id lookups need no sign-in.
 */
class AniListClient(private val http: HttpTransport, private val endpoint: String = ENDPOINT) {

    suspend fun viewer(token: String): AniListViewer {
        val data = query(token, "query { Viewer { id name } }") ?: throw TrackingException("AniList returned no data")
        val viewer = data["Viewer"] as? JsonObject ?: throw TrackingAuthException("AniList didn't accept that token")
        val id = viewer.long("id") ?: throw TrackingAuthException("AniList didn't accept that token")
        return AniListViewer(id, viewer.string("name").orEmpty())
    }

    /** The AniList id of the anime with MyAnimeList id [malId], or null when AniList has none. */
    suspend fun mediaIdForMal(token: String?, malId: Long): Long? {
        val data = query(
            token,
            "query (\$idMal: Int) { Media(idMal: \$idMal, type: ANIME) { id } }",
            buildJsonObject { put("idMal", malId) },
            notFoundIsNull = true
        ) ?: return null
        return (data["Media"] as? JsonObject)?.long("id")?.takeIf { it > 0L }
    }

    /** The MyAnimeList id of AniList anime [mediaId]. A public lookup: no sign-in needed. */
    suspend fun malIdForMedia(mediaId: Long): Long? {
        val data = query(
            null,
            "query (\$id: Int) { Media(id: \$id, type: ANIME) { idMal } }",
            buildJsonObject { put("id", mediaId) },
            notFoundIsNull = true
        ) ?: return null
        return (data["Media"] as? JsonObject)?.long("idMal")?.takeIf { it > 0L }
    }

    /** The viewer's list entry for [mediaId] and its episode count; null when AniList has no such anime. */
    suspend fun entry(token: String, mediaId: Long): AnimeEntry? {
        val data = query(
            token,
            "query (\$id: Int) { Media(id: \$id, type: ANIME) { id episodes mediaListEntry { status progress } } }",
            buildJsonObject { put("id", mediaId) },
            notFoundIsNull = true
        ) ?: return null
        val media = data["Media"] as? JsonObject ?: return null
        val entry = media["mediaListEntry"] as? JsonObject
        return AnimeEntry(
            status = entry?.string("status")?.let { value -> AnimeListStatus.entries.firstOrNull { it.name == value } },
            progress = entry?.int("progress") ?: 0,
            episodes = media.int("episodes")?.takeIf { it > 0 }
        )
    }

    suspend fun saveProgress(token: String, mediaId: Long, progress: Int, status: AnimeListStatus) {
        query(
            token,
            "mutation (\$mediaId: Int, \$progress: Int, \$status: MediaListStatus) { " +
                "SaveMediaListEntry(mediaId: \$mediaId, progress: \$progress, status: \$status) { id } }",
            buildJsonObject {
                put("mediaId", mediaId)
                put("progress", progress)
                put("status", status.name)
            }
        )
    }

    /**
     * Every anime on user [userId]'s lists, once each (an entry can sit in a custom list as well
     * as its status list), for an import.
     */
    suspend fun animeLists(token: String, userId: Long): List<AnimeListEntry> {
        val data = query(
            token,
            "query (\$userId: Int) { MediaListCollection(userId: \$userId, type: ANIME) { lists { entries { " +
                "status progress updatedAt media { id idMal format title { userPreferred } coverImage { large } } } } } }",
            buildJsonObject { put("userId", userId) }
        ) ?: throw TrackingException("AniList returned no data")
        val lists = (data["MediaListCollection"] as? JsonObject)?.get("lists") as? JsonArray ?: return emptyList()
        return parseAniListEntries(lists)
    }

    private suspend fun query(
        token: String?,
        query: String,
        variables: JsonObject = JsonObject(emptyMap()),
        notFoundIsNull: Boolean = false
    ): JsonObject? {
        val headers = buildMap {
            put("Accept", "application/json")
            if (!token.isNullOrBlank()) put("Authorization", "Bearer $token")
        }
        val body = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }
        val response = try {
            http.execute(HttpRequest("POST", endpoint, headers, body.toString(), "application/json"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw TrackingException("Couldn't reach AniList: ${e.message}")
        }
        val json = try {
            json.parseToJsonElement(response.body) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: failure(response.code, "AniList HTTP ${response.code}")
        val first = (json["errors"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (first != null) {
            val status = first.int("status") ?: response.code
            if (notFoundIsNull && status == 404) return null
            val message = first.string("message")?.takeIf { it.isNotBlank() } ?: "AniList error $status"
            failure(if (response.code == 401) 401 else status, message)
        }
        if (!response.isSuccessful) failure(response.code, "AniList HTTP ${response.code}")
        return json["data"] as? JsonObject ?: throw TrackingException("AniList returned no data")
    }

    private fun failure(status: Int, message: String): Nothing =
        if (status == 401) throw TrackingAuthException(message) else throw TrackingException(message, status)

    companion object {
        const val ENDPOINT = "https://graphql.anilist.co"
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Where a viewer signs in with [clientId]: AniList's implicit grant, which shows the token on
         * its own pin page (the client's redirect URL), for them to copy.
         */
        fun authorizeUrl(clientId: String): String =
            "https://anilist.co/api/v2/oauth/authorize?client_id=${formUrlEncode(clientId.trim())}&response_type=token"
    }
}

/** AniList's `MediaListCollection` lists as list entries, as the Android TV reads them. */
internal fun parseAniListEntries(lists: JsonArray): List<AnimeListEntry> = buildList {
    for (list in lists) {
        val entries = (list as? JsonObject)?.get("entries") as? JsonArray ?: continue
        for (item in entries) {
            val entry = item as? JsonObject ?: continue
            val media = entry["media"] as? JsonObject ?: continue
            val id = media.long("id")?.takeIf { it > 0L } ?: continue
            add(
                AnimeListEntry(
                    aniListId = id,
                    malId = media.long("idMal")?.takeIf { it > 0L },
                    title = (media["title"] as? JsonObject)?.string("userPreferred").orEmpty(),
                    isMovie = media.string("format") == "MOVIE",
                    status = entry.string("status")?.let { value -> AnimeListStatus.entries.firstOrNull { it.name == value } },
                    progress = (entry.int("progress") ?: 0).coerceAtLeast(0),
                    updatedAt = (entry.long("updatedAt") ?: 0L).coerceAtLeast(0L),
                    coverUrl = (media["coverImage"] as? JsonObject)?.string("large")?.takeIf { it.isNotBlank() }
                )
            )
        }
    }
}.distinctBy { it.aniListId }

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull
private fun JsonObject.long(key: String): Long? = primitive(key)?.longOrNull
private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull
