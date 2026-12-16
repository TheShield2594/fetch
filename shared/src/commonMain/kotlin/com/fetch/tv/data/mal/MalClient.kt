package com.fetch.tv.data.mal

import com.fetch.tv.core.util.currentTimeMillis
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.secureRandomBytes
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.anime.AnimeEntry
import com.fetch.tv.data.anime.AnimeListEntry
import com.fetch.tv.data.anime.AnimeListStatus
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingException
import com.fetch.tv.data.tracking.TrackingTokens
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** The MyAnimeList account a sign-in belongs to. */
data class MalAccountUser(val id: Long, val name: String)

/**
 * The MyAnimeList API v2 calls the Apple TV makes, as the Android TV's `MalApi` makes them, on
 * [HttpTransport]. Sign-in is OAuth 2 with PKCE (MyAnimeList only supports the `plain` method)
 * and no client secret: the viewer approves on myanimelist.net, lands on [redirectUri] (the
 * callback page) with a one-time code, and that code is exchanged with the verifier kept here.
 * A 401 throws [TrackingAuthException], as does a refresh MyAnimeList refuses (400 or 401); any
 * other failure [TrackingException].
 */
class MalClient(
    private val http: HttpTransport,
    clientId: String,
    redirectUri: String = DEFAULT_REDIRECT_URI,
    private val now: () -> Long = ::currentTimeMillis
) {
    val clientId: String = clientId.trim()
    val redirectUri: String = redirectUri.trim().ifEmpty { DEFAULT_REDIRECT_URI }
    val available: Boolean get() = clientId.isNotEmpty()

    fun authorizeUrl(verifier: String, state: String): String = "https://myanimelist.net/v1/oauth2/authorize?" + query(
        "response_type" to "code",
        "client_id" to clientId,
        "code_challenge" to verifier,
        "code_challenge_method" to "plain",
        "redirect_uri" to redirectUri,
        "state" to state
    )

    suspend fun exchangeCode(code: String, verifier: String): TrackingTokens = token(
        "client_id" to clientId,
        "grant_type" to "authorization_code",
        "code" to code,
        "code_verifier" to verifier,
        "redirect_uri" to redirectUri
    )

    suspend fun refresh(refreshToken: String): TrackingTokens = token(
        "client_id" to clientId,
        "grant_type" to "refresh_token",
        "refresh_token" to refreshToken
    )

    suspend fun me(token: String): MalAccountUser {
        val json = call(token, "GET", "$API/users/@me")?.obj() ?: throw TrackingException("MyAnimeList returned no account")
        return MalAccountUser(json.long("id") ?: 0L, json.string("name").orEmpty())
    }

    /** The viewer's entry for anime [malId] and its episode count, or null when MyAnimeList has no such anime. */
    suspend fun entry(token: String, malId: Long): AnimeEntry? {
        val json = call(token, "GET", "$API/anime/$malId?fields=num_episodes,my_list_status", notFoundIsNull = true)?.obj() ?: return null
        val status = json["my_list_status"] as? JsonObject
        return AnimeEntry(
            status = status?.let { malStatusOf(it.string("status"), it.bool("is_rewatching") ?: false) },
            progress = status?.int("num_episodes_watched") ?: 0,
            episodes = json.int("num_episodes")?.takeIf { it > 0 }
        )
    }

    suspend fun saveProgress(token: String, malId: Long, progress: Int, status: AnimeListStatus) {
        val fields = buildList {
            add("num_watched_episodes" to progress.toString())
            when (status) {
                // A rewatch stays "completed" on MyAnimeList, flagged as being rewatched.
                AnimeListStatus.REPEATING -> add("is_rewatching" to "true")
                AnimeListStatus.COMPLETED -> {
                    add("status" to "completed")
                    add("is_rewatching" to "false")
                }
                else -> add("status" to malStatusName(status))
            }
        }
        call(token, "PATCH", "$API/anime/$malId/my_list_status", form = query(*fields.toTypedArray()))
    }

    /**
     * Every anime on the viewer's list, once each, for an import: MyAnimeList's pages of 1000, at
     * most [MAX_PAGES] of them, following only `next` links back to the API.
     */
    suspend fun animeList(token: String): List<AnimeListEntry> {
        val entries = mutableListOf<AnimeListEntry>()
        var url: String? = "$API/users/@me/animelist?fields=list_status,num_episodes,media_type&limit=1000&nsfw=true"
        var pages = 0
        while (url != null && pages++ < MAX_PAGES) {
            val page = call(token, "GET", url)?.obj() ?: throw TrackingException("MyAnimeList returned no list")
            entries += parseMalAnimeListPage(page)
            url = ((page["paging"] as? JsonObject)?.string("next"))?.takeIf { it.startsWith("$API/") }
        }
        return entries.distinctBy { it.malId }
    }

    private suspend fun token(vararg fields: Pair<String, String>): TrackingTokens {
        val response = send(HttpRequest("POST", TOKEN_URL, mapOf("Accept" to "application/json"), query(*fields), FORM))
        val json = response.body.obj()
        if (!response.isSuccessful || json == null) {
            val message = json?.string("message")?.takeIf { it.isNotBlank() } ?: "MyAnimeList HTTP ${response.code}"
            if (response.code in 400..401) throw TrackingAuthException(message) else throw TrackingException(message, response.code)
        }
        val access = json.string("access_token").orEmpty()
        val refresh = json.string("refresh_token").orEmpty()
        if (access.isBlank() || refresh.isBlank()) throw TrackingException("MyAnimeList returned no token")
        return TrackingTokens(access, refresh, now() / 1000 + (json.long("expires_in") ?: 0L))
    }

    private suspend fun call(token: String, method: String, url: String, form: String? = null, notFoundIsNull: Boolean = false): String? {
        val headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json")
        val response = send(HttpRequest(method, url, headers, form, if (form != null) FORM else HttpRequest.JSON))
        return when {
            response.isSuccessful -> response.body
            response.code == 404 && notFoundIsNull -> null
            response.code == 401 -> throw TrackingAuthException("MyAnimeList didn't accept the sign-in")
            else -> throw TrackingException("MyAnimeList HTTP ${response.code}", response.code)
        }
    }

    private suspend fun send(request: HttpRequest): HttpResponse = try {
        http.execute(request)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw TrackingException("Couldn't reach MyAnimeList: ${e.message}")
    }

    companion object {
        const val DEFAULT_REDIRECT_URI = "https://theshield2594.github.io/fetch/mal-callback.html"
        private const val API = "https://api.myanimelist.net/v2"
        private const val TOKEN_URL = "https://myanimelist.net/v1/oauth2/token"
        private const val MAX_PAGES = 50
        private const val FORM = "application/x-www-form-urlencoded"
        private const val VERIFIER_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        private val json = Json { ignoreUnknownKeys = true }

        /** A PKCE code verifier (or state): unreserved characters, 128 by default, the longest RFC 7636 allows. */
        fun newVerifier(length: Int = 128): String = buildString(length) {
            // Bytes from 198 up are dropped, so each of the 66 characters is as likely as the others.
            val limit = 256 - 256 % VERIFIER_ALPHABET.length
            while (this.length < length) {
                for (byte in secureRandomBytes(length)) {
                    val value = byte.toInt() and 0xFF
                    if (value < limit && this.length < length) append(VERIFIER_ALPHABET[value % VERIFIER_ALPHABET.length])
                }
            }
        }

        private fun query(vararg fields: Pair<String, String>): String =
            fields.joinToString("&") { (k, v) -> formUrlEncode(k) + "=" + formUrlEncode(v) }

        private fun String.obj(): JsonObject? = try {
            json.parseToJsonElement(this) as? JsonObject
        } catch (_: Exception) {
            null
        }
    }
}

/** One page of MyAnimeList's `animelist` as list entries, as the Android TV reads it. */
internal fun parseMalAnimeListPage(page: JsonObject): List<AnimeListEntry> {
    val data = page["data"] as? JsonArray ?: return emptyList()
    return data.mapNotNull { element ->
        val item = element as? JsonObject ?: return@mapNotNull null
        val node = item["node"] as? JsonObject ?: return@mapNotNull null
        val id = node.long("id")?.takeIf { it > 0L } ?: return@mapNotNull null
        val status = item["list_status"] as? JsonObject
        AnimeListEntry(
            aniListId = null,
            malId = id,
            title = node.string("title").orEmpty(),
            isMovie = node.string("media_type") == "movie",
            status = status?.let { malStatusOf(it.string("status"), it.bool("is_rewatching") ?: false) },
            progress = (status?.int("num_episodes_watched") ?: 0).coerceAtLeast(0),
            // Epoch seconds, or 0 when MyAnimeList gives no time it can be read as.
            updatedAt = status?.string("updated_at")?.trim()?.let(::parseIsoInstantMillis)?.div(1000L) ?: 0L,
            coverUrl = (node["main_picture"] as? JsonObject)?.string("large")?.takeIf { it.isNotBlank() }
        )
    }
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull
private fun JsonObject.long(key: String): Long? = primitive(key)?.longOrNull
private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull
private fun JsonObject.bool(key: String): Boolean? = primitive(key)?.booleanOrNull
