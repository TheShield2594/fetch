package com.fetch.tv.data.mediaserver.mediabrowser

import com.fetch.tv.core.player.Chapter
import com.fetch.tv.data.mediaserver.normalizeServerAddress
import com.fetch.tv.domain.model.FilterRowFilters
import com.fetch.tv.domain.model.FilterRowSort
import com.fetch.tv.domain.model.WatchedFilter
import com.fetch.tv.data.mediaserver.ServerCandidate
import com.fetch.tv.data.mediaserver.ServerCapability
import com.fetch.tv.data.mediaserver.ServerEpisode
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerIndexEntry
import com.fetch.tv.data.mediaserver.ServerItemDetails
import com.fetch.tv.data.mediaserver.ServerLibrary
import com.fetch.tv.data.mediaserver.ServerLinkCode
import com.fetch.tv.data.mediaserver.ServerLiveChannel
import com.fetch.tv.data.mediaserver.ServerLiveProgram
import com.fetch.tv.data.mediaserver.ServerLiveSchedule
import com.fetch.tv.data.mediaserver.ServerMediaKind
import com.fetch.tv.data.mediaserver.ServerPage
import com.fetch.tv.data.mediaserver.ServerPlayMethod
import com.fetch.tv.data.mediaserver.ServerPlaybackEvent
import com.fetch.tv.data.mediaserver.ServerPlaybackEventType
import com.fetch.tv.data.mediaserver.ServerPlaybackRequest
import com.fetch.tv.data.mediaserver.ServerPlaybackSession
import com.fetch.tv.data.mediaserver.ServerPlayerCapabilities
import com.fetch.tv.data.mediaserver.ServerQuality
import com.fetch.tv.data.mediaserver.ServerProvider
import com.fetch.tv.data.mediaserver.ServerSeekThumbnails
import com.fetch.tv.data.mediaserver.ServerSession
import com.fetch.tv.data.mediaserver.ServerSignIn
import com.fetch.tv.data.mediaserver.ServerTitle
import com.fetch.tv.data.mediaserver.ServerTitleQuery
import com.fetch.tv.data.mediaserver.ServerTrack
import com.fetch.tv.data.mediaserver.isAtLeastVersion
import com.fetch.tv.data.mediaserver.verifiedTitleMatches
import com.fetch.tv.domain.model.Subtitle
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject

internal data class Endpoint(
    val path: String,
    val query: Map<String, String> = emptyMap()
)

internal abstract class MediaBrowserProvider(
    private val authorizationHeader: String,
    private val apiPath: String,
    http: OkHttpClient,
    identity: ServerClientIdentity
) : ServerProvider {
    override val capabilities: Set<ServerCapability> = ServerCapability.entries.toSet()

    private val client = MediaBrowserClient(authorizationHeader, http, identity)
    private val aioStreamsServers = ConcurrentHashMap<String, Boolean>()
    private val libraryGenres = ConcurrentHashMap<String, String>()

    protected abstract fun viewsEndpoint(userId: String): Endpoint

    protected abstract fun itemsEndpoint(userId: String): Endpoint

    protected abstract fun itemEndpoint(userId: String, itemId: String): Endpoint

    protected abstract fun resumeEndpoint(userId: String): Endpoint

    protected abstract fun playedEndpoint(userId: String, itemId: String): Endpoint

    internal open fun isSupported(info: PublicInfo): Boolean = isSupportedVersion(info.version)

    override suspend fun signIn(address: String, username: String, password: String): ServerSignIn {
        val (baseUrl, info) = supportedServer(address)
        val response = client.execute(
            method = "POST",
            baseUrl = baseUrl + apiPath,
            path = "/Users/AuthenticateByName",
            token = null,
            body = client.json.encodeToString(AuthRequest.serializer(), AuthRequest(username, password))
        )
        return signInFrom(response, baseUrl, info, fallbackUserName = username)
    }

    /** Quick Connect requests waiting for approval, by secret: the server each was made on. */
    private val quickConnects = ConcurrentHashMap<String, Pair<String, PublicInfo>>()

    override suspend fun startQuickConnect(address: String): ServerLinkCode? {
        if (!supportsQuickConnect) return super.startQuickConnect(address)
        val (baseUrl, info) = supportedServer(address)
        // Turned off by the server's admin: false here, and Initiate would answer 401.
        val enabled = try {
            client.execute("GET", baseUrl + apiPath, "/QuickConnect/Enabled", token = null).body.trim()
        } catch (error: ServerException) {
            if (error.failure == ServerFailure.NOT_FOUND) return null
            throw error
        }
        if (!enabled.equals("true", ignoreCase = true)) return null
        val started = client.json.decodeFromString(
            QuickConnectResult.serializer(),
            client.execute("POST", baseUrl + apiPath, "/QuickConnect/Initiate", token = null).body
        )
        val secret = started.secret?.takeIf { it.isNotBlank() } ?: throw ServerException(ServerFailure.FAILED)
        val code = started.code?.takeIf { it.isNotBlank() } ?: throw ServerException(ServerFailure.FAILED)
        quickConnects[secret] = baseUrl to info
        return ServerLinkCode(
            id = secret,
            code = code,
            displayUrl = baseUrl,
            // The server's own Quick Connect page, for a phone on the same network.
            qrUrl = "$baseUrl/web/#/quickconnect",
            expiresAtEpochMs = System.currentTimeMillis() + QUICK_CONNECT_LIFETIME_MS,
            pollIntervalMs = QUICK_CONNECT_POLL_INTERVAL_MS
        )
    }

    /**
     * Null while the Quick Connect request [link] waits for approval; the sign-in once it is
     * approved. A request the server no longer knows has expired, which the caller reads from
     * [ServerFailure.AUTH_REQUIRED] as it does an expired link code.
     */
    override suspend fun completeLink(link: ServerLinkCode): List<ServerSignIn>? {
        val (baseUrl, info) = quickConnects[link.id] ?: return super.completeLink(link)
        val state = try {
            client.get(baseUrl + apiPath, "/QuickConnect/Connect", QuickConnectResult.serializer(), query = mapOf("secret" to link.id))
        } catch (error: ServerException) {
            if (error.failure == ServerFailure.NOT_FOUND || error.failure == ServerFailure.AUTH_REQUIRED) {
                quickConnects.remove(link.id)
                throw ServerException(ServerFailure.AUTH_REQUIRED)
            }
            throw error
        }
        if (!state.authenticated) return null
        val response = client.execute(
            method = "POST",
            baseUrl = baseUrl + apiPath,
            path = "/Users/AuthenticateWithQuickConnect",
            token = null,
            body = client.json.encodeToString(QuickConnectAuthRequest.serializer(), QuickConnectAuthRequest(link.id))
        )
        quickConnects.remove(link.id)
        return listOf(signInFrom(response, baseUrl, info, fallbackUserName = ""))
    }

    /** The server at [address], after any redirect, checked to be one this provider supports. */
    private suspend fun supportedServer(address: String): Pair<String, PublicInfo> {
        val normalized = normalizeServerAddress(address, apiPath) ?: throw ServerException(ServerFailure.NOT_FOUND)
        val server = publicInfo(normalized)
        if (!isSupported(server.second)) throw ServerException(ServerFailure.UNSUPPORTED)
        return server
    }

    private fun signInFrom(response: ApiResponse, baseUrl: String, info: PublicInfo, fallbackUserName: String): ServerSignIn {
        val result = client.json.decodeFromString(AuthResult.serializer(), response.body)
        val user = result.user ?: throw ServerException(ServerFailure.AUTH_REQUIRED)
        val token = result.accessToken?.takeIf { it.isNotBlank() } ?: throw ServerException(ServerFailure.AUTH_REQUIRED)
        val serverId = result.serverId ?: info.id ?: throw ServerException(ServerFailure.FAILED)
        return ServerSignIn(
            address = baseUrl,
            serverName = info.serverName?.takeIf { it.isNotBlank() } ?: baseUrl.toHttpUrl().host,
            serverId = serverId,
            userId = user.id,
            userName = user.name ?: fallbackUserName,
            token = token
        )
    }

    private suspend fun publicInfo(baseUrl: String): Pair<String, PublicInfo> {
        val path = "/System/Info/Public"
        val response = client.execute("GET", baseUrl + apiPath, path, token = null, allowRedirect = true)
        if (response.status in 300..399) {
            val redirected = response.location
                ?.substringBefore(apiPath + path)
                ?.let { normalizeServerAddress(it, apiPath) }
                ?.takeIf { it != baseUrl }
                ?: throw ServerException(ServerFailure.FAILED)
            val retried = client.execute("GET", redirected + apiPath, path, token = null)
            return redirected to client.json.decodeFromString(PublicInfo.serializer(), retried.body)
        }
        return baseUrl to client.json.decodeFromString(PublicInfo.serializer(), response.body)
    }

    override suspend fun signOut(session: ServerSession) {
        client.execute("POST", session.apiRoot, "/Sessions/Logout", session.token)
    }

    override suspend fun libraries(session: ServerSession): List<ServerLibrary> =
        get(session, viewsEndpoint(session.userId), ItemsResult.serializer())
            .items
            .mapNotNull { view ->
                val kind = libraryKind(view.collectionType, view.type) ?: return@mapNotNull null
                ServerLibrary(id = view.id, name = view.name.orEmpty(), kind = kind)
            }

    override suspend fun libraryPage(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle> {
        val key = "${session.connection.id}:${library.id}"
        var result = libraryItems(session, library, start, limit, libraryGenres[key])
        if (result.items.isEmpty() && start == 0 && !libraryGenres.containsKey(key) && library.kind != ServerMediaKind.COLLECTION) {
            val genre = firstGenre(session, library).orEmpty()
            libraryGenres[key] = genre
            if (genre.isNotEmpty()) result = libraryItems(session, library, start, limit, genre)
        }
        val mapper = mapper(session)
        return ServerPage(result.items.mapNotNull(mapper::title), result.totalRecordCount)
    }

    private suspend fun libraryItems(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int,
        genreId: String?
    ): ItemsResult = get(
        session,
        itemsEndpoint(session.userId),
        ItemsResult.serializer(),
        itemQuery(library) + mapOf(
            "genreIds" to genreId?.takeIf { it.isNotEmpty() },
            "sortBy" to if (library.kind == ServerMediaKind.COLLECTION) "SortName" else "DateCreated,SortName",
            "sortOrder" to if (library.kind == ServerMediaKind.COLLECTION) "Ascending" else "Descending",
            "startIndex" to start.toString(),
            "limit" to limit.toString(),
            "enableTotalRecordCount" to "true"
        )
    )

    override suspend fun filteredLibraryPage(
        session: ServerSession,
        library: ServerLibrary,
        filters: FilterRowFilters,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            itemQuery(library) + filterQuery(filters) + mapOf(
                "startIndex" to start.toString(),
                "limit" to limit.toString(),
                "enableTotalRecordCount" to "true"
            )
        )
        val mapper = mapper(session)
        return ServerPage(result.items.mapNotNull(mapper::title), result.totalRecordCount)
    }

    override suspend fun genres(session: ServerSession, library: ServerLibrary): List<String> =
        get(
            session,
            Endpoint("/Genres"),
            ItemsResult.serializer(),
            mapOf("parentId" to library.id, "userId" to session.userId, "sortBy" to "SortName")
        ).items.mapNotNull { it.name?.takeIf(String::isNotBlank) }.distinct()

    private suspend fun firstGenre(session: ServerSession, library: ServerLibrary): String? =
        get(
            session,
            Endpoint("/Genres"),
            ItemsResult.serializer(),
            mapOf("parentId" to library.id, "userId" to session.userId, "limit" to "1")
        ).items.firstOrNull()?.id

    override suspend fun collectionPage(
        session: ServerSession,
        collectionId: String,
        start: Int,
        limit: Int
    ): ServerPage<ServerTitle> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to collectionId,
                "fields" to LIST_FIELDS,
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop,Logo",
                "startIndex" to start.toString(),
                "limit" to limit.toString(),
                "enableTotalRecordCount" to "true"
            )
        )
        return ServerPage(result.items.mapNotNull(mapper(session)::title), result.totalRecordCount)
    }

    override suspend fun search(
        session: ServerSession,
        kind: ServerMediaKind,
        libraries: List<ServerLibrary>,
        query: String,
        limit: Int
    ): List<ServerTitle> {
        val scopes = if (isAioStreams(session)) listOf(null) else libraries
        val items = coroutineScope {
            scopes.map { library ->
                async {
                    get(
                        session,
                        itemsEndpoint(session.userId),
                        ItemsResult.serializer(),
                        mapOf(
                            "parentId" to library?.id,
                            "recursive" to "true",
                            "includeItemTypes" to kind.itemType(),
                            "searchTerm" to query,
                            "limit" to limit.toString(),
                            "fields" to LIST_FIELDS,
                            "imageTypeLimit" to "1",
                            "enableImageTypes" to "Primary,Backdrop,Logo"
                        )
                    ).items
                }
            }.awaitAll().flatten()
        }
        return items.mapNotNull(mapper(session)::title).distinctBy { it.preview.id }.take(limit)
    }

    private suspend fun isAioStreams(session: ServerSession): Boolean {
        aioStreamsServers[session.apiRoot]?.let { return it }
        val detected = try {
            publicInfo(session.connection.address).second.aioStreams != null
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return false
        }
        aioStreamsServers[session.apiRoot] = detected
        return detected
    }

    override suspend fun resumeItems(session: ServerSession, limit: Int): List<ServerTitle> {
        val result = get(
            session,
            resumeEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "limit" to limit.toString(),
                "mediaTypes" to "Video",
                "fields" to LIST_FIELDS,
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop,Logo,Thumb"
            )
        )
        val libraries = session.connection.selectedLibraries
        return result.items
            .mapNotNull(mapper(session)::resumeTitle)
            .filter { title ->
                val kind = ServerMediaKind.fromContentType(title.preview.apiType)
                kind != null && libraries.any { it.holds(kind) }
            }
            .distinctBy { it.preview.id }
    }

    override suspend fun similar(session: ServerSession, itemId: String, limit: Int): List<ServerTitle> {
        // Jellyfin and Emby both serve /Items/{id}/Similar; userId scopes it to what this user may see.
        val result = get(
            session,
            Endpoint("/Items/${pathSegment(itemId)}/Similar"),
            ItemsResult.serializer(),
            mapOf(
                "userId" to session.userId,
                "limit" to limit.toString(),
                "fields" to LIST_FIELDS,
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop,Logo"
            )
        )
        return result.items.mapNotNull(mapper(session)::title).distinctBy { it.preview.id }.take(limit)
    }

    override suspend fun details(session: ServerSession, itemId: String): ServerItemDetails {
        val item = item(session, itemId, DETAIL_FIELDS)
        val episodes = if (item.mediaKind() == ServerMediaKind.SERIES) {
            get(
                session,
                Endpoint("/Shows/${pathSegment(itemId)}/Episodes"),
                ItemsResult.serializer(),
                mapOf(
                    "userId" to session.userId,
                    "fields" to "Overview,ProviderIds",
                    "enableUserData" to "true"
                )
            ).items
        } else {
            emptyList()
        }
        val mapper = mapper(session)
        return ServerItemDetails(
            meta = mapper.details(item, episodes),
            externalIds = item.externalIds(),
            userStates = (if (episodes.isEmpty()) listOf(item) else episodes).mapNotNull(mapper::userState)
        )
    }

    override suspend fun candidates(session: ServerSession, itemId: String): List<ServerCandidate> =
        mapper(session).candidates(item(session, itemId, "MediaSources"))

    override suspend fun setPlayed(session: ServerSession, itemId: String, played: Boolean) {
        val endpoint = playedEndpoint(session.userId, itemId)
        client.execute(
            method = if (played) "POST" else "DELETE",
            baseUrl = session.apiRoot,
            path = endpoint.path,
            token = session.token,
            query = endpoint.query
        )
    }

    override suspend fun externalIdIndex(
        session: ServerSession,
        library: ServerLibrary,
        start: Int,
        limit: Int
    ): ServerPage<ServerIndexEntry> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to library.id,
                "recursive" to "true",
                "includeItemTypes" to library.kind.itemType(),
                "fields" to "ProviderIds",
                "enableImages" to "false",
                "enableUserData" to "false",
                "startIndex" to start.toString(),
                "limit" to limit.toString(),
                "enableTotalRecordCount" to "true"
            )
        )
        return ServerPage(
            items = result.items.map { ServerIndexEntry(itemId = it.id, ids = it.externalIds()) },
            totalCount = result.totalRecordCount
        )
    }

    /** Query that narrows a library to [query]'s title; null when this server cannot filter for it. */
    protected abstract fun titleLookupQuery(query: ServerTitleQuery): Map<String, String>?

    /** A second query to try once when the first one found nothing with [query]'s ids; null when there is none. */
    protected open fun titleRetryQuery(query: ServerTitleQuery): Map<String, String>? = null

    override suspend fun lookupTitle(
        session: ServerSession,
        library: ServerLibrary,
        query: ServerTitleQuery
    ): List<ServerIndexEntry>? {
        val filter = titleLookupQuery(query) ?: return null
        val found = titleEntries(session, library, filter)
        if (verifiedTitleMatches(found, query).isNotEmpty()) return found
        val retry = titleRetryQuery(query)?.let { titleEntries(session, library, it) }.orEmpty()
        // A full page may have cut off the title; null lets the matcher use the full index.
        return (found + retry).takeUnless {
            verifiedTitleMatches(it, query).isEmpty() && (found.size >= TITLE_LOOKUP_LIMIT || retry.size >= TITLE_LOOKUP_LIMIT)
        }
    }

    private suspend fun titleEntries(
        session: ServerSession,
        library: ServerLibrary,
        filter: Map<String, String>
    ): List<ServerIndexEntry> {
        val result = get(
            session,
            itemsEndpoint(session.userId),
            ItemsResult.serializer(),
            mapOf(
                "parentId" to library.id,
                "recursive" to "true",
                "includeItemTypes" to library.kind.itemType(),
                "fields" to "ProviderIds,ProductionYear",
                "enableImages" to "false",
                "enableUserData" to "false",
                "limit" to TITLE_LOOKUP_LIMIT.toString()
            ) + filter
        )
        return result.items.map { ServerIndexEntry(itemId = it.id, ids = it.externalIds(), year = it.productionYear) }
    }

    override suspend fun findEpisode(
        session: ServerSession,
        seriesItemId: String,
        season: Int,
        episode: Int
    ): ServerEpisode? {
        val matches = get(
            session,
            Endpoint("/Shows/${pathSegment(seriesItemId)}/Episodes"),
            ItemsResult.serializer(),
            mapOf(
                "userId" to session.userId,
                "season" to season.toString(),
                "fields" to "PremiereDate",
                "enableImages" to "false",
                "enableUserData" to "false"
            )
        ).items.filter { item ->
            item.parentIndexNumber == season &&
                item.indexNumber == episode &&
                (item.indexNumberEnd == null || item.indexNumberEnd == episode) &&
                !item.isMissing
        }
        return matches.singleOrNull()?.let { ServerEpisode(itemId = it.id, premiereDate = it.premiereDate) }
    }

    override suspend fun preparePlayback(
        session: ServerSession,
        request: ServerPlaybackRequest
    ): ServerPlaybackSession {
        val itemId = request.target.item.itemId
        val body = PlaybackInfoRequest(
            userId = session.userId,
            mediaSourceId = request.target.mediaSourceId,
            audioStreamIndex = request.audioStreamIndex,
            subtitleStreamIndex = request.subtitleStreamIndex,
            maxStreamingBitrate = request.capabilities.maxStreamingBitrate,
            enableDirectPlay = request.capabilities.allowDirectPlay,
            // A Live TV channel's source has to be opened before it plays; the server ignores
            // this for anything that isn't live (#660).
            autoOpenLiveStream = true,
            deviceProfile = deviceProfile(request.capabilities)
        )
        val response = client.execute(
            method = "POST",
            baseUrl = session.apiRoot,
            path = "/Items/${pathSegment(itemId)}/PlaybackInfo",
            token = session.token,
            query = mapOf(
                "userId" to session.userId,
                "mediaSourceId" to body.mediaSourceId,
                "audioStreamIndex" to body.audioStreamIndex?.toString(),
                "subtitleStreamIndex" to body.subtitleStreamIndex?.toString(),
                "maxStreamingBitrate" to body.maxStreamingBitrate.toString(),
                "enableDirectPlay" to body.enableDirectPlay.toString()
            ),
            body = client.json.encodeToString(PlaybackInfoRequest.serializer(), body)
        )
        val info = client.json.decodeFromString(PlaybackInfoResult.serializer(), response.body)
        return playbackSession(session, request, info, client.deviceId)
    }

    internal fun playbackSession(
        session: ServerSession,
        request: ServerPlaybackRequest,
        info: PlaybackInfoResult,
        deviceId: String
    ): ServerPlaybackSession {
        val itemId = request.target.item.itemId
        when (info.errorCode) {
            null -> Unit
            "NotAllowed" -> throw ServerException(ServerFailure.FORBIDDEN)
            else -> throw ServerException(ServerFailure.UNSUPPORTED, info.errorCode)
        }
        val source = info.mediaSources.firstOrNull { it.id == request.target.mediaSourceId }
            ?: info.mediaSources.firstOrNull { !it.isPlaceholder }
            ?: throw ServerException(ServerFailure.NOT_FOUND)
        // The server is told the limit and offers a transcode for what is over it; one that still
        // says the file can play as it is is held to it here.
        val overLimit = source.transcodingUrl != null && source.bitrate != null &&
            ServerQuality.isOver(source.bitrate, request.capabilities.maxBitrateKbps)
        val (url, method) = when {
            source.supportsDirectPlay && request.capabilities.allowDirectPlay && !overLimit -> buildUrl(
                session.apiRoot,
                "/Videos/${pathSegment(itemId)}/stream",
                mapOf(
                    "static" to "true",
                    "mediaSourceId" to source.id,
                    "playSessionId" to info.playSessionId,
                    "deviceId" to deviceId,
                    "tag" to source.eTag,
                    "liveStreamId" to source.liveStreamId,
                    API_KEY to session.token
                )
            ) to ServerPlayMethod.DIRECT_PLAY

            source.transcodingUrl != null -> withApiKey(session.resolve(source.transcodingUrl), session.token) to
                if (source.supportsDirectStream) ServerPlayMethod.DIRECT_STREAM else ServerPlayMethod.TRANSCODE

            else -> throw ServerException(ServerFailure.UNSUPPORTED)
        }
        val subtitles = source.mediaStreams
            .filter { it.type.equals("Subtitle", ignoreCase = true) && it.deliveryMethod.equals("External", ignoreCase = true) }
            .mapNotNull { stream ->
                val deliveryUrl = stream.deliveryUrl ?: return@mapNotNull null
                Subtitle(
                    id = "${source.id}:${stream.index ?: deliveryUrl}",
                    url = withApiKey(session.resolve(deliveryUrl), session.token),
                    lang = stream.language ?: "und",
                    addonName = stream.displayTitle ?: displayName,
                    addonLogo = null,
                    isStreamProvided = true
                )
            }
        return ServerPlaybackSession(
            target = request.target,
            mediaSourceId = source.id,
            url = url,
            headers = emptyMap(),
            subtitles = subtitles,
            playSessionId = info.playSessionId,
            playMethod = method,
            audioTracks = audioTracks(source, url, request.audioStreamIndex),
            burnInSubtitles = burnInSubtitles(source, url),
            transcodeReasons = transcodeReasons(url)
        )
    }

    private fun audioTracks(source: MediaSource, url: String, requestedIndex: Int?): List<ServerTrack> {
        val selected = queryValue(url, "AudioStreamIndex")?.toIntOrNull() ?: requestedIndex ?: source.defaultAudioStreamIndex
        return source.mediaStreams
            .filter { it.type.equals("Audio", ignoreCase = true) }
            .mapNotNull { it.track(selected) }
    }

    private fun burnInSubtitles(source: MediaSource, url: String): List<ServerTrack> {
        val selected = queryValue(url, "SubtitleStreamIndex")?.toIntOrNull()
        return source.mediaStreams
            .filter { it.type.equals("Subtitle", ignoreCase = true) && it.deliveryMethod.equals("Encode", ignoreCase = true) }
            .mapNotNull { it.track(selected) }
    }

    private fun MediaStream.track(selected: Int?): ServerTrack? {
        val index = index ?: return null
        return ServerTrack(
            index = index,
            label = displayTitle ?: language ?: index.toString(),
            language = language,
            selected = index == selected
        )
    }

    private fun transcodeReasons(url: String): List<String> =
        queryValue(url, "TranscodeReasons")
            ?.let { URLDecoder.decode(it, "UTF-8") }
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()

    override suspend fun report(
        session: ServerSession,
        playback: ServerPlaybackSession,
        event: ServerPlaybackEvent
    ) {
        val path = when (event.type) {
            ServerPlaybackEventType.START -> "/Sessions/Playing"
            ServerPlaybackEventType.STOP -> "/Sessions/Playing/Stopped"
            else -> "/Sessions/Playing/Progress"
        }
        val report = PlaybackReport(
            itemId = playback.target.item.itemId,
            mediaSourceId = playback.mediaSourceId,
            playSessionId = playback.playSessionId,
            positionTicks = event.positionMs.coerceAtLeast(0L) * TICKS_PER_MS,
            isPaused = event.isPaused,
            playMethod = playback.playMethod.wireName,
            eventName = when (event.type) {
                ServerPlaybackEventType.PAUSE -> "Pause"
                ServerPlaybackEventType.RESUME -> "Unpause"
                ServerPlaybackEventType.PROGRESS -> "TimeUpdate"
                else -> null
            }
        )
        client.execute(
            method = "POST",
            baseUrl = session.apiRoot,
            path = path,
            token = session.token,
            body = client.json.encodeToString(PlaybackReport.serializer(), report)
        )
    }

    override suspend fun chapters(session: ServerSession, itemId: String): List<Chapter> =
        item(session, itemId, "Chapters").chapters.toChapters()

    /**
     * Jellyfin's trickplay tiles (10.9+), when the server has made them for this media source
     * (#659). Emby overrides this with its BIF index.
     */
    override suspend fun seekThumbnails(session: ServerSession, playback: ServerPlaybackSession): ServerSeekThumbnails? {
        val itemId = playback.target.item.itemId
        val trickplay = item(session, itemId, "Trickplay").trickplay
        val (sourceId, layouts) = trickplay[playback.mediaSourceId]?.let { playback.mediaSourceId to it }
            ?: trickplay.entries.firstOrNull()?.toPair()
            ?: return null
        val chosen = TrickplayChoice.pick(layouts.values.toList()) ?: return null
        val mediaSource = java.net.URLEncoder.encode(sourceId, Charsets.UTF_8.name())
        // The route names the media source the layout belongs to: an alternate version is its own
        // item to Jellyfin, which reads the tiles of the route item and ignores mediaSourceId.
        return ServerSeekThumbnails.Tiles(
            tileUrl = "${session.apiRoot}/Videos/${pathSegment(sourceId)}/Trickplay/${chosen.width}/{index}.jpg?mediaSourceId=$mediaSource",
            headers = authorizationHeaders(session),
            width = chosen.width,
            height = chosen.height,
            columns = chosen.tileWidth,
            rows = chosen.tileHeight,
            thumbnailCount = chosen.thumbnailCount,
            intervalMs = chosen.interval
        )
    }

    /** The headers that authorise a plain image or file request to the server as this user. */
    protected fun authorizationHeaders(session: ServerSession): Map<String, String> =
        mapOf(authorizationHeader to client.authorizationValue(session.token))

    /** [path] on the server's API root, for subclasses that build their own URLs. */
    protected fun apiUrl(session: ServerSession, path: String): String = session.apiRoot + path

    override suspend fun release(session: ServerSession, playback: ServerPlaybackSession) {
        if (playback.playMethod == ServerPlayMethod.DIRECT_PLAY) return
        val playSessionId = playback.playSessionId ?: return
        // Ends the transcode without reporting a position, which could overwrite the resume point (#702).
        client.execute(
            method = "DELETE",
            baseUrl = session.apiRoot,
            path = "/Videos/ActiveEncodings",
            token = session.token,
            query = mapOf("deviceId" to client.deviceId, "playSessionId" to playSessionId)
        )
    }

    internal fun isSupportedVersion(version: String?): Boolean = isAtLeastVersion(version, minimumVersion)

    // ─── Live TV (#660). Jellyfin and Emby share these routes. ───

    override suspend fun liveTvChannels(session: ServerSession): List<ServerLiveChannel> {
        val result = get(
            session,
            Endpoint("/LiveTv/Channels"),
            ItemsResult.serializer(),
            mapOf(
                "userId" to session.userId,
                "addCurrentProgram" to "true",
                "enableImageTypes" to "Primary",
                "imageTypeLimit" to "1",
                "enableTotalRecordCount" to "false",
                "limit" to MAX_LIVE_CHANNELS.toString()
            )
        )
        val mapper = mapper(session)
        return result.items.map(mapper::liveChannel)
    }

    override suspend fun liveTvPrograms(
        session: ServerSession,
        channelItemIds: List<String>,
        fromMs: Long,
        toMs: Long
    ): List<ServerLiveProgram> {
        if (channelItemIds.isEmpty()) return emptyList()
        val mapper = mapper(session)
        // A long channel list goes in batches, so the query string stays a sensible length.
        return channelItemIds.chunked(PROGRAM_CHANNEL_BATCH).flatMap { batch ->
            get(
                session,
                Endpoint("/LiveTv/Programs"),
                ItemsResult.serializer(),
                mapOf(
                    "userId" to session.userId,
                    "channelIds" to batch.joinToString(","),
                    "minEndDate" to java.time.Instant.ofEpochMilli(fromMs).toString(),
                    "maxStartDate" to java.time.Instant.ofEpochMilli(toMs).toString(),
                    "sortBy" to "StartDate",
                    "enableImageTypes" to "Primary,Thumb,Backdrop",
                    "imageTypeLimit" to "1",
                    "enableTotalRecordCount" to "false",
                    "fields" to "Overview,Genres"
                )
            ).items.mapNotNull { mapper.liveProgram(it) }
        }
    }

    override suspend fun liveTvRecordings(session: ServerSession, limit: Int): List<ServerTitle> {
        val result = get(
            session,
            Endpoint("/LiveTv/Recordings"),
            ItemsResult.serializer(),
            mapOf(
                "userId" to session.userId,
                "limit" to limit.toString(),
                "fields" to "Overview",
                "enableImageTypes" to "Primary,Backdrop",
                "imageTypeLimit" to "1",
                "enableTotalRecordCount" to "false"
            )
        )
        val mapper = mapper(session)
        return result.items.map(mapper::recording)
    }

    override suspend fun liveTvSchedule(session: ServerSession, recordId: String): ServerLiveSchedule? {
        val timers = try {
            get(session, Endpoint("/LiveTv/Timers"), LiveTvTimers.serializer())
        } catch (error: ServerException) {
            if (error.failure == ServerFailure.FORBIDDEN || error.failure == ServerFailure.NOT_FOUND) return null
            throw error
        }
        val timer = timers.items.firstOrNull { it.isPending && sameId(it.programId, recordId) }
        return ServerLiveSchedule(
            recordingId = timer?.id?.takeIf { it.isNotBlank() },
            seriesId = timer?.seriesTimerId?.takeIf { it.isNotBlank() }
        )
    }

    /** The server fills in a timer for the programme (padding, priority), which is sent back as it is. */
    override suspend fun recordLiveTv(session: ServerSession, recordId: String, series: Boolean) {
        val defaults = get(session, Endpoint("/LiveTv/Timers/Defaults"), JsonObject.serializer(), mapOf("programId" to recordId))
        client.execute(
            method = "POST",
            baseUrl = session.apiRoot,
            path = if (series) "/LiveTv/SeriesTimers" else "/LiveTv/Timers",
            token = session.token,
            body = client.json.encodeToString(JsonObject.serializer(), defaults)
        )
    }

    override suspend fun cancelLiveTvRecording(session: ServerSession, id: String, series: Boolean) {
        client.execute(
            method = "DELETE",
            baseUrl = session.apiRoot,
            path = (if (series) "/LiveTv/SeriesTimers/" else "/LiveTv/Timers/") + pathSegment(id),
            token = session.token
        )
    }

    /** Ids are GUIDs, written with or without dashes. */
    private fun sameId(a: String?, b: String): Boolean = a?.replace("-", "").equals(b.replace("-", ""), ignoreCase = true)

    private suspend fun item(session: ServerSession, itemId: String, fields: String): BaseItem =
        get(session, itemEndpoint(session.userId, itemId), BaseItem.serializer(), mapOf("fields" to fields))

    private suspend fun <T> get(
        session: ServerSession,
        endpoint: Endpoint,
        deserializer: DeserializationStrategy<T>,
        query: Map<String, String?> = emptyMap()
    ): T = client.get(session.apiRoot, endpoint.path, deserializer, session.token, endpoint.query + query)

    private fun mapper(session: ServerSession) = MediaBrowserMapper(session.apiRoot, session.connection.id)

    private fun itemQuery(library: ServerLibrary): Map<String, String?> = mapOf(
        "parentId" to library.id,
        "recursive" to (library.kind != ServerMediaKind.COLLECTION).toString(),
        "includeItemTypes" to library.kind.itemType().takeUnless { library.kind == ServerMediaKind.COLLECTION },
        "fields" to LIST_FIELDS,
        "imageTypeLimit" to "1",
        "enableImageTypes" to "Primary,Backdrop,Logo"
    )

    private fun filterQuery(filters: FilterRowFilters): Map<String, String?> = mapOf(
        // Genre names may hold commas; the API splits this list on "|".
        "genres" to filters.genre,
        "minPremiereDate" to filters.yearFrom?.let { "$it-01-01T00:00:00Z" },
        "maxPremiereDate" to filters.yearTo?.let { "$it-12-31T23:59:59Z" },
        "isPlayed" to when (filters.watched) {
            WatchedFilter.ANY -> null
            WatchedFilter.WATCHED -> "true"
            WatchedFilter.UNWATCHED -> "false"
        },
        "minCommunityRating" to filters.minRating?.toString(),
        "sortBy" to when (filters.sort) {
            FilterRowSort.DATE_ADDED -> "DateCreated,SortName"
            FilterRowSort.TITLE -> "SortName"
            FilterRowSort.RELEASE_DATE -> "PremiereDate,ProductionYear,SortName"
            FilterRowSort.RATING -> "CommunityRating,SortName"
            FilterRowSort.RANDOM -> "Random"
        },
        "sortOrder" to if (filters.descending) "Descending" else "Ascending"
    )

    private val ServerSession.userId: String
        get() = connection.remoteUserId

    private val ServerSession.apiRoot: String
        get() = connection.address + apiPath

    private fun ServerSession.resolve(serverUrl: String): String =
        if (apiPath.isNotEmpty() && serverUrl.startsWith(apiPath, ignoreCase = true)) {
            connection.address + serverUrl
        } else {
            apiRoot + serverUrl
        }

    private fun ServerMediaKind.itemType(): String = when (this) {
        ServerMediaKind.MOVIE -> "Movie"
        ServerMediaKind.SERIES -> "Series"
        ServerMediaKind.COLLECTION -> "BoxSet"
        ServerMediaKind.MIXED -> "Movie,Series"
    }

    /** What the server may send at most, in bps: "Media server quality", or as good as no limit. */
    private val ServerPlayerCapabilities.maxStreamingBitrate: Long
        get() = maxBitrateKbps?.let { it * 1_000L } ?: MAX_STREAMING_BITRATE

    private fun deviceProfile(capabilities: ServerPlayerCapabilities) = DeviceProfile(
        name = "Fetch",
        maxStreamingBitrate = capabilities.maxStreamingBitrate,
        directPlayProfiles = if (capabilities.allowDirectPlay) {
            listOf(DirectPlayProfile())
        } else {
            listOf(
                DirectPlayProfile(
                    container = "mp4,m4v,mkv,webm,mov",
                    videoCodec = "h264,hevc,vp8,vp9,av1",
                    audioCodec = "aac,mp3,ac3,eac3,flac,opus,vorbis"
                )
            )
        },
        transcodingProfiles = listOf(
            TranscodingProfile(
                container = "ts",
                videoCodec = "hevc,h264",
                audioCodec = "ac3,eac3,aac,mp3",
                protocol = "hls"
            )
        ),
        subtitleProfiles = EMBEDDED_SUBTITLES.map { SubtitleProfile(format = it, method = "Embed") } +
            TEXT_SUBTITLES.map { SubtitleProfile(format = it, method = "External") } +
            IMAGE_SUBTITLES.map { SubtitleProfile(format = it, method = "Encode") }
    )

    private fun withApiKey(url: String, token: String): String {
        if (queryValue(url, API_KEY) != null || queryValue(url, "ApiKey") != null) return url
        return url + (if ('?' in url) "&" else "?") + "$API_KEY=$token"
    }

    private fun queryValue(url: String, name: String): String? =
        url.substringAfter('?', "")
            .split('&')
            .firstOrNull { it.substringBefore('=').equals(name, ignoreCase = true) }
            ?.substringAfter('=', "")

    private companion object {
        const val API_KEY = "api_key"
        const val TITLE_LOOKUP_LIMIT = 20
        // Live TV (#660): a big IPTV line-up is hundreds of channels; the guide asks for them in batches.
        const val MAX_LIVE_CHANNELS = 1000
        const val PROGRAM_CHANNEL_BATCH = 50
        const val MAX_STREAMING_BITRATE = 1_000_000_000L
        const val LIST_FIELDS = "Overview,Genres,ProviderIds,PremiereDate"
        const val DETAIL_FIELDS = "Overview,Genres,ProviderIds,People,Studios,PremiereDate,EndDate"
        val TEXT_SUBTITLES = listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt")
        val IMAGE_SUBTITLES = listOf("pgssub", "dvdsub", "dvbsub")
        val EMBEDDED_SUBTITLES = TEXT_SUBTITLES + "mov_text" + IMAGE_SUBTITLES
    }
}

/** Which trickplay width to use for the seek bubble (#659). */
internal object TrickplayChoice {
    /** The bubble is about 320 px wide: the smallest layout at least this wide reads well there. */
    private const val MIN_WIDTH = 240

    fun pick(layouts: List<TrickplayInfo>): TrickplayInfo? {
        val usable = layouts.filter { it.isUsable }
        return usable.filter { it.width >= MIN_WIDTH }.minByOrNull { it.width }
            ?: usable.maxByOrNull { it.width }
    }
}

/** Jellyfin forgets a Quick Connect request after ten minutes. */
private const val QUICK_CONNECT_LIFETIME_MS = 10 * 60_000L
private const val QUICK_CONNECT_POLL_INTERVAL_MS = 5_000L
