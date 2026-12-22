package com.fetch.tv.data.tracking

import com.fetch.tv.core.util.epochMillisToIsoInstant
import com.fetch.tv.core.util.formUrlEncode
import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.remote.dto.trakt.TraktCommentDto
import com.fetch.tv.data.remote.dto.trakt.TraktDeviceCodeResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktIdsDto
import com.fetch.tv.data.remote.dto.trakt.TraktImagesDto
import com.fetch.tv.data.remote.dto.trakt.TraktListItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktListSummaryDto
import com.fetch.tv.data.remote.dto.trakt.TraktMovieDto
import com.fetch.tv.data.remote.dto.trakt.TraktPlaybackItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktRatedItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktSeasonDto
import com.fetch.tv.data.repository.EpisodeMappingEntry
import com.fetch.tv.data.remote.dto.trakt.TraktSearchResultDto
import com.fetch.tv.data.remote.dto.trakt.TraktShowDto
import com.fetch.tv.data.remote.dto.trakt.TraktTokenResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktUserSettingsResponseDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedMovieItemDto
import com.fetch.tv.data.remote.dto.trakt.TraktWatchedShowItemDto
import com.fetch.tv.data.remote.dto.trakt.traktJson
import com.fetch.tv.data.stats.LocalWatchHistories
import com.fetch.tv.data.stats.LocalWatchHistory
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.round

/**
 * This app's Trakt API registration: [clientId] (blank: Trakt isn't set up in this build, and its
 * sign-in is hidden), [clientSecret] (blank for apps registered since Trakt stopped issuing them),
 * and the [redirectUri] registered with it, which a token refresh must repeat.
 */
data class TraktConfig(
    val clientId: String,
    val clientSecret: String = "",
    val redirectUri: String = DEFAULT_REDIRECT_URI,
) {
    /** Trakt needs only the client id, as on the TV app. */
    val available: Boolean get() = clientId.isNotBlank()

    companion object {
        /** What Trakt apps registered before https redirects were required use, and the TV app's default. */
        const val DEFAULT_REDIRECT_URI = "urn:ietf:wg:oauth:2.0:oob"
    }
}

/**
 * Trakt's REST API (v2), mirroring the Android TV app, for the desktop and Apple TV apps. Every call
 * needs [TraktConfig.available]. Calls that take [TrackingTokens] throw [TrackingAuthException] on
 * 401 and [TrackingException] on other errors; a failed connection throws what [http] throws.
 * Items without an IMDb id are skipped. Answers are read into the Android TV app's DTOs with
 * [traktJson], so every app parses Trakt once (#1446).
 */
class TraktClient(
    private val http: HttpTransport,
    private val config: TraktConfig,
    baseUrl: String = "https://api.trakt.tv/",
    /** Trakt serves OAuth from its auth host, as the TV app does. */
    authBaseUrl: String = "https://auth.trakt.tv/",
    /** Sent as `Fetch/<version>` in the User-Agent. */
    private val appVersion: String,
) {
    private val base = baseUrl.withSlash()
    private val authBase = authBaseUrl.withSlash()

    /** Starts the device flow (POST oauth/device/code). */
    suspend fun startDeviceAuth(): DeviceCode {
        val body = buildJsonObject { put("client_id", config.clientId) }
        val dto = post(authBase + "oauth/device/code", body, null).requireOk(SERVICE, "sign-in").decodeTrakt<TraktDeviceCodeResponseDto>()
        return DeviceCode(dto.userCode, dto.verificationUrl, dto.deviceCode, dto.interval, dto.expiresIn)
    }

    /** Polls the device flow once (POST oauth/device/token). */
    suspend fun pollDeviceToken(deviceCode: String): TokenPoll {
        val body = buildJsonObject {
            put("code", deviceCode)
            put("client_id", config.clientId)
            putClientSecret()
        }
        val result = try {
            post(authBase + "oauth/device/token", body, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return TokenPoll.Failed("Couldn't reach Trakt")
        }
        return when (result.code) {
            in 200..299 -> TokenPoll.Success(result.decodeTrakt<TraktTokenResponseDto>().toTokens())
            400 -> TokenPoll.Pending
            404 -> TokenPoll.Failed("Invalid code")
            409 -> TokenPoll.Failed("This code was already used")
            410 -> TokenPoll.Expired
            418 -> TokenPoll.Denied
            429 -> TokenPoll.SlowDown
            else -> TokenPoll.Failed("Trakt sign-in failed (HTTP ${result.code})")
        }
    }

    /**
     * Exchanges the refresh token for new tokens (POST oauth/token). A rejected refresh token
     * (400/401/403) throws [TrackingAuthException]: sign the user out.
     */
    suspend fun refresh(tokens: TrackingTokens): TrackingTokens {
        val refreshToken = tokens.refreshToken ?: throw TrackingAuthException("No Trakt refresh token")
        val body = buildJsonObject {
            put("refresh_token", refreshToken)
            put("client_id", config.clientId)
            putClientSecret()
            put("redirect_uri", config.redirectUri)
            put("grant_type", "refresh_token")
        }
        val result = post(authBase + "oauth/token", body, null)
        if (result.code in setOf(400, 401, 403)) throw TrackingAuthException("Trakt refused the refresh token")
        return result.requireOk(SERVICE, "token refresh").decodeTrakt<TraktTokenResponseDto>().toTokens()
    }

    /** Older Trakt apps have a client secret and must send it; new ones have none, and the field is left out. */
    private fun kotlinx.serialization.json.JsonObjectBuilder.putClientSecret() {
        if (config.clientSecret.isNotBlank()) put("client_secret", config.clientSecret)
    }

    /** Revokes the access token (POST oauth/revoke). Best effort: failures are ignored. */
    suspend fun revoke(tokens: TrackingTokens) {
        val body = buildJsonObject {
            put("token", tokens.accessToken)
            put("client_id", config.clientId)
            putClientSecret()
        }
        runCatching { post(authBase + "oauth/revoke", body, tokens) }
    }

    /** The signed-in user's username, or display name (GET users/settings). */
    suspend fun userName(tokens: TrackingTokens): String {
        val dto = get("users/settings", tokens).requireOk(SERVICE, "account lookup").decodeTrakt<TraktUserSettingsResponseDto>()
        return dto.user?.username?.takeIf { it.isNotBlank() } ?: dto.user?.name.orEmpty()
    }

    /**
     * Reports playback (POST scrobble/start|pause|stop). A series item needs a season and episode.
     * A 409 (already scrobbled) counts as success.
     */
    suspend fun scrobble(tokens: TrackingTokens, action: ScrobbleAction, item: TrackedItem, progressPercent: Float) {
        val body = scrobbleBody(item, progressPercent) ?: return
        val path = "scrobble/" + action.name.lowercase()
        val result = post(base + path, body, tokens)
        if (result.code != 409) result.requireOk(SERVICE, "scrobble")
    }

    /** In-progress movies and episodes (GET sync/playback), newest first. */
    suspend fun playback(tokens: TrackingTokens): List<RemotePlayback> =
        get("sync/playback", tokens).requireOk(SERVICE, "playback").decodeTraktSnapshot<TraktPlaybackItemDto>()
            .mapNotNull { it.toRemote() }
            .sortedByDescending { it.pausedAtEpochMs }

    /**
     * Removes one resume point (DELETE sync/playback/{id}), as the Android TV's "Remove from
     * Continue Watching" does. One already gone (404) is what was asked for.
     */
    suspend fun deletePlayback(tokens: TrackingTokens, playbackId: Long) {
        val result = send("DELETE", base + "sync/playback/$playbackId", tokens)
        if (result.code != 404) result.requireOk(SERVICE, "playback removal")
    }

    /**
     * A show's episodes as Trakt numbers them (GET shows/{id}/seasons?extended=episodes),
     * numbered seasons only, in order: what the episode mapping compares an addon's list with.
     */
    suspend fun showEpisodes(tokens: TrackingTokens, showId: String): List<EpisodeMappingEntry> =
        get("shows/${formUrlEncode(showId)}/seasons?extended=episodes", tokens).requireOk(SERVICE, "seasons")
            .decodeTraktList<TraktSeasonDto>()
            .filter { (it.number ?: 0) > 0 }
            .sortedBy { it.number }
            .flatMap { season ->
                season.episodes.orEmpty().mapNotNull { episode ->
                    val number = episode.number ?: return@mapNotNull null
                    EpisodeMappingEntry(episode.season ?: season.number ?: return@mapNotNull null, number, episode.title)
                }
            }

    /**
     * Every watched movie and episode (GET sync/watched/movies and sync/watched/shows), with
     * when each was last watched (`last_watched_at`) for Next Up.
     */
    suspend fun watched(tokens: TrackingTokens): RemoteWatched {
        val watchedAt = mutableMapOf<String, Long>()
        val movies = get("sync/watched/movies", tokens).requireOk(SERVICE, "watched movies")
            .decodeTraktSnapshot<TraktWatchedMovieItemDto>()
            .mapNotNullTo(mutableSetOf()) { dto ->
                dto.movie?.ids?.imdb.imdbOrNull()?.also { imdb -> parseIsoEpochMs(dto.lastWatchedAt)?.let { watchedAt[imdb] = it } }
            }
        val showTitles = mutableMapOf<String, String>()
        val episodes = get("sync/watched/shows", tokens).requireOk(SERVICE, "watched shows")
            .decodeTraktSnapshot<TraktWatchedShowItemDto>()
            .mapNotNull { show ->
                val imdb = show.show?.ids?.imdb.imdbOrNull() ?: return@mapNotNull null
                show.show?.title?.takeIf { it.isNotBlank() }?.let { showTitles[imdb] = it }
                imdb to show.seasons.orEmpty().flatMap { season ->
                    val number = season.number ?: return@flatMap emptyList()
                    season.episodes.orEmpty().mapNotNull { ep ->
                        val episode = ep.number ?: return@mapNotNull null
                        parseIsoEpochMs(ep.lastWatchedAt)?.let { at ->
                            val id = "$imdb:$number:$episode"
                            watchedAt[id] = maxOf(at, watchedAt[id] ?: 0L)
                        }
                        number to episode
                    }
                }.toSet()
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, sets) -> sets.flatten().toSet() }
        return RemoteWatched(movies, episodes, watchedAt, showTitles)
    }

    /**
     * Everything Trakt has as watched, for stats worked out on the device: each movie and each
     * episode with the last time it was watched, and each title's genres, runtime, community
     * rating and poster (`extended=full,images`).
     */
    suspend fun watchedHistory(tokens: TrackingTokens): LocalWatchHistory {
        val movies = get("sync/watched/movies?extended=full,images", tokens).requireOk(SERVICE, "watched movies")
            .decodeTraktSnapshot<TraktWatchedMovieItemDto>()
        val shows = get("sync/watched/shows?extended=full,images", tokens).requireOk(SERVICE, "watched shows")
            .decodeTraktSnapshot<TraktWatchedShowItemDto>()
        return LocalWatchHistories.fromTrakt(movies, shows, { it.traktImageUrl() }, ::parseIsoEpochMs)
    }

    /**
     * Marks a movie or one episode watched (POST sync/history), at [watchedAtMs] or, without it,
     * now. A series without an episode is ignored.
     */
    suspend fun addToHistory(tokens: TrackingTokens, item: TrackedItem, watchedAtMs: Long? = null) =
        changeHistory(tokens, item, remove = false, watchedAtMs = watchedAtMs)

    /**
     * Adds every one of [marks] to the watched history in one request (POST sync/history), for an
     * import. Answers how many Trakt couldn't add because it doesn't know the title or episode.
     */
    suspend fun addAllToHistory(tokens: TrackingTokens, marks: List<HistoryMark>): Int {
        val known = marks.filter { it.item.imdbId.imdbOrNull() != null && (it.item.isMovie || it.item.isEpisode) }
        if (known.isEmpty()) return marks.size
        val body = historyBody(known) { idsObject(it.imdbId.trim()) }
        val answer = post(base + "sync/history", body, tokens).requireOk(SERVICE, "history update")
        return marks.size - known.size + historyNotFound(answer.body, known)
    }

    /** Takes a movie or one episode out of the watched history (POST sync/history/remove). */
    suspend fun removeFromHistory(tokens: TrackingTokens, item: TrackedItem) = changeHistory(tokens, item, remove = true)

    private suspend fun changeHistory(tokens: TrackingTokens, item: TrackedItem, remove: Boolean, watchedAtMs: Long? = null) {
        // The service's own default is now; only an add at another time names one.
        val watchedAt = watchedAtMs?.takeIf { !remove }?.let(::epochMillisToIsoInstant)
        val imdb = item.imdbId.imdbOrNull() ?: return
        val body = when {
            item.isMovie -> buildJsonObject {
                putJsonArray("movies") {
                    add(buildJsonObject {
                        put("ids", idsOnly(imdb))
                        watchedAt?.let { put("watched_at", it) }
                    })
                }
            }
            item.isEpisode -> buildJsonObject {
                putJsonArray("shows") {
                    add(buildJsonObject {
                        put("ids", idsOnly(imdb))
                        putJsonArray("seasons") {
                            add(buildJsonObject {
                                put("number", item.season)
                                putJsonArray("episodes") {
                                    add(buildJsonObject {
                                        put("number", item.episode)
                                        watchedAt?.let { put("watched_at", it) }
                                    })
                                }
                            })
                        }
                    })
                }
            }
            else -> return
        }
        post(base + if (remove) "sync/history/remove" else "sync/history", body, tokens).requireOk(SERVICE, "history update")
    }

    /** The watchlist's movies and shows (GET sync/watchlist/movies and sync/watchlist/shows). */
    suspend fun watchlist(tokens: TrackingTokens): List<RemoteListItem> =
        listOf("movies", "shows").flatMap { type ->
            get("sync/watchlist/$type?page=1&limit=1000", tokens).requireOk(SERVICE, "watchlist")
                .decodeTraktList<TraktListItemDto>()
        }.inRankOrder().mapNotNull { it.toRemote() }

    /**
     * Adds the movie or series to the watchlist, or removes it (POST sync/watchlist[/remove]).
     * False when Trakt answered an add with the title under `not_found` (it doesn't know it), or it has no IMDb id.
     */
    suspend fun setWatchlisted(tokens: TrackingTokens, item: TrackedItem, on: Boolean): Boolean {
        val imdb = item.imdbId.imdbOrNull() ?: return false
        val body = buildJsonObject {
            putJsonArray(if (item.isMovie) "movies" else "shows") { add(idsObject(imdb)) }
        }
        val path = if (on) "sync/watchlist" else "sync/watchlist/remove"
        val answer = post(base + path, body, tokens).requireOk(SERVICE, "watchlist update")
        return !(on && answer.notFound(imdb))
    }

    // --- Ratings (#652, as the TV's TraktRatingWriter) ---

    /** Your rating of the movie or show [imdb], 1 to 10, or null when you haven't rated it (GET sync/ratings/{movies|shows}). */
    suspend fun rating(tokens: TrackingTokens, imdb: String, isMovie: Boolean): Int? =
        get(if (isMovie) "sync/ratings/movies" else "sync/ratings/shows", tokens).requireOk(SERVICE, "ratings")
            .decodeTraktList<TraktRatedItemDto>()
            .firstOrNull { (it.movie?.ids ?: it.show?.ids)?.imdb == imdb }
            ?.rating?.takeIf { it in 1..10 }

    /**
     * Rates the movie or series [item] 1 to 10, or takes your rating off it ([rating] null)
     * (POST sync/ratings[/remove]). False when Trakt answered with the title under `not_found`,
     * or it has no IMDb id.
     */
    suspend fun setRating(tokens: TrackingTokens, item: TrackedItem, rating: Int?): Boolean {
        val imdb = item.imdbId.imdbOrNull() ?: return false
        require(rating == null || rating in 1..10) { "A rating is 1 to 10" }
        val body = ratingBody(imdb, item.isMovie, rating)
        val path = if (rating != null) "sync/ratings" else "sync/ratings/remove"
        val answer = post(base + path, body, tokens).requireOk(SERVICE, "rating update")
        return !answer.notFound(imdb)
    }

    // --- Personal lists (users/me/lists) ---

    /** Your lists, in your order. */
    suspend fun lists(tokens: TrackingTokens): List<RemoteList> =
        get("users/me/lists", tokens).requireOk(SERVICE, "lists").decodeTraktList<TraktListSummaryDto>().mapNotNull { it.toRemote() }

    /** A list's movies and shows, newest first. */
    suspend fun listItems(tokens: TrackingTokens, listId: Long): List<RemoteListItem> =
        get("users/me/lists/$listId/items/movie,show?page=1&limit=1000", tokens).requireOk(SERVICE, "list items")
            .decodeTraktList<TraktListItemDto>()
            .inRankOrder()
            .mapNotNull { it.toRemote() }

    suspend fun createList(tokens: TrackingTokens, name: String, description: String?, privacy: String): RemoteList? =
        post(base + "users/me/lists", listBody(name, description, privacy), tokens).requireOk(SERVICE, "list create")
            .decodeTrakt<TraktListSummaryDto>().toRemote()

    suspend fun updateList(tokens: TrackingTokens, listId: Long, name: String, description: String?, privacy: String) {
        send("PUT", base + "users/me/lists/$listId", tokens, listBody(name, description, privacy)).requireOk(SERVICE, "list update")
    }

    suspend fun deleteList(tokens: TrackingTokens, listId: Long) {
        send("DELETE", base + "users/me/lists/$listId", tokens).requireOk(SERVICE, "list delete")
    }

    /** Puts your lists in [listIds]' order (POST users/me/lists/reorder). */
    suspend fun reorderLists(tokens: TrackingTokens, listIds: List<Long>) {
        val body = buildJsonObject { putJsonArray("rank") { listIds.forEach { add(JsonPrimitive(it)) } } }
        post(base + "users/me/lists/reorder", body, tokens).requireOk(SERVICE, "list order")
    }

    /**
     * Adds the movie or series to a list, or takes it off (POST …/items[/remove]). False when
     * Trakt answered an add with the title under `not_found` (it doesn't know it), or it has no IMDb id.
     */
    suspend fun setListed(tokens: TrackingTokens, listId: Long, item: TrackedItem, on: Boolean): Boolean {
        val imdb = item.imdbId.imdbOrNull() ?: return false
        val body = buildJsonObject { putJsonArray(if (item.isMovie) "movies" else "shows") { add(idsObject(imdb)) } }
        val path = "users/me/lists/$listId/items" + if (on) "" else "/remove"
        val answer = post(base + path, body, tokens).requireOk(SERVICE, "list update")
        return !(on && answer.notFound(imdb))
    }

    // --- Public lists (collection folders, as the TV's TraktPublicListSourceResolver) ---

    /**
     * A page of any list's movies or shows ([type] `movie` or `show`), sorted as asked, with the
     * page count from `X-Pagination-Page-Count`. [tokens] is optional: public lists answer to the
     * client id alone, and a private list of yours needs your sign-in.
     */
    suspend fun publicListItems(
        tokens: TrackingTokens?,
        listId: String,
        type: String,
        page: Int,
        limit: Int,
        sortBy: String,
        sortHow: String
    ): TraktListPage {
        val url = "${base}lists/$listId/items/$type?extended=full,images&page=$page&limit=$limit&sort_by=$sortBy&sort_how=$sortHow"
        val result = send("GET", url, tokens).requireOk(SERVICE, "list")
        val items = result.decodeTraktList<TraktListItemDto>().mapNotNull { (it.movie?.media() ?: it.show?.media())?.toItem() }
        return TraktListPage(items, result.header("X-Pagination-Page-Count")?.toIntOrNull() ?: page)
    }

    /** A list's name, numeric id and cover, by id, slug or address. */
    suspend fun publicList(tokens: TrackingTokens?, listId: String): TraktPublicList? {
        val result = send("GET", "${base}lists/$listId?extended=full,images", tokens)
        if (result.code == 404) return null
        return result.requireOk(SERVICE, "list").decodeTrakt<TraktListSummaryDto>().toList()
    }

    /** Public lists matching [query] (search/list). */
    suspend fun searchLists(tokens: TrackingTokens?, query: String): List<TraktPublicList> {
        val q = formUrlEncode(query.trim())
        return send("GET", "${base}search/list?query=$q&extended=full,images&limit=20", tokens)
            .requireOk(SERVICE, "list search")
            .decodeTraktList<TraktSearchResultDto>()
            .mapNotNull { it.list?.toList() }
    }

    /** Titles like [imdb] (GET movies|shows/{id}/related), for More like this. */
    suspend fun related(tokens: TrackingTokens?, imdb: String, isShow: Boolean, limit: Int = 20): List<TraktPublicItem> {
        val kind = if (isShow) "shows" else "movies"
        val result = send("GET", "$base$kind/$imdb/related?extended=full,images&limit=$limit", tokens)
        if (result.code == 404) return emptyList()
        val ok = result.requireOk(SERVICE, "related")
        val media = if (isShow) ok.decodeTraktList<TraktShowDto>().map { it.media() } else ok.decodeTraktList<TraktMovieDto>().map { it.media() }
        return media.mapNotNull { it.toItem() }
    }

    /** The most liked comments on [imdb] (GET movies|shows/{id}/comments/likes), as the TV's comments row. */
    suspend fun comments(tokens: TrackingTokens?, imdb: String, isShow: Boolean, limit: Int = 20): List<TraktComment> {
        val kind = if (isShow) "shows" else "movies"
        val result = send("GET", "$base$kind/$imdb/comments/likes?limit=$limit&extended=full", tokens)
        if (result.code == 404) return emptyList()
        return result.requireOk(SERVICE, "comments").decodeTraktList<TraktCommentDto>().mapNotNull { it.toComment() }
    }

    /**
     * The most liked comments on one episode of show [imdb] (GET
     * shows/{id}/seasons/{season}/episodes/{episode}/comments/likes), as the TV's "Open episode
     * comments".
     */
    suspend fun episodeComments(tokens: TrackingTokens?, imdb: String, season: Int, episode: Int, limit: Int = 20): List<TraktComment> {
        val result = send("GET", "${base}shows/$imdb/seasons/$season/episodes/$episode/comments/likes?limit=$limit&extended=full", tokens)
        if (result.code == 404) return emptyList()
        return result.requireOk(SERVICE, "comments").decodeTraktList<TraktCommentDto>().mapNotNull { it.toComment() }
    }

    private fun listBody(name: String, description: String?, privacy: String) = buildJsonObject {
        put("name", name)
        put("description", description.orEmpty())
        put("privacy", privacy)
    }

    private suspend fun get(path: String, tokens: TrackingTokens): HttpResponse = send("GET", base + path, tokens)

    private suspend fun post(url: String, body: JsonObject, tokens: TrackingTokens?): HttpResponse = send("POST", url, tokens, body)

    private suspend fun send(method: String, url: String, tokens: TrackingTokens?, body: JsonObject? = null): HttpResponse {
        check(config.available) { "Trakt isn't configured in this build" }
        val headers = buildMap {
            put("User-Agent", "Fetch/$appVersion")
            put("trakt-api-key", config.clientId)
            put("trakt-api-version", "2")
            tokens?.let { put("Authorization", "Bearer ${it.accessToken}") }
        }
        // A body is JSON and says so; a GET has none, as the Android TV app's Retrofit sends it.
        return http.execute(HttpRequest(method, url, headers, body?.toString(), "application/json"))
    }

    internal companion object {
        const val SERVICE = "Trakt"

        private fun String.withSlash() = if (endsWith("/")) this else "$this/"

        private fun idsOnly(imdb: String) = buildJsonObject { put("imdb", imdb) }
        private fun idsObject(imdb: String) = buildJsonObject { put("ids", idsOnly(imdb)) }

        /** The `sync/ratings` body for one movie or show; a removal ([rating] null) gives its ids alone. */
        fun ratingBody(imdb: String, isMovie: Boolean, rating: Int?): JsonObject = buildJsonObject {
            putJsonArray(if (isMovie) "movies" else "shows") {
                add(buildJsonObject {
                    put("ids", idsOnly(imdb))
                    rating?.let { put("rating", it) }
                })
            }
        }

        /** The scrobble body, or null when the item can't be scrobbled. */
        fun scrobbleBody(item: TrackedItem, progressPercent: Float): JsonObject? {
            val imdb = item.imdbId.imdbOrNull() ?: return null
            val progress = round(progressPercent.coerceIn(0f, 100f) * 100f) / 100f
            return when {
                item.isMovie -> buildJsonObject {
                    put("movie", idsObject(imdb))
                    put("progress", progress)
                }
                item.isEpisode -> buildJsonObject {
                    put("show", idsObject(imdb))
                    putJsonObject("episode") {
                        put("season", item.season)
                        put("number", item.episode)
                    }
                    put("progress", progress)
                }
                else -> null
            }
        }
    }
}

/** Throws [TrackingAuthException] on 401 and [TrackingException] on any other failure. */
/** Whether a sync answer lists [imdb] under `not_found`: Trakt didn't know the title. An unreadable answer doesn't. */
private fun HttpResponse.notFound(imdb: String): Boolean {
    val notFound = try {
        traktJson.parseToJsonElement(body).jsonObject["not_found"] as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return false
    return notFound.values.any { group ->
        (group as? JsonArray)?.any { entry ->
            val ids = ((entry as? JsonObject)?.get("ids") as? JsonObject) ?: return@any false
            (ids["imdb"] as? JsonPrimitive)?.contentOrNull == imdb
        } == true
    }
}

private fun HttpResponse.requireOk(service: String, what: String): HttpResponse {
    if (code == 401) throw TrackingAuthException("$service rejected the sign-in")
    if (!isSuccessful) throw TrackingException("$service $what failed (HTTP $code)", code)
    return this
}

private inline fun <reified T> HttpResponse.decodeTrakt(): T =
    if (body.isBlank()) throw TrackingException("Trakt sent an empty answer", code)
    else traktJson.decodeFromString(serializer<T>(), body)

private inline fun <reified T> HttpResponse.decodeTraktList(): List<T> =
    if (body.isBlank()) emptyList() else traktJson.decodeFromString(ListSerializer(serializer<T>()), body)

/**
 * A list that stands for everything Trakt holds (resume points, watched history): what isn't in
 * it is pruned from Continue Watching, so an empty answer is an error, not "nothing"; `[]` is.
 */
private inline fun <reified T> HttpResponse.decodeTraktSnapshot(): List<T> =
    if (body.isBlank()) throw TrackingException("Trakt sent an empty answer", code)
    else traktJson.decodeFromString(ListSerializer(serializer<T>()), body)

private fun parseIsoEpochMs(value: String?): Long? = value?.takeIf { it.isNotBlank() }?.let(::parseIsoInstantMillis)

private fun String?.imdbOrNull(): String? = this?.trim()?.takeIf { it.startsWith("tt") }

private fun TraktTokenResponseDto.toTokens(): TrackingTokens = TrackingTokens(accessToken, refreshToken, createdAt + expiresIn)

private fun TraktPlaybackItemDto.toRemote(): RemotePlayback? {
    val pausedAt = parseIsoEpochMs(pausedAt) ?: 0L
    val progress = progress ?: 0f
    val movie = movie
    return if (movie != null) {
        val imdb = movie.ids?.imdb.imdbOrNull() ?: return null
        RemotePlayback(
            TrackedItem(imdb, TrackedItem.TYPE_MOVIE, title = movie.title, year = movie.year),
            progress, pausedAt, showTitle = null, episodeTitle = null, playbackId = id,
        )
    } else {
        val show = show ?: return null
        val episode = episode ?: return null
        val imdb = show.ids?.imdb.imdbOrNull() ?: return null
        val season = episode.season ?: return null
        val number = episode.number ?: return null
        RemotePlayback(
            TrackedItem(imdb, TrackedItem.TYPE_SERIES, season, number, show.title, show.year),
            progress, pausedAt, showTitle = show.title, episodeTitle = episode.title, playbackId = id,
        )
    }
}

private fun TraktListSummaryDto.toRemote(): RemoteList? {
    val ids = ids
    val id = ids?.trakt ?: return null
    return RemoteList(id, ids.slug, name?.takeIf { it.isNotBlank() } ?: return null, description?.takeIf { it.isNotBlank() }, privacy ?: "private", itemCount)
}

private fun TraktListItemDto.toRemote(): RemoteListItem? {
    val movie = movie
    val imdb = (movie?.ids ?: show?.ids)?.imdb.imdbOrNull() ?: return null
    val type = if (movie != null) TrackedItem.TYPE_MOVIE else TrackedItem.TYPE_SERIES
    val title = movie?.title ?: show?.title
    val year = movie?.year ?: show?.year
    return RemoteListItem(imdb, type, title.orEmpty(), year, parseIsoEpochMs(listedAt))
}

/** Items in the list's own order (rank), newest first without one. */
private fun List<TraktListItemDto>.inRankOrder(): List<TraktListItemDto> =
    sortedWith(compareBy<TraktListItemDto> { it.rank ?: Int.MAX_VALUE }.thenByDescending { parseIsoEpochMs(it.listedAt) ?: 0L })

/** A page of a Trakt list's items, for a collection folder. */
data class TraktListPage(val items: List<TraktPublicItem>, val pageCount: Int)

/** One movie or show on a Trakt list. [id] is the IMDb id, else `tmdb:<id>`, else `trakt:<id>` (as on TV). */
data class TraktPublicItem(
    val id: String,
    val isShow: Boolean,
    val title: String,
    val year: Int?,
    val overview: String?,
    val rating: Double?,
    val genres: List<String>,
    val runtime: Int?,
    val poster: String?,
    val fanart: String?,
    val logo: String?
)

/** A Trakt list found by id or search. */
data class TraktPublicList(val id: Long, val name: String, val owner: String?, val itemCount: Int?, val cover: String?)

/** Trakt image paths come without a scheme ("walter-r2.trakt.tv/…"). */
internal fun List<String>?.traktImageUrl(): String? {
    val raw = this.orEmpty().firstOrNull { it.isNotBlank() }?.trim() ?: return null
    return when {
        raw.startsWith("https://", true) -> raw
        raw.startsWith("http://", true) -> "https://" + raw.substringAfter("://")
        raw.startsWith("//") -> "https:$raw"
        else -> "https://$raw"
    }
}

/** A comment on a title, as the TV's comments row shows it. */
data class TraktComment(
    val id: Long,
    val author: String,
    val text: String,
    val spoiler: Boolean,
    val review: Boolean,
    val likes: Int,
    /** The author's rating out of 10, when they gave one. */
    val rating: Int?,
    val createdAt: String?
)

/** What a public item needs of a movie or a show, which Trakt shapes alike. */
private class TraktMedia(
    val isShow: Boolean,
    val title: String?,
    val year: Int?,
    val ids: TraktIdsDto?,
    val overview: String?,
    val rating: Double?,
    val genres: List<String>?,
    val runtime: Int?,
    val date: String?,
    val images: TraktImagesDto?
)

private fun TraktMovieDto.media() = TraktMedia(false, title, year, ids, overview, rating, genres, runtime, released, images)

private fun TraktShowDto.media() = TraktMedia(true, title, year, ids, overview, rating, genres, runtime, firstAired, images)

private fun TraktMedia.toItem(): TraktPublicItem? {
    val title = title?.takeIf { it.isNotBlank() } ?: return null
    val id = ids?.imdb.imdbOrNull()
        ?: ids?.tmdb?.let { "tmdb:$it" }
        ?: ids?.trakt?.let { "trakt:$it" }
        ?: return null
    val images = images
    return TraktPublicItem(
        id = id,
        isShow = isShow,
        title = title,
        year = year ?: date?.take(4)?.toIntOrNull(),
        overview = overview?.takeIf { it.isNotBlank() },
        rating = rating,
        genres = genres.orEmpty(),
        runtime = runtime?.takeIf { it > 0 },
        poster = images?.poster.traktImageUrl() ?: images?.fanart.traktImageUrl(),
        fanart = images?.fanart.traktImageUrl() ?: images?.thumb.traktImageUrl(),
        logo = images?.logo.traktImageUrl()
    )
}

private fun TraktListSummaryDto.toList(): TraktPublicList? {
    val id = ids?.trakt ?: return null
    return TraktPublicList(id, name?.takeIf { it.isNotBlank() } ?: "Trakt List $id", user?.username, itemCount, images?.posters.traktImageUrl())
}

private fun TraktCommentDto.toComment(): TraktComment? {
    val text = comment?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return TraktComment(
        id = id,
        author = user?.name?.takeIf { it.isNotBlank() } ?: user?.username ?: "Trakt user",
        text = text,
        spoiler = spoiler ?: false,
        review = review ?: false,
        likes = likes ?: 0,
        rating = userStats?.rating,
        createdAt = createdAt
    )
}
