package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.data.remote.http.HttpTransport

/**
 * One kind of media server. Every call throws [ServerAuthException] when the token is no longer
 * accepted, [ServerException] otherwise.
 */
interface MediaServerClient {
    val kind: ServerKind

    /** The account's movie and TV libraries (all selected). */
    suspend fun libraries(account: ServerAccount): List<ServerLib>

    /**
     * Every version of the movie, or of the episode [season]x[episode] of the series, that the
     * account's selected libraries hold for [imdbId]. Looked up by IMDb id, falling back to a
     * [title] search verified against the IMDb id. Empty when the server does not have it.
     * [type] is "movie" or "series".
     */
    suspend fun streams(
        account: ServerAccount,
        imdbId: String,
        type: String,
        season: Int?,
        episode: Int?,
        title: String?,
        year: Int?
    ): List<ServerStream>

    /**
     * The items the account's selected libraries hold for [imdbId], for [details]: found as
     * [streams] finds them. [type] is "movie" or "series".
     */
    suspend fun itemIds(account: ServerAccount, imdbId: String, type: String, title: String?): List<String> = emptyList()

    /**
     * Recently added movies and series in [lib]. A title with an IMDb id has that id; one without
     * has its encoded [ServerItemRef] (`srv1:<account>:<item>`), for [details] and [streamsForItem].
     */
    suspend fun latest(account: ServerAccount, lib: ServerLib, limit: Int): List<MetaPreview>

    /**
     * The page of [lib] starting at [start] (at most [limit] items) in [sort] order, with the
     * library's total count. Ids follow [latest]: the IMDb id when there is one, else a [ServerItemRef].
     */
    suspend fun browse(account: ServerAccount, lib: ServerLib, start: Int, limit: Int, sort: ServerSort = ServerSort.ADDED): ServerPageResult

    /**
     * [lib]'s titles matching [query] by name (at most [limit]), for Search, as the Android TV's
     * server search. Ids follow [latest]. None from a server that can't search.
     */
    suspend fun search(account: ServerAccount, lib: ServerLib, query: String, limit: Int): List<MetaPreview> = emptyList()

    /** A page of [lib] narrowed and sorted by a filter row's [filters], applied by the server (TV: `filteredLibraryPage`). */
    suspend fun filteredPage(account: ServerAccount, lib: ServerLib, filters: ServerRowFilters, start: Int, limit: Int): ServerPageResult

    /** The genres [lib] has, for a filter row's genre picker. */
    suspend fun genres(account: ServerAccount, lib: ServerLib): List<String>

    /**
     * Full metadata of the server movie or series [itemId] (a raw server item id, not a [ServerItemRef]).
     * The meta's id is the item's [ServerItemRef]; a series lists every episode in `videos`, each
     * with its own [ServerItemRef] id. Null when the server has no such item.
     */
    suspend fun details(account: ServerAccount, itemId: String): Meta?

    /** Every direct-play version of the server movie or episode [itemId] (a raw server item id). */
    suspend fun streamsForItem(account: ServerAccount, itemId: String): List<ServerStream>

    /**
     * An HLS URL (token included) that has the server transcode [stream] to H.264/AAC stereo at
     * about [maxBitrateKbps], for links too slow to play the file directly. Null when unsupported.
     */
    fun transcodeUrl(account: ServerAccount, stream: ServerStream, maxBitrateKbps: Int): String?

    /** The server's continue-watching items that have an IMDb id. */
    suspend fun resume(account: ServerAccount, limit: Int): List<ServerResume>

    /** Marks [stream]'s item watched. Best effort: false when the server refused or was unreachable. */
    suspend fun markPlayed(account: ServerAccount, stream: ServerStream): Boolean

    /**
     * Saves the playback position of [stream]; [stopped] ends the server's playback session.
     * Best effort: false when the server refused or was unreachable.
     */
    suspend fun reportPosition(account: ServerAccount, stream: ServerStream, positionMs: Long, stopped: Boolean = false): Boolean

    /**
     * Marks the server movie or episode [itemId] (a raw server item id) played or unplayed, as
     * the Android TV's `ServerWatched` does for a mark made by hand. Best effort: false when the
     * server refused or was unreachable.
     */
    suspend fun setPlayed(account: ServerAccount, itemId: String, played: Boolean): Boolean = false

    /**
     * Whether the user has played the server movie [itemId], or each episode of the series
     * [itemId], by its [ServerItemRef] id (as [details] names them), as the Android TV's
     * `ServerUserStateProjection` reads them. Throws when the server can't be read.
     */
    suspend fun playedStates(account: ServerAccount, itemId: String): Map<String, Boolean> = emptyMap()

    /**
     * Tells the server [stream] is playing at [positionMs]: [event] says whether it just
     * started, paused, went on after a pause, or is still playing, as the Android TV's
     * `ServerPlayback` reports, so the server lists this device as playing it and keeps its
     * resume point. Best effort: false when the server refused or was unreachable. By default
     * a position report.
     */
    suspend fun reportPlaying(account: ServerAccount, stream: ServerStream, positionMs: Long, event: ServerPlayEvent): Boolean =
        reportPosition(account, stream, positionMs, stopped = false)

    /**
     * The account's Live TV channels, in the server's order (at most [LIVE_CHANNEL_LIMIT]); empty
     * when the server has no Live TV. A channel's [ServerLiveChannel.itemId] plays through [streamsForItem].
     */
    suspend fun liveChannels(account: ServerAccount): List<ServerLiveChannel> = emptyList()

    /** The guide for [channelItemIds] between [fromMs] and [toMs], by start time. */
    suspend fun livePrograms(account: ServerAccount, channelItemIds: List<String>, fromMs: Long, toMs: Long): List<ServerLiveProgram> =
        emptyList()

    /** The account's finished Live TV recordings, newest first, at most [limit]; empty when it has none. */
    suspend fun liveRecordings(account: ServerAccount, limit: Int): List<ServerRecording> = emptyList()

    /** Ends the server session behind [account]'s token, when the server has one. Never throws. */
    suspend fun signOut(account: ServerAccount)
}

/**
 * The client for [kind]: a [MediaBrowserServerClient] for Jellyfin and Emby, a [PlexServerClient]
 * for Plex. [http] must not follow redirects to another address: requests carry the token.
 */
/** The most recordings a server is asked for, as the Android TV asks. */
const val LIVE_RECORDING_LIMIT = 30

/** The most Live TV channels a server is asked for, as the Android TV asks. */
const val LIVE_CHANNEL_LIMIT = 1_000

fun clientFor(kind: ServerKind, http: HttpTransport, client: ServerClientInfo): MediaServerClient = when (kind) {
    ServerKind.JELLYFIN, ServerKind.EMBY -> MediaBrowserServerClient(kind, http, client)
    ServerKind.PLEX -> PlexServerClient(http, client)
}

/** What a playing report says: started, paused, playing on after a pause, or still playing. */
enum class ServerPlayEvent {
    START, PAUSE, RESUME, PROGRESS;

    val paused: Boolean get() = this == PAUSE
}
