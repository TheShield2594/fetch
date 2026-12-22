package com.fetch.tv.data.tracking

import com.fetch.tv.core.util.epochMillisToIsoInstant
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.round

/**
 * This app's Simkl API registration: [clientId] (blank: Simkl isn't set up in this build, and its
 * sign-in is hidden) and the [appName] Simkl's `app-name` parameter carries.
 */
data class SimklConfig(val clientId: String, val appName: String = DEFAULT_APP_NAME) {
    /** Simkl's PIN flow needs only the client id. */
    val available: Boolean get() = clientId.isNotBlank()

    companion object {
        const val DEFAULT_APP_NAME = "fetch"
    }
}

/** Which id a Simkl anime title opens with (the TV's `SimklAnimeIdPreference`). */
enum class SimklAnimeIdOption(val label: String, val description: String) {
    IMDB("IMDb", "Groups seasons under one id, for Cinemeta and most addons."),
    MAL("MyAnimeList", "Each MyAnimeList entry on its own, for anime addons."),
    KITSU("Kitsu", "Each Kitsu entry on its own, for the Kitsu addon."),
    TVDB("TVDB", "Stable across seasons, without IMDb's per-season splits.")
}

/**
 * The id a Simkl title opens with, as the TV picks it: for anime, the preferred anime id first
 * (falling back between MyAnimeList, Kitsu and AniDB), then IMDb, TMDB, TVDB and the rest.
 * [ids] are Simkl's `ids` object as strings.
 */
fun simklContentId(ids: Map<String, String>, isAnime: Boolean, preference: SimklAnimeIdOption): String? {
    fun id(key: String) = ids[key]?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    val hasAnimeIds = id("mal") != null || id("kitsu") != null || id("anidb") != null
    if (isAnime && hasAnimeIds) {
        when (preference) {
            SimklAnimeIdOption.MAL -> (id("mal")?.let { "mal:$it" } ?: id("kitsu")?.let { "kitsu:$it" } ?: id("anidb")?.let { "anidb:$it" })?.let { return it }
            SimklAnimeIdOption.KITSU -> (id("kitsu")?.let { "kitsu:$it" } ?: id("mal")?.let { "mal:$it" } ?: id("anidb")?.let { "anidb:$it" })?.let { return it }
            SimklAnimeIdOption.TVDB -> id("tvdb")?.let { return "tvdb:$it" }
            SimklAnimeIdOption.IMDB -> Unit
        }
    }
    return id("imdb")?.takeIf { it.startsWith("tt") }
        ?: id("tmdb")?.let { "tmdb:$it" }
        ?: id("tvdb")?.let { "tvdb:$it" }
        ?: id("kitsu")?.let { "kitsu:$it" }
        ?: id("mal")?.let { "mal:$it" }
        ?: id("anidb")?.let { "anidb:$it" }
        ?: id("anilist")?.let { "anilist:$it" }
        ?: (id("simkl") ?: id("simkl_id"))?.let { "simkl:$it" }
}

/**
 * Simkl's API, mirroring the TV app, for the desktop and Apple TV apps. Every request carries `client_id`, `app-name` and
 * `app-version` query parameters plus the `simkl-api-key` header. Calls that take
 * [TrackingTokens] throw [TrackingAuthException] on 401 and [TrackingException] on other errors.
 * Items without an IMDb id are skipped.
 */
class SimklClient(
    private val http: HttpTransport,
    private val config: SimklConfig,
    baseUrl: String = "https://api.simkl.com/",
    /** Sent as `app-version` and in the User-Agent. */
    private val appVersion: String,
    /** Settings › Tracking › Simkl anime id: which id an anime on your lists opens with. */
    private val animeIdPreference: () -> SimklAnimeIdOption = { SimklAnimeIdOption.IMDB },
) {
    private val base = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"

    /** Starts the PIN flow (GET oauth/pin). */
    suspend fun startPinAuth(): DeviceCode {
        val dto = get("oauth/pin", null).requireOk(SERVICE, "sign-in").decode<SimklPinDto>()
        val userCode = dto.userCode?.takeIf { it.isNotBlank() }
            ?: throw TrackingException("Simkl didn't return a code")
        return DeviceCode(
            userCode = userCode,
            verificationUrl = dto.verificationUrl ?: dto.verificationUri ?: "https://simkl.com/pin",
            deviceCode = userCode,
            intervalSec = (dto.interval ?: 5).coerceAtLeast(1),
            expiresInSec = (dto.expiresIn ?: 900).toInt(),
        )
    }

    /** Polls the PIN flow once (GET oauth/pin/{user_code}). Simkl tokens neither refresh nor expire. */
    suspend fun pollPin(userCode: String): TokenPoll {
        val result = try {
            get("oauth/pin/$userCode", null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return TokenPoll.Failed("Couldn't reach Simkl")
        }
        if (result.code == 404 || result.code == 410) return TokenPoll.Expired
        if (!result.isSuccessful) return TokenPoll.Failed("Simkl sign-in failed (HTTP ${result.code})")
        val dto = runCatching { result.decode<SimklPinDto>() }.getOrNull()
            ?: return TokenPoll.Failed("Unexpected answer from Simkl")
        val token = dto.accessToken?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            dto.result == "OK" && token != null -> TokenPoll.Success(TrackingTokens(token, null, null))
            dto.result == "KO" -> TokenPoll.Pending
            else -> TokenPoll.Failed(dto.message ?: "Unexpected answer from Simkl")
        }
    }

    /** The signed-in user's name (POST users/settings). */
    suspend fun userName(tokens: TrackingTokens): String =
        post("users/settings", JsonObject(emptyMap()), tokens).requireOk(SERVICE, "account lookup")
            .decode<SimklUserSettingsDto>().user?.name.orEmpty()

    /**
     * Reports playback (POST scrobble/start|pause|stop). A series item needs a season and episode.
     * A 409 on stop (already recorded) counts as success, as on the TV app.
     */
    suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, progressPercent: Float) {
        val body = scrobbleBody(item, progressPercent) ?: return
        val result = post("scrobble/" + action.name.lowercase(), body, tokens)
        if (result.code == 409 && action == ScrobbleAction.STOP) return
        result.requireOk(SERVICE, "scrobble")
    }

    /** In-progress movies and episodes (GET sync/playback), newest first. */
    suspend fun playback(tokens: TrackingTokens): List<RemotePlayback> {
        val result = get("sync/playback", tokens).requireOk(SERVICE, "playback")
        val element = simklJson.parseToJsonElement(result.body.ifBlank { "[]" })
        if (element !is JsonArray) return emptyList()
        return simklJson.decodeFromJsonElement<List<SimklPlaybackDto>>(element)
            .mapNotNull { it.toRemote() }
            .sortedByDescending { it.pausedAtEpochMs }
    }

    /** Removes one resume point (DELETE sync/playback/{id}), as the Android TV does; one already gone is fine. */
    suspend fun deletePlayback(tokens: TrackingTokens, playbackId: Long) {
        val result = send("DELETE", "sync/playback/$playbackId", tokens, emptyMap(), null)
        if (result.code != 404) result.requireOk(SERVICE, "playback removal")
    }

    /**
     * Everything watched, from `sync/all-items` for movies, shows and anime: movies Simkl lists
     * as completed (a movie being watched has a last-watched time too, so that alone isn't
     * enough), and every episode with a watched time, which is kept for Next Up.
     */
    suspend fun watched(tokens: TrackingTokens): RemoteWatched {
        val movies = mutableSetOf<String>()
        val episodes = mutableMapOf<String, MutableSet<Pair<Int, Int>>>()
        val watchedAt = mutableMapOf<String, Long>()
        val showTitles = mutableMapOf<String, String>()
        for (type in MEDIA_TYPES) {
            for (entry in allItems(tokens, type, status = null)) {
                val imdb = entry.media?.imdb() ?: continue
                if (entry.isMovie(type)) {
                    if (entry.status == "completed") {
                        movies += imdb
                        parseIsoEpochMs(entry.lastWatchedAt)?.let { watchedAt[imdb] = it }
                    }
                    continue
                }
                entry.media?.title?.takeIf { it.isNotBlank() }?.let { if (imdb !in showTitles) showTitles[imdb] = it }
                for (season in entry.seasons.orEmpty()) for (ep in season.episodes.orEmpty()) {
                    if (ep.watchedAt == null) continue
                    val s = ep.tvdb?.season ?: season.number ?: continue
                    val e = ep.tvdb?.episode ?: ep.number ?: continue
                    episodes.getOrPut(imdb) { mutableSetOf() } += s to e
                    parseIsoEpochMs(ep.watchedAt)?.let { at ->
                        val id = "$imdb:$s:$e"
                        watchedAt[id] = maxOf(at, watchedAt[id] ?: 0L)
                    }
                }
            }
        }
        return RemoteWatched(movies, episodes, watchedAt, showTitles)
    }

    /**
     * Marks a movie or one episode watched (POST sync/history), at [watchedAtMs] or, without it,
     * now. A series without an episode is ignored.
     */
    suspend fun addToHistory(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long? = null) =
        changeHistory(tokens, item, remove = false, watchedAtMs = watchedAtMs)

    /**
     * Adds every one of [marks] to the watched history in one request (POST sync/history), for an
     * import. Answers how many Simkl couldn't add because it doesn't know the title or episode.
     */
    suspend fun addAllToHistory(tokens: TrackingTokens, marks: List<HistoryMark>): Int {
        val known = marks.filter { mediaObject(it.item) != null && (it.item.isMovie || it.item.isEpisode) }
        if (known.isEmpty()) return marks.size
        val body = historyBody(known) { mediaObject(it).orEmpty() }
        val answer = post("sync/history", body, tokens).requireOk(SERVICE, "history update")
        return marks.size - known.size + historyNotFound(answer.body, known)
    }

    /** Takes a movie or one episode out of the watched history (POST sync/history/remove). */
    suspend fun removeFromHistory(tokens: TrackingTokens, item: TrackedItem) = changeHistory(tokens, item, remove = true)

    private suspend fun changeHistory(tokens: TrackingTokens, item: TrackedItem, remove: Boolean, watchedAtMs: Long? = null) {
        // The service's own default is now; only an add at another time names one.
        val watchedAt = watchedAtMs?.takeIf { !remove }?.let { epochMillisToIsoInstant(it) }
        val media = mediaObject(item) ?: return
        val body = when {
            item.isMovie -> buildJsonObject {
                putJsonArray("movies") {
                    add(if (watchedAt == null) media else JsonObject(media + ("watched_at" to JsonPrimitive(watchedAt))))
                }
            }
            item.isEpisode -> {
                val season = buildJsonObject {
                    put("number", item.season)
                    putJsonArray("episodes") {
                        add(buildJsonObject {
                            put("number", item.episode)
                            watchedAt?.let { put("watched_at", it) }
                        })
                    }
                }
                val show = JsonObject(media + ("seasons" to JsonArray(listOf(season))))
                buildJsonObject { putJsonArray("shows") { add(show) } }
            }
            else -> return
        }
        post(if (remove) "sync/history/remove" else "sync/history", body, tokens).requireOk(SERVICE, "history update")
    }

    /** The "Plan to Watch" list (GET sync/all-items/{type}/plantowatch). */
    suspend fun watchlist(tokens: TrackingTokens): List<RemoteListItem> =
        MEDIA_TYPES.flatMap { type ->
            allItems(tokens, type, status = PLAN_TO_WATCH).mapNotNull { entry ->
                val media = entry.media ?: return@mapNotNull null
                val id = media.contentId(type) ?: return@mapNotNull null
                RemoteListItem(
                    imdbId = id,
                    type = if (entry.isMovie(type)) TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES,
                    title = media.title.orEmpty(),
                    year = media.year,
                    addedAtEpochMs = parseIsoEpochMs(entry.addedToWatchlistAt),
                    poster = media.posterUrl(),
                )
            }
        }.sortedByDescending { it.addedAtEpochMs ?: 0L }

    /**
     * Every title on your Simkl lists, by status (`watching`, `plantowatch`, `hold`,
     * `completed`, `dropped`), newest first, as the TV's Simkl library tabs show them.
     */
    suspend fun statusLists(tokens: TrackingTokens): Map<String, List<RemoteListItem>> {
        val byStatus = mutableMapOf<String, MutableList<RemoteListItem>>()
        MEDIA_TYPES.forEach { type ->
            allItems(tokens, type, status = null).forEach { entry ->
                val status = entry.status ?: return@forEach
                val media = entry.media ?: return@forEach
                val id = media.contentId(type) ?: return@forEach
                byStatus.getOrPut(status) { mutableListOf() } += RemoteListItem(
                    imdbId = id,
                    type = if (entry.isMovie(type)) TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES,
                    title = media.title.orEmpty(),
                    year = media.year,
                    addedAtEpochMs = parseIsoEpochMs(entry.addedToWatchlistAt ?: entry.lastWatchedAt),
                    poster = media.posterUrl(),
                )
            }
        }
        return byStatus.mapValues { (_, items) -> items.distinctBy { it.imdbId }.sortedByDescending { it.addedAtEpochMs ?: 0L } }
    }

    /** Moves the item to a Simkl list ([status]: `watching`, `plantowatch`, `hold`, `completed`, `dropped`). */
    suspend fun setStatus(tokens: TrackingTokens, item: TrackedItem, status: String) {
        val media = mediaObject(item.copy(season = null, episode = null)) ?: return
        val key = if (item.isMovie) "movies" else "shows"
        val body = buildJsonObject { putJsonArray(key) { add(JsonObject(mapOf("to" to JsonPrimitive(status)) + media)) } }
        post("sync/add-to-list", body, tokens).requireOk(SERVICE, "list update")
    }

    /**
     * Moves the item to "Plan to Watch" (POST sync/add-to-list), or takes it off Simkl's lists
     * (POST sync/history/remove), which is how the TV app removes from a list.
     */
    suspend fun setWatchlisted(tokens: TrackingTokens, item: TrackedItem, on: Boolean) {
        val media = mediaObject(item.copy(season = null, episode = null)) ?: return
        val key = if (item.isMovie) "movies" else "shows"
        val body = if (on) {
            buildJsonObject { putJsonArray(key) { add(JsonObject(mapOf("to" to JsonPrimitive(PLAN_TO_WATCH)) + media)) } }
        } else {
            buildJsonObject { putJsonArray(key) { add(media) } }
        }
        val path = if (on) "sync/add-to-list" else "sync/history/remove"
        post(path, body, tokens).requireOk(SERVICE, "watchlist update")
    }

    /**
     * Your rating of the movie or show [imdb], 1 to 10, or null when you haven't rated it: the
     * `user_rating` Simkl sends with the library, as the TV's SimklRatingWriter reads it (anime too,
     * which Simkl files apart).
     */
    suspend fun rating(tokens: TrackingTokens, imdb: String, isMovie: Boolean): Int? {
        for (type in if (isMovie) listOf("movies", "anime") else listOf("shows", "anime")) {
            val entry = allItems(tokens, type, status = null, query = emptyMap()).firstOrNull { it.media?.imdb() == imdb } ?: continue
            return entry.userRating?.takeIf { it in 1..10 }
        }
        return null
    }

    /**
     * Rates the movie or series [item] 1 to 10 at [nowMs], or takes your rating off it ([rating]
     * null) (POST sync/ratings[/remove]); false when it has no IMDb id.
     */
    suspend fun setRating(tokens: TrackingTokens, item: TrackedItem, rating: Int?, nowMs: Long): Boolean {
        require(rating == null || rating in 1..10) { "A rating is 1 to 10" }
        val body = ratingBody(item, rating, nowMs) ?: return false
        post(if (rating != null) "sync/ratings" else "sync/ratings/remove", body, tokens).requireOk(SERVICE, "rating update")
        return true
    }

    /**
     * The id a list entry opens with: its IMDb id, or for anime the id Settings › Tracking picks
     * (as the TV's `canonicalContentId`). Movies and shows keep needing an IMDb id, as before.
     */
    private fun SimklMediaDto.contentId(type: String): String? {
        if (type != "anime") return imdb()
        val strings = ids.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }.toMap()
        return simklContentId(strings, isAnime = true, preference = animeIdPreference())
    }

    /**
     * Simkl's users' recommendations and similar titles for [imdb], as the TV's More like this
     * from Simkl: the id is looked up (search/id), then its page read with `extended=full`.
     */
    suspend fun related(imdb: String, limit: Int = 20): List<SimklRelated> {
        val found = get("search/id", null, mapOf("imdb" to imdb))
        if (found.code !in 200..299) return emptyList()
        val hit = runCatching { found.decode<List<SimklSearchHitDto>>() }.getOrDefault(emptyList()).firstOrNull { it.ids?.simkl != null } ?: return emptyList()
        val path = when (hit.type?.lowercase()) {
            "movie", "movies" -> "movies"
            "anime" -> "anime"
            else -> "tv"
        }
        val detail = get("$path/${hit.ids!!.simkl}", null, mapOf("extended" to "full"))
        if (detail.code !in 200..299) return emptyList()
        val dto = runCatching { detail.decode<SimklDetailDto>() }.getOrNull() ?: return emptyList()
        val raw = dto.usersRecommendations.orEmpty() + dto.similar.orEmpty()
        val preference = animeIdPreference()
        return raw.distinctBy { (it.ids?.get("simkl") as? JsonPrimitive)?.content ?: it.title }.mapNotNull { item ->
            val title = item.enTitle?.takeIf { it.isNotBlank() } ?: item.title?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ids = item.ids.orEmpty().mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.let { k to it } }.toMap()
            val id = simklContentId(ids, isAnime = item.type.equals("anime", true), preference = preference) ?: return@mapNotNull null
            val poster = item.poster?.trim()?.trim('/')?.takeIf { it.isNotBlank() }
            val fanart = item.fanart?.trim()?.trim('/')?.takeIf { it.isNotBlank() }
            SimklRelated(
                id = id,
                isMovie = item.type.equals("movie", true) || item.animeType == "movie",
                title = title,
                year = item.year,
                poster = poster?.let { "https://wsrv.nl/?url=https://simkl.in/posters/${it}_m.webp&q=90" },
                fanart = fanart?.let { "https://wsrv.nl/?url=https://simkl.in/fanart/${it}_w.webp&q=90" },
                imdbId = ids["imdb"]?.takeIf { it.startsWith("tt") }
            )
        }.take(limit)
    }

    private suspend fun allItems(
        tokens: TrackingTokens,
        type: String,
        status: String?,
        query: Map<String, String> = ALL_ITEMS_QUERY
    ): List<SimklLibraryEntryDto> {
        val path = listOfNotNull("sync/all-items", type, status).joinToString("/")
        val result = get(path, tokens, query).requireOk(SERVICE, "library")
        val element = simklJson.parseToJsonElement(result.body.ifBlank { "null" })
        if (element is JsonNull || element !is JsonObject) return emptyList()
        return (element[type] as? JsonArray)?.let { simklJson.decodeFromJsonElement<List<SimklLibraryEntryDto>>(it) }
            .orEmpty()
    }

    private suspend fun get(path: String, tokens: TrackingTokens?, query: Map<String, String> = emptyMap()) =
        send("GET", path, tokens, query, null)

    private suspend fun post(path: String, body: JsonObject, tokens: TrackingTokens) =
        send("POST", path, tokens, emptyMap(), body)

    private suspend fun send(method: String, path: String, tokens: TrackingTokens?, query: Map<String, String>, body: JsonObject?): HttpResponse {
        check(config.available) { "Simkl isn't configured in this build" }
        val params = query + mapOf("client_id" to config.clientId, "app-name" to config.appName, "app-version" to appVersion)
        val url = base + path + "?" + params.entries.joinToString("&") { (k, v) -> formUrlEncode(k) + "=" + formUrlEncode(v) }
        val headers = buildMap {
            put("User-Agent", "Fetch/$appVersion")
            put("Accept", "application/json")
            put("simkl-api-key", config.clientId)
            tokens?.let { put("Authorization", "Bearer ${it.accessToken}") }
        }
        return http.execute(HttpRequest(method, url, headers, body?.toString(), "application/json"))
    }

    internal companion object {
        const val SERVICE = "Simkl"
        const val PLAN_TO_WATCH = "plantowatch"
        val MEDIA_TYPES = listOf("movies", "shows", "anime")

        /** The TV app's bootstrap query, which lists every episode with its watched time. */
        val ALL_ITEMS_QUERY = mapOf(
            "extended" to "full_anime_seasons",
            "episode_watched_at" to "yes",
            "episode_tvdb_id" to "yes",
            "include_all_episodes" to "yes",
            "language" to "en",
        )

        /** `{"title", "year", "ids": {"imdb"}}` for the movie or series, or null without an IMDb id. */
        fun mediaObject(item: TrackedItem): JsonObject? {
            val imdb = item.imdbId.imdbOrNull() ?: return null
            return buildJsonObject {
                item.title?.trim()?.takeIf { it.isNotEmpty() }?.let { put("title", it) }
                item.year?.let { put("year", it) }
                putJsonObject("ids") { put("imdb", imdb) }
            }
        }

        /**
         * The `sync/ratings` body for the movie or series [item] (under "movies" or "shows", where
         * Simkl files anime too), rated [rating] at [nowMs]; a removal ([rating] null) gives the
         * title alone. Null without an IMDb id.
         */
        fun ratingBody(item: TrackedItem, rating: Int?, nowMs: Long): JsonObject? {
            val media = mediaObject(item.copy(season = null, episode = null)) ?: return null
            val rated = if (rating == null) media else JsonObject(
                media + mapOf("rating" to JsonPrimitive(rating), "rated_at" to JsonPrimitive(epochMillisToIsoInstant(nowMs)))
            )
            return buildJsonObject { putJsonArray(if (item.isMovie) "movies" else "shows") { add(rated) } }
        }

        /** The TV app's scrobble body, or null when the item can't be scrobbled. */
        fun scrobbleBody(item: TrackedItem, progressPercent: Float): JsonObject? {
            val media = mediaObject(item) ?: return null
            if (!item.isMovie && !item.isEpisode) return null
            val progress = round(progressPercent.toDouble().coerceIn(0.0, 100.0) * 100.0) / 100.0
            return buildJsonObject {
                put("progress", progress)
                put(if (item.isMovie) "movie" else "show", media)
                if (item.isEpisode) putJsonObject("episode") {
                    put("season", item.season)
                    put("number", item.episode)
                }
            }
        }
    }
}

@Serializable
private data class SimklPinDto(
    val result: String? = null,
    val message: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_url") val verificationUrl: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val interval: Int? = null,
    @SerialName("access_token") val accessToken: String? = null,
)

@Serializable
private data class SimklUserSettingsDto(val user: SimklUserDto? = null)

@Serializable
private data class SimklUserDto(val name: String? = null)

@Serializable
private data class SimklMediaDto(
    val title: String? = null,
    val year: Int? = null,
    val ids: Map<String, JsonElement> = emptyMap(),
    val poster: String? = null,
) {
    fun imdb(): String? = (ids["imdb"] as? JsonPrimitive)?.content.imdbOrNull()

    /** Simkl's poster ("ab/cdef") as an image link, for titles without an IMDb id. */
    fun posterUrl(): String? = poster?.trim()?.trim('/')?.takeIf { it.isNotBlank() }?.let { "https://wsrv.nl/?url=https://simkl.in/posters/${it}_m.webp&q=90" }
}

@Serializable
private data class SimklPlaybackEpisodeDto(
    val season: Int? = null,
    val number: Int? = null,
    val title: String? = null,
    @SerialName("tvdb_season") val tvdbSeason: Int? = null,
    @SerialName("tvdb_number") val tvdbNumber: Int? = null,
)

@Serializable
private data class SimklPlaybackDto(
    val id: Long? = null,
    val progress: Double = 0.0,
    @SerialName("paused_at") val pausedAt: String? = null,
    @SerialName("watched_at") val watchedAt: String? = null,
    val episode: SimklPlaybackEpisodeDto? = null,
    val movie: SimklMediaDto? = null,
    val show: SimklMediaDto? = null,
    val anime: SimklMediaDto? = null,
) {
    fun toRemote(): RemotePlayback? {
        val pausedAt = parseIsoEpochMs(pausedAt) ?: parseIsoEpochMs(watchedAt) ?: 0L
        if (movie != null) {
            val imdb = movie.imdb() ?: return null
            return RemotePlayback(
                TrackedItem(imdb, TrackedItem.TYPE_MOVIE, title = movie.title, year = movie.year),
                progress.toFloat(), pausedAt, showTitle = null, episodeTitle = null, playbackId = id,
            )
        }
        val show = show ?: anime ?: return null
        val imdb = show.imdb() ?: return null
        // Same preference as the TV app: TVDB numbering first, which anime entries carry.
        val episode = episode ?: return null
        val season = episode.tvdbSeason ?: episode.season ?: return null
        val number = episode.tvdbNumber ?: episode.number ?: return null
        return RemotePlayback(
            TrackedItem(imdb, TrackedItem.TYPE_SERIES, season, number, show.title, show.year),
            progress.toFloat(), pausedAt, showTitle = show.title, episodeTitle = episode.title, playbackId = id,
        )
    }
}

@Serializable
private data class SimklEpisodeMappingDto(val season: Int? = null, val episode: Int? = null)

@Serializable
private data class SimklLibraryEpisodeDto(
    val number: Int? = null,
    @SerialName("watched_at") val watchedAt: String? = null,
    val tvdb: SimklEpisodeMappingDto? = null,
)

@Serializable
private data class SimklLibrarySeasonDto(val number: Int? = null, val episodes: List<SimklLibraryEpisodeDto>? = null)

@Serializable
private data class SimklLibraryEntryDto(
    @SerialName("added_to_watchlist_at") val addedToWatchlistAt: String? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null,
    val status: String? = null,
    val show: SimklMediaDto? = null,
    val movie: SimklMediaDto? = null,
    @SerialName("anime_type") val animeType: String? = null,
    val seasons: List<SimklLibrarySeasonDto>? = null,
    /** Your rating of it, 1 to 10, when you rated it. */
    @SerialName("user_rating") val userRating: Int? = null,
) {
    val media: SimklMediaDto? get() = movie ?: show

    /** A movie, or an anime movie. */
    fun isMovie(type: String): Boolean = type == "movies" || (type == "anime" && animeType == "movie")
}

/** A title Simkl recommends next to another. */
data class SimklRelated(
    val id: String,
    val isMovie: Boolean,
    val title: String,
    val year: Int?,
    val poster: String?,
    val fanart: String?,
    val imdbId: String?
)

@Serializable
private data class SimklSearchIdsDto(val simkl: Long? = null)

@Serializable
private data class SimklSearchHitDto(val type: String? = null, val ids: SimklSearchIdsDto? = null)

@Serializable
private data class SimklRelatedItemDto(
    val title: String? = null,
    @SerialName("en_title") val enTitle: String? = null,
    val year: Int? = null,
    val poster: String? = null,
    val fanart: String? = null,
    val type: String? = null,
    @SerialName("anime_type") val animeType: String? = null,
    val ids: Map<String, JsonElement>? = null
)

@Serializable
private data class SimklDetailDto(
    val similar: List<SimklRelatedItemDto>? = null,
    @SerialName("users_recommendations") val usersRecommendations: List<SimklRelatedItemDto>? = null
)

private val simklJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }

/** Throws [TrackingAuthException] on 401 and [TrackingException] on any other failure. */
private fun HttpResponse.requireOk(service: String, what: String): HttpResponse {
    if (code == 401) throw TrackingAuthException("$service rejected the sign-in")
    if (!isSuccessful) throw TrackingException("$service $what failed (HTTP $code)", code)
    return this
}

private inline fun <reified T> HttpResponse.decode(): T = simklJson.decodeFromString(body)

private fun parseIsoEpochMs(value: String?): Long? = value?.takeIf { it.isNotBlank() }?.let(::parseIsoInstantMillis)

private fun String?.imdbOrNull(): String? = this?.trim()?.takeIf { it.startsWith("tt") }
