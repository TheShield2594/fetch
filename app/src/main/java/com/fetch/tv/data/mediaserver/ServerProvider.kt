package com.fetch.tv.data.mediaserver

import com.fetch.tv.core.player.Chapter
import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.domain.model.FilterRowFilters

enum class ServerCapability {
    SEARCH,
    EXTERNAL_ID_LOOKUP,
    USER_STATE_READ,
    USER_STATE_WRITE,
    TRANSCODING
}

enum class ServerSignInMethod {
    /** Address, user name and password typed on the TV or sent from the phone. */
    PASSWORD,

    /** A short code the user approves on another device; the provider finds the servers. */
    LINK_CODE
}

/** A sign-in code shown on the TV while the user approves it at [displayUrl]. */
class ServerLinkCode(
    val id: String,
    val code: String,
    val displayUrl: String,
    val qrUrl: String,
    val expiresAtEpochMs: Long,
    val pollIntervalMs: Long
) {
    // The id can be a secret (a Quick Connect request's), so it stays out of logs.
    override fun toString(): String = "ServerLinkCode(displayUrl=$displayUrl)"
}

/** A Live TV channel on a media server (#660). [itemId] plays like any other item. */
data class ServerLiveChannel(
    val itemId: String,
    val name: String,
    val number: String? = null,
    val logo: String? = null,
    val currentProgram: ServerLiveProgram? = null
)

/** One programme in a server's guide, in epoch milliseconds. */
data class ServerLiveProgram(
    val channelItemId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val overview: String? = null,
    val episodeTitle: String? = null,
    /** The guide's genres, with "Sports" added when the server flags it as sports (Live Now). */
    val genres: List<String> = emptyList(),
    /** The server says it's a repeat. */
    val isRepeat: Boolean = false,
    /** A picture of the programme, wide when the server has one (#1676). */
    val image: String? = null,
    /** What the server's DVR knows it by (#1690); null when it can't be recorded. */
    val recordId: String? = null,
    /** An episode, whose series the DVR can record too. */
    val inSeries: Boolean = false
)

/**
 * What a server's DVR will record of a programme (#1690): the ids to cancel it by, null for what
 * isn't set. Both can be set, when a series rule picked this airing.
 */
data class ServerLiveSchedule(val recordingId: String? = null, val seriesId: String? = null)

interface ServerProvider {
    val id: String
    val displayName: String
    val capabilities: Set<ServerCapability>
    val minimumVersion: String
    val signInMethod: ServerSignInMethod
        get() = ServerSignInMethod.PASSWORD

    suspend fun signIn(address: String, username: String, password: String): ServerSignIn = unsupported()

    /** Starts a [ServerSignInMethod.LINK_CODE] sign-in. */
    suspend fun startLink(): ServerLinkCode = unsupported()

    /**
     * Null while [link] is waiting for approval. Once approved, one sign-in per server the
     * account can reach; empty when it has none.
     */
    suspend fun completeLink(link: ServerLinkCode): List<ServerSignIn>? = unsupported()

    /**
     * Whether a [ServerSignInMethod.PASSWORD] server can also be signed in to with a code approved
     * on a device that is already signed in (Jellyfin's Quick Connect, #901). Emby has nothing
     * like it, so it signs in with a password only.
     */
    val supportsQuickConnect: Boolean
        get() = false

    /**
     * Starts Quick Connect with the server at [address]: a code to show, which [completeLink]
     * then waits on as it does a link code. Null when the server has Quick Connect turned off.
     */
    suspend fun startQuickConnect(address: String): ServerLinkCode? = unsupported()

    suspend fun libraries(session: ServerSession): List<ServerLibrary>

    suspend fun libraryPage(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle>

    /** A page of [library] narrowed and sorted by [filters], for filter rows on Home. */
    suspend fun filteredLibraryPage(
        session: ServerSession,
        library: ServerLibrary,
        filters: FilterRowFilters,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle> = unsupported()

    /** Genre names used in [library], for picking a filter row's genre. */
    suspend fun genres(session: ServerSession, library: ServerLibrary): List<String> = unsupported()

    suspend fun details(session: ServerSession, itemId: String): ServerItemDetails

    suspend fun candidates(session: ServerSession, itemId: String): List<ServerCandidate>

    suspend fun preparePlayback(session: ServerSession, request: ServerPlaybackRequest): ServerPlaybackSession

    suspend fun report(session: ServerSession, playback: ServerPlaybackSession, event: ServerPlaybackEvent) = Unit

    /** The chapters of [itemId], in the order the server lists them; empty when it has none. */
    suspend fun chapters(session: ServerSession, itemId: String): List<Chapter> = emptyList()

    /** The server's scrub thumbnails for [playback]'s item, or null when it has none (#659). */
    suspend fun seekThumbnails(session: ServerSession, playback: ServerPlaybackSession): ServerSeekThumbnails? = null

    /**
     * Ends a session that never reported START, freeing any transcode it holds without sending a
     * position: a STOP at 0 can overwrite the user's server-side resume point (#702).
     */
    suspend fun release(session: ServerSession, playback: ServerPlaybackSession) = Unit

    suspend fun signOut(session: ServerSession) = Unit

    /** The server's Live TV channels, in its own order; empty when it has no tuner or guide (#660). */
    suspend fun liveTvChannels(session: ServerSession): List<ServerLiveChannel> = emptyList()

    /** Programmes on [channelItemIds] that overlap [fromMs] to [toMs]. */
    suspend fun liveTvPrograms(
        session: ServerSession,
        channelItemIds: List<String>,
        fromMs: Long,
        toMs: Long
    ): List<ServerLiveProgram> = emptyList()

    /** Finished Live TV recordings, newest first; each plays like a library item. */
    suspend fun liveTvRecordings(session: ServerSession, limit: Int): List<ServerTitle> = emptyList()

    /** What is set to record of the programme [recordId] (#1690); null when this account can't record. */
    suspend fun liveTvSchedule(session: ServerSession, recordId: String): ServerLiveSchedule? = null

    /** Records the programme [recordId], or its whole series, with the server's own defaults. */
    suspend fun recordLiveTv(session: ServerSession, recordId: String, series: Boolean): Unit = unsupported()

    /** Takes back a recording by its id in [ServerLiveSchedule]; one under way stops. */
    suspend fun cancelLiveTvRecording(session: ServerSession, id: String, series: Boolean): Unit = unsupported()

    suspend fun collectionPage(
        session: ServerSession,
        collectionId: String,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle> = unsupported()

    suspend fun search(
        session: ServerSession,
        kind: ServerMediaKind,
        libraries: List<ServerLibrary>,
        query: String,
        limit: Int
    ): List<ServerTitle> = unsupported()

    suspend fun resumeItems(session: ServerSession, limit: Int): List<ServerTitle> = unsupported()

    /**
     * Titles the server itself considers like [itemId], for "More like this" on a server title
     * that has no IMDb or TMDB id to ask Trakt, Simkl or TMDB with (#655). Empty when the server
     * has no such list.
     */
    suspend fun similar(session: ServerSession, itemId: String, limit: Int): List<ServerTitle> = emptyList()

    suspend fun setPlayed(session: ServerSession, itemId: String, played: Boolean): Unit = unsupported()

    suspend fun externalIdIndex(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int
    ): ServerPage<ServerIndexEntry> = unsupported()

    /** Items of [library] that may be [query]; null when the server cannot look up a single title this way. */
    suspend fun lookupTitle(
        session: ServerSession,
        library: ServerLibrary,
        query: ServerTitleQuery
    ): List<ServerIndexEntry>? = null

    suspend fun findEpisode(
        session: ServerSession,
        seriesItemId: String,
        season: Int,
        episode: Int
    ): ServerEpisode? = unsupported()
}

data class ServerIndexEntry(
    val itemId: String,
    val ids: TrackingExternalIds,
    val year: Int? = null
)

data class ServerTitleQuery(
    val ids: TrackingExternalIds,
    val name: String?,
    val year: Int?,
    val originalName: String? = null
)

data class ServerEpisode(
    val itemId: String,
    val premiereDate: String?
)

fun ServerProvider.supports(capability: ServerCapability): Boolean = capability in capabilities

private fun unsupported(): Nothing = throw ServerException(ServerFailure.UNSUPPORTED)
