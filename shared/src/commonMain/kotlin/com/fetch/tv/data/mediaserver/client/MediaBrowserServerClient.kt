package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.core.util.epochMillisToIsoInstant
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.isAtLeastVersion
import com.fetch.tv.data.mediaserver.normalizeServerAddress
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.Meta
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.Video
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.roundToLong
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Jellyfin and Emby, which share the MediaBrowser API. Emby serves it under `/emby` and reads
 * the client identity from `X-Emby-Authorization`; the user-scoped endpoints also differ.
 */
@OptIn(ExperimentalUuidApi::class)
class MediaBrowserServerClient(
    override val kind: ServerKind,
    private val http: HttpTransport,
    private val client: ServerClientInfo
) : MediaServerClient {
    init {
        require(kind == ServerKind.JELLYFIN || kind == ServerKind.EMBY) { "Not a MediaBrowser server: $kind" }
    }

    private val emby = kind == ServerKind.EMBY
    private val apiPath = if (emby) "/emby" else ""
    private val authHeader = if (emby) "X-Emby-Authorization" else "Authorization"
    private val minimumVersion = if (emby) "4.7" else "10.9"

    private val deviceId = client.deviceId
    private val index = ImdbIndex()

    /**
     * Signs in to the server at [address] with a user name and password. Rejects servers older
     * than Jellyfin 10.9 / Emby 4.7 and returns the account with its libraries filled in.
     */
    suspend fun signIn(address: String, username: String, password: String): ServerAccount {
        val base = normalizeServerAddress(address, apiPath) ?: throw ServerException("Enter the ${kind.label} server's address")
        val (root, info) = publicInfo(base)
        if (emby && info.productName?.contains("Jellyfin", ignoreCase = true) == true) {
            throw ServerException("That is a Jellyfin server; add it as Jellyfin")
        }
        if (!isAtLeastVersion(info.version, minimumVersion)) {
            throw ServerException("${kind.label} ${info.version ?: "(unknown version)"} is too old; Fetch needs $minimumVersion or newer")
        }
        val body = serverJson.encodeToString(MbAuthRequest.serializer(), MbAuthRequest(username, password))
        val response = http.send(kind.label, "POST", buildUrl(root + apiPath, "/Users/AuthenticateByName"), headers(null), body)
        val auth = serverJson.decodeFromString(MbAuthResult.serializer(), response.body)
        val user = auth.user ?: throw ServerAuthException("${kind.label} rejected the sign-in")
        val token = auth.accessToken?.takeIf { it.isNotBlank() } ?: throw ServerAuthException("${kind.label} rejected the sign-in")
        val account = ServerAccount(
            id = Uuid.random().toString(),
            kind = kind,
            name = info.serverName?.takeIf { it.isNotBlank() } ?: hostOf(root),
            address = root,
            serverId = auth.serverId ?: info.id.orEmpty(),
            userId = user.id,
            userName = user.name ?: username,
            token = token
        )
        return account.copy(libraries = libraries(account))
    }

    /** The public system info, and the base URL it was found at after any redirect (http → https). */
    private suspend fun publicInfo(base: String): Pair<String, MbPublicInfo> {
        val path = "$apiPath/System/Info/Public"
        // Redirects are followed only for this anonymous probe; a token must not travel to another host.
        val response = http.probe(kind.label, buildUrl(base, path), headers(null))
        val info = try {
            serverJson.decodeFromString(MbPublicInfo.serializer(), response.body)
        } catch (_: Exception) {
            throw ServerException("That address doesn't answer as a ${kind.label} server")
        }
        val finalUrl = response.url.substringBefore('?')
        val root = finalUrl.takeIf { it.endsWith(path, ignoreCase = true) }
            ?.dropLast(path.length)
            ?.let { normalizeServerAddress(it, apiPath) }
            ?: base
        return root to info
    }

    override suspend fun libraries(account: ServerAccount): List<ServerLib> {
        val views = if (emby) "/Users/${pathSegment(account.userId)}/Views" to emptyMap() else "/UserViews" to mapOf("userId" to account.userId)
        return get(account, views.first, views.second, MbItems.serializer()).items.mapNotNull { view ->
            val type = when (view.collectionType?.lowercase()) {
                "movies" -> "movie"
                "tvshows" -> "series"
                else -> return@mapNotNull null
            }
            ServerLib(view.id, view.name.orEmpty(), type)
        }
    }

    override suspend fun itemIds(account: ServerAccount, imdbId: String, type: String, title: String?): List<String> =
        account.libraries.filter { it.selected && it.type == (if (type == "series") "series" else "movie") }
            .flatMap { findTitle(account, it, imdbId, title) }.distinct()

    override suspend fun streams(
        account: ServerAccount,
        imdbId: String,
        type: String,
        season: Int?,
        episode: Int?,
        title: String?,
        year: Int?
    ): List<ServerStream> {
        val series = type == "series"
        if (series && (season == null || episode == null)) return emptyList()
        val titleIds = itemIds(account, imdbId, type, title)
        val itemIds = if (series) titleIds.flatMap { findEpisodes(account, it, season!!, episode!!) } else titleIds
        return itemIds.distinct().flatMap { streamsOf(account, item(account, it)) }
    }

    /**
     * Items in [lib] whose IMDb id is [imdb]: Emby filters by provider id, Jellyfin searches the
     * title; either way the hits are verified, and a full IMDb index of the library is the fallback.
     */
    private suspend fun findTitle(account: ServerAccount, lib: ServerLib, imdb: String, title: String?): List<String> {
        val base = libraryQuery(lib) + mapOf(
            "fields" to "ProviderIds,ProductionYear",
            "enableImages" to "false",
            "enableUserData" to "false"
        )
        val filter = if (emby) {
            mapOf("anyProviderIdEquals" to "imdb.$imdb")
        } else {
            title?.trim()?.takeIf { it.isNotEmpty() }?.let { mapOf("searchTerm" to it) }
        }
        if (filter != null) {
            val found = items(account, base + filter + ("limit" to TITLE_LOOKUP_LIMIT.toString()))
                .filter { it.imdb() == imdb }
                .map { it.id }
            if (found.isNotEmpty()) return found
        }
        return index.lookup("${account.id}:${lib.id}", imdb) { start, size ->
            items(account, base + mapOf("startIndex" to start.toString(), "limit" to size.toString())).map { it.imdb() to it.id }
        }
    }

    private suspend fun findEpisodes(account: ServerAccount, seriesId: String, season: Int, episode: Int): List<String> =
        get(
            account,
            "/Shows/${pathSegment(seriesId)}/Episodes",
            mapOf(
                "userId" to account.userId,
                "season" to season.toString(),
                "enableImages" to "false",
                "enableUserData" to "false"
            ),
            MbItems.serializer()
        ).items.filter { item ->
            item.parentIndexNumber == season &&
                item.indexNumber == episode &&
                (item.indexNumberEnd == null || item.indexNumberEnd == episode) &&
                !item.isMissing
        }.map { it.id }

    private fun streamsOf(account: ServerAccount, item: MbItem): List<ServerStream> {
        if (item.isMissing) return emptyList()
        val resume = item.userData?.playbackPositionTicks?.takeIf { it > 0 }?.div(TICKS_PER_MS)
        return item.mediaSources.filterNot { it.type.equals("Placeholder", ignoreCase = true) }.map { source ->
            val video = source.mediaStreams.firstOrNull { it.type.equals("Video", ignoreCase = true) }
            val audios = source.mediaStreams.filter { it.type.equals("Audio", ignoreCase = true) }
            val audio = audios.firstOrNull { it.index != null && it.index == source.defaultAudioStreamIndex }
                ?: audios.firstOrNull { it.isDefault }
                ?: audios.firstOrNull()
            ServerStream(
                accountId = account.id,
                itemId = item.id,
                mediaSourceId = source.id,
                url = buildUrl(
                    account.address + apiPath,
                    "/Videos/${pathSegment(item.id)}/stream",
                    mapOf(
                        "static" to "true",
                        "MediaSourceId" to source.id,
                        "deviceId" to deviceId,
                        "api_key" to account.token
                    )
                ),
                fileName = source.path?.substringAfterLast('/')?.substringAfterLast('\\')?.takeIf { it.isNotBlank() },
                sizeBytes = source.size,
                width = video?.width,
                height = video?.height,
                videoCodec = video?.codec,
                audioCodec = audio?.codec,
                audioChannels = audio?.channels,
                bitrate = source.bitrate,
                durationMs = (source.runTimeTicks ?: item.runTimeTicks)?.div(TICKS_PER_MS),
                resumePositionMs = resume,
                subtitles = externalSubtitles(account, item.id, source)
            )
        }
    }

    /** The source's external subtitle files, served by `/Videos/{item}/{source}/Subtitles/{index}/0/Stream.{format}`. */
    private fun externalSubtitles(account: ServerAccount, itemId: String, source: MbMediaSource): List<ServerSubtitle> =
        source.mediaStreams
            .filter { it.type.equals("Subtitle", ignoreCase = true) && it.isExternal }
            .mapNotNull { stream ->
                val index = stream.index ?: return@mapNotNull null
                val format = subtitleFormat(stream.codec) ?: return@mapNotNull null
                ServerSubtitle(
                    url = buildUrl(
                        account.address + apiPath,
                        "/Videos/${pathSegment(itemId)}/${pathSegment(source.id)}/Subtitles/$index/0/Stream.$format",
                        mapOf("api_key" to account.token)
                    ),
                    language = stream.language?.takeIf { it.isNotBlank() },
                    title = (stream.title ?: stream.displayTitle)?.takeIf { it.isNotBlank() },
                    forced = stream.isForced,
                    default = stream.isDefault
                )
            }

    override suspend fun streamsForItem(account: ServerAccount, itemId: String): List<ServerStream> {
        val item = orNullIfMissing { item(account, itemId) } ?: return emptyList()
        if (item.isLiveChannel) return listOfNotNull(liveStream(account, item))
        return streamsOf(account, item)
    }

    override fun transcodeUrl(account: ServerAccount, stream: ServerStream, maxBitrateKbps: Int): String? {
        val total = maxBitrateKbps.coerceAtLeast(MIN_TRANSCODE_KBPS).toLong() * 1_000L
        val audio = minOf(TRANSCODE_AUDIO_BPS, total / 4)
        return buildUrl(
            account.address + apiPath,
            "/Videos/${pathSegment(stream.itemId)}/master.m3u8",
            mapOf(
                "MediaSourceId" to (stream.mediaSourceId ?: stream.itemId),
                "VideoCodec" to "h264",
                "AudioCodec" to "aac",
                "MaxStreamingBitrate" to total.toString(),
                "VideoBitrate" to (total - audio).toString(),
                "AudioBitrate" to audio.toString(),
                "TranscodingMaxAudioChannels" to "2",
                "SegmentContainer" to "ts",
                "BreakOnNonKeyFrames" to "true",
                "DeviceId" to deviceId,
                "PlaySessionId" to Uuid.random().toHexString(),
                "api_key" to account.token
            )
        )
    }

    override suspend fun latest(account: ServerAccount, lib: ServerLib, limit: Int): List<MetaPreview> {
        val items = items(
            account,
            libraryQuery(lib) + listQuery() + mapOf(
                "sortBy" to "DateCreated,SortName",
                "sortOrder" to "Descending",
                "limit" to limit.coerceIn(1, 200).toString()
            )
        )
        return items.mapNotNull { preview(account, it) }.take(limit)
    }

    override suspend fun browse(account: ServerAccount, lib: ServerLib, start: Int, limit: Int, sort: ServerSort): ServerPageResult {
        val (sortBy, order) = when (sort) {
            ServerSort.ADDED -> "DateCreated,SortName" to "Descending"
            ServerSort.TITLE -> "SortName" to "Ascending"
            ServerSort.YEAR -> "PremiereDate,ProductionYear,SortName" to "Descending"
        }
        val page = get(
            account,
            itemsEndpoint(account).first,
            itemsEndpoint(account).second + libraryQuery(lib) + listQuery() + mapOf(
                "sortBy" to sortBy,
                "sortOrder" to order,
                "startIndex" to start.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, 500).toString(),
                "enableTotalRecordCount" to "true"
            ),
            MbItems.serializer()
        )
        return ServerPageResult(
            items = page.items.mapNotNull { preview(account, it) },
            total = page.totalRecordCount ?: (start.coerceAtLeast(0) + page.items.size)
        )
    }

    override suspend fun search(account: ServerAccount, lib: ServerLib, query: String, limit: Int): List<MetaPreview> {
        val items = items(
            account,
            libraryQuery(lib) + listQuery() + mapOf(
                "searchTerm" to query,
                "limit" to limit.coerceIn(1, 100).toString()
            )
        )
        return items.mapNotNull { preview(account, it) }.take(limit)
    }

    override suspend fun filteredPage(
        account: ServerAccount,
        lib: ServerLib,
        filters: ServerRowFilters,
        start: Int,
        limit: Int
    ): ServerPageResult {
        val page = get(
            account,
            itemsEndpoint(account).first,
            itemsEndpoint(account).second + libraryQuery(lib) + listQuery() + filterQuery(filters) + mapOf(
                "startIndex" to start.coerceAtLeast(0).toString(),
                "limit" to limit.coerceIn(1, 500).toString(),
                "enableTotalRecordCount" to "true"
            ),
            MbItems.serializer()
        )
        return ServerPageResult(
            items = page.items.mapNotNull { preview(account, it) },
            total = page.totalRecordCount ?: (start.coerceAtLeast(0) + page.items.size)
        )
    }

    override suspend fun genres(account: ServerAccount, lib: ServerLib): List<String> =
        get(
            account,
            "/Genres",
            mapOf("parentId" to lib.id, "userId" to account.userId, "sortBy" to "SortName"),
            MbItems.serializer()
        ).items.mapNotNull { it.name?.takeIf(String::isNotBlank) }.distinct()

    override suspend fun details(account: ServerAccount, itemId: String): Meta? {
        val item = orNullIfMissing { item(account, itemId, DETAIL_FIELDS) } ?: return null
        val type = item.contentType() ?: return null
        val root = account.address + apiPath
        val episodes = if (type == ContentType.SERIES) {
            get(
                account,
                "/Shows/${pathSegment(item.id)}/Episodes",
                mapOf(
                    "userId" to account.userId,
                    "fields" to "Overview,PremiereDate",
                    "imageTypeLimit" to "1",
                    "enableImageTypes" to "Primary"
                ),
                MbItems.serializer()
            ).items
        } else {
            emptyList()
        }
        val cast = item.people.filter { it.type.equals("Actor", ignoreCase = true) && !it.name.isNullOrBlank() }
        return Meta(
            id = ServerItemRef(account.id, item.id).encode(),
            type = type,
            rawType = type.rawType(),
            name = item.name.orEmpty(),
            poster = item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxHeight = 600) },
            posterShape = PosterShape.POSTER,
            background = item.backdrop(root),
            logo = item.logo(root),
            description = item.overview,
            releaseInfo = item.releaseInfo(type),
            status = item.status,
            imdbRating = item.communityRating?.roundRating(),
            genres = item.genres,
            runtime = item.runTimeTicks?.takeIf { it > 0 }?.let { "${it / TICKS_PER_MS / 60_000L} min" },
            director = item.people.filter { it.type.equals("Director", ignoreCase = true) }.mapNotNull { it.name },
            writer = item.people.filter { it.type.equals("Writer", ignoreCase = true) }.mapNotNull { it.name },
            cast = cast.mapNotNull { it.name },
            castMembers = cast.map { person ->
                MetaCastMember(
                    name = person.name.orEmpty(),
                    character = person.role?.takeIf { it.isNotBlank() },
                    photo = person.id?.let { id -> person.primaryImageTag?.let { image(root, id, "Primary", it, maxHeight = 300) } }
                )
            },
            videos = episodes.filter { it.isEpisode }.map { episode ->
                Video(
                    id = ServerItemRef(account.id, episode.id).encode(),
                    title = episode.name.orEmpty(),
                    released = episode.premiereDate,
                    thumbnail = episode.imageTags["Primary"]?.let { image(root, episode.id, "Primary", it, maxWidth = 640) },
                    season = episode.parentIndexNumber,
                    episode = episode.indexNumber,
                    overview = episode.overview,
                    runtime = episode.runTimeTicks?.let { (it / TICKS_PER_MS / 60_000L).toInt() },
                    rating = episode.communityRating,
                    available = !episode.isMissing
                )
            },
            ageRating = item.officialRating,
            country = null,
            awards = null,
            language = null,
            links = emptyList(),
            imdbId = item.imdb(),
            released = item.premiereDate?.take(10)
        )
    }

    /** A movie or series as a preview: id is its IMDb id when it has one, else its [ServerItemRef]. */
    private fun preview(account: ServerAccount, item: MbItem): MetaPreview? {
        val type = item.contentType() ?: return null
        val root = account.address + apiPath
        val imdb = item.imdb()
        return MetaPreview(
            id = imdb ?: ServerItemRef(account.id, item.id).encode(),
            type = type,
            rawType = type.rawType(),
            name = item.name.orEmpty(),
            poster = item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxHeight = 600) },
            posterShape = PosterShape.POSTER,
            background = item.backdrop(root),
            logo = item.logo(root),
            description = item.overview,
            releaseInfo = item.productionYear?.toString(),
            imdbRating = item.communityRating?.roundRating(),
            genres = item.genres,
            released = item.premiereDate?.take(10),
            imdbId = imdb
        )
    }

    private fun listQuery(): Map<String, String?> = mapOf(
        "fields" to "Overview,Genres,ProviderIds,PremiereDate",
        "imageTypeLimit" to "1",
        "enableImageTypes" to "Primary,Backdrop,Logo"
    )

    /** [block], or null when the server says the item does not exist. */
    private suspend fun <T> orNullIfMissing(block: suspend () -> T): T? = try {
        block()
    } catch (e: ServerException) {
        if (e.status == 404 || e.status == 400) null else throw e
    }

    override suspend fun resume(account: ServerAccount, limit: Int): List<ServerResume> {
        val endpoint = if (emby) "/Users/${pathSegment(account.userId)}/Items/Resume" to emptyMap() else "/UserItems/Resume" to mapOf("userId" to account.userId)
        val items = get(
            account,
            endpoint.first,
            endpoint.second + mapOf(
                "limit" to limit.toString(),
                "mediaTypes" to "Video",
                "fields" to "ProviderIds",
                "imageTypeLimit" to "1",
                "enableImageTypes" to "Primary,Backdrop"
            ),
            MbItems.serializer()
        ).items
        val seriesIds = items.filter { it.isEpisode }.mapNotNull { it.seriesId }.distinct()
        val seriesImdb = if (seriesIds.isEmpty()) {
            emptyMap()
        } else {
            items(account, mapOf("ids" to seriesIds.joinToString(","), "fields" to "ProviderIds", "enableImages" to "false"))
                .associate { it.id to it.imdb() }
        }
        val root = account.address + apiPath
        return items.mapNotNull { item ->
            val data = item.userData ?: return@mapNotNull null
            val position = (data.playbackPositionTicks ?: 0L) / TICKS_PER_MS
            val common = { imdb: String, type: String, name: String, poster: String? ->
                ServerResume(
                    imdbId = imdb,
                    type = type,
                    name = name,
                    season = item.parentIndexNumber.takeIf { item.isEpisode },
                    episode = item.indexNumber.takeIf { item.isEpisode },
                    episodeTitle = item.name.takeIf { item.isEpisode },
                    positionMs = position,
                    durationMs = (item.runTimeTicks ?: 0L) / TICKS_PER_MS,
                    lastPlayedEpochMs = parseInstantMs(data.lastPlayedDate) ?: 0L,
                    poster = poster,
                    backdrop = item.backdrop(root)
                )
            }
            when {
                item.isEpisode -> {
                    val seriesId = item.seriesId ?: return@mapNotNull null
                    val imdb = seriesImdb[seriesId] ?: return@mapNotNull null
                    common(imdb, "series", item.seriesName ?: item.name.orEmpty(), item.seriesPrimaryImageTag?.let { image(root, seriesId, "Primary", it, maxHeight = 600) })
                }
                item.type.equals("Movie", ignoreCase = true) -> {
                    val imdb = item.imdb() ?: return@mapNotNull null
                    common(imdb, "movie", item.name.orEmpty(), item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxHeight = 600) })
                }
                else -> null
            }
        }
    }

    override suspend fun markPlayed(account: ServerAccount, stream: ServerStream): Boolean = bestEffort {
        val endpoint = if (emby) {
            "/Users/${pathSegment(account.userId)}/PlayedItems/${pathSegment(stream.itemId)}" to emptyMap()
        } else {
            "/UserPlayedItems/${pathSegment(stream.itemId)}" to mapOf("userId" to account.userId)
        }
        http.send(kind.label, "POST", buildUrl(account.address + apiPath, endpoint.first, endpoint.second), headers(account.token))
    }

    override suspend fun reportPosition(account: ServerAccount, stream: ServerStream, positionMs: Long, stopped: Boolean): Boolean = bestEffort {
        val report = MbPlaybackReport(
            itemId = stream.itemId,
            mediaSourceId = stream.mediaSourceId,
            positionTicks = positionMs.coerceAtLeast(0L) * TICKS_PER_MS,
            eventName = if (stopped) null else "TimeUpdate",
            // A live channel's stream is closed on the server when its playback stops.
            liveStreamId = stream.liveStreamId,
            playSessionId = stream.playSessionId
        )
        val path = if (stopped) "/Sessions/Playing/Stopped" else "/Sessions/Playing/Progress"
        http.send(
            kind.label,
            "POST",
            buildUrl(account.address + apiPath, path),
            headers(account.token),
            serverJson.encodeToString(MbPlaybackReport.serializer(), report)
        )
    }

    override suspend fun setPlayed(account: ServerAccount, itemId: String, played: Boolean): Boolean = bestEffort {
        val endpoint = if (emby) {
            "/Users/${pathSegment(account.userId)}/PlayedItems/${pathSegment(itemId)}" to emptyMap()
        } else {
            "/UserPlayedItems/${pathSegment(itemId)}" to mapOf("userId" to account.userId)
        }
        http.send(kind.label, if (played) "POST" else "DELETE", buildUrl(account.address + apiPath, endpoint.first, endpoint.second), headers(account.token))
    }

    override suspend fun playedStates(account: ServerAccount, itemId: String): Map<String, Boolean> {
        val item = item(account, itemId, "ProviderIds")
        return if (item.contentType() == ContentType.SERIES) {
            get(account, "/Shows/${pathSegment(item.id)}/Episodes", mapOf("userId" to account.userId, "enableUserData" to "true"), MbItems.serializer())
                .items.filter { it.isEpisode }
                .associate { ServerItemRef(account.id, it.id).encode() to (it.userData?.played == true) }
        } else {
            mapOf(ServerItemRef(account.id, item.id).encode() to (item.userData?.played == true))
        }
    }

    override suspend fun reportPlaying(account: ServerAccount, stream: ServerStream, positionMs: Long, event: ServerPlayEvent): Boolean = bestEffort {
        val report = MbPlaybackReport(
            itemId = stream.itemId,
            mediaSourceId = stream.mediaSourceId,
            positionTicks = positionMs.coerceAtLeast(0L) * TICKS_PER_MS,
            isPaused = event.paused,
            eventName = when (event) {
                ServerPlayEvent.START -> null
                ServerPlayEvent.PAUSE -> "Pause"
                ServerPlayEvent.RESUME -> "Unpause"
                ServerPlayEvent.PROGRESS -> "TimeUpdate"
            },
            liveStreamId = stream.liveStreamId,
            playSessionId = stream.playSessionId
        )
        // A start opens the server's playback session (its "now playing"); the rest move it on.
        val path = if (event == ServerPlayEvent.START) "/Sessions/Playing" else "/Sessions/Playing/Progress"
        http.send(
            kind.label,
            "POST",
            buildUrl(account.address + apiPath, path),
            headers(account.token),
            serverJson.encodeToString(MbPlaybackReport.serializer(), report)
        )
    }

    // --- Live TV: Jellyfin and Emby share these routes. ---

    override suspend fun liveRecordings(account: ServerAccount, limit: Int): List<ServerRecording> {
        val root = account.address + apiPath
        return get(
            account,
            "/LiveTv/Recordings",
            mapOf(
                "userId" to account.userId,
                "limit" to limit.toString(),
                "fields" to "Overview",
                "enableImageTypes" to "Primary,Backdrop",
                "imageTypeLimit" to "1",
                "enableTotalRecordCount" to "false"
            ),
            MbItems.serializer()
        ).items.map { item ->
            ServerRecording(
                itemId = item.id,
                name = item.name?.takeIf { it.isNotBlank() } ?: item.id,
                image = item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxWidth = 640) } ?: item.backdrop(root),
                overview = item.overview
            )
        }
    }

    override suspend fun liveChannels(account: ServerAccount): List<ServerLiveChannel> {
        val root = account.address + apiPath
        return get(
            account,
            "/LiveTv/Channels",
            mapOf(
                "userId" to account.userId,
                "enableImageTypes" to "Primary",
                "imageTypeLimit" to "1",
                "enableTotalRecordCount" to "false",
                "limit" to LIVE_CHANNEL_LIMIT.toString()
            ),
            MbItems.serializer()
        ).items.map { item ->
            val number = item.channelNumber?.takeIf { it.isNotBlank() }
            ServerLiveChannel(
                itemId = item.id,
                name = item.name?.takeIf { it.isNotBlank() } ?: number ?: item.id,
                number = number,
                logo = item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxHeight = 240) }
            )
        }
    }

    override suspend fun livePrograms(
        account: ServerAccount,
        channelItemIds: List<String>,
        fromMs: Long,
        toMs: Long
    ): List<ServerLiveProgram> {
        if (channelItemIds.isEmpty() || toMs <= fromMs) return emptyList()
        val root = account.address + apiPath
        // A long channel list goes in batches, so the query string stays a sensible length.
        return channelItemIds.distinct().chunked(PROGRAM_CHANNEL_BATCH).flatMap { batch ->
            get(
                account,
                "/LiveTv/Programs",
                mapOf(
                    "userId" to account.userId,
                    "channelIds" to batch.joinToString(","),
                    "minEndDate" to epochMillisToIsoInstant(fromMs),
                    "maxStartDate" to epochMillisToIsoInstant(toMs),
                    "sortBy" to "StartDate",
                    "enableImageTypes" to "Primary,Thumb,Backdrop",
                    "imageTypeLimit" to "1",
                    "enableTotalRecordCount" to "false",
                    "fields" to "Overview,Genres"
                ),
                MbItems.serializer()
            ).items.mapNotNull { item -> item.liveProgram()?.copy(image = programImage(root, item)) }
        }.sortedBy { it.startMs }
    }

    /**
     * Opens Live TV channel [item]'s stream: a channel's source has to be opened on the server
     * (`AutoOpenLiveStream`) before it plays, and is closed by the stopped report. Null when the
     * server has no tuner free or refuses.
     */
    private suspend fun liveStream(account: ServerAccount, item: MbItem): ServerStream? {
        // The open runs to its answer even when the caller gives up while it is in flight (the
        // viewer leaves Sources): the server may already hold a tuner for it, and only the answer
        // names the stream to close. A caller that has gone gets nothing, and the stream is closed.
        val caller = currentCoroutineContext()[Job]
        return withContext(NonCancellable) {
            val stream = openLiveStream(account, item)
            if (caller?.isActive == false) {
                stream?.liveStreamId?.let { closeLiveStream(account, it) }
                null
            } else {
                stream
            }
        }
    }

    private suspend fun openLiveStream(account: ServerAccount, item: MbItem): ServerStream? {
        val request = MbPlaybackInfoRequest(userId = account.userId)
        val body = http.send(
            kind.label,
            "POST",
            buildUrl(account.address + apiPath, "/Items/${pathSegment(item.id)}/PlaybackInfo", mapOf("userId" to account.userId)),
            headers(account.token),
            serverJson.encodeToString(MbPlaybackInfoRequest.serializer(), request)
        ).body
        val info = try {
            serverJson.decodeFromString(MbPlaybackInfo.serializer(), body)
        } catch (_: IllegalArgumentException) {
            throw ServerException("${kind.label} sent a response Fetch doesn't understand")
        }
        info.errorCode?.let { throw ServerException("${kind.label} couldn't open the channel ($it)") }
        val source = info.mediaSources.firstOrNull { !it.type.equals("Placeholder", ignoreCase = true) } ?: return null
        val url = when {
            source.supportsDirectPlay || source.supportsDirectStream -> buildUrl(
                account.address + apiPath,
                "/Videos/${pathSegment(item.id)}/stream",
                mapOf(
                    "static" to "true",
                    "mediaSourceId" to source.id,
                    "playSessionId" to info.playSessionId,
                    "liveStreamId" to source.liveStreamId,
                    "deviceId" to deviceId,
                    "api_key" to account.token
                )
            )
            // A path on this server only: the token isn't sent to any other address.
            source.transcodingUrl?.startsWith('/') == true -> source.transcodingUrl.let { path ->
                val url = account.address + apiPath + path
                if ("api_key=" in path) url else url + (if ('?' in path) "&" else "?") + "api_key=" + queryComponent(account.token)
            }
            else -> {
                // Opened but unplayable here: the server's tuner is let go at once.
                source.liveStreamId?.let { closeLiveStream(account, it) }
                return null
            }
        }
        return ServerStream(
            accountId = account.id,
            itemId = item.id,
            mediaSourceId = source.id,
            url = url,
            fileName = null,
            sizeBytes = null,
            width = null,
            height = null,
            videoCodec = null,
            audioCodec = null,
            audioChannels = null,
            bitrate = null,
            durationMs = null,
            resumePositionMs = null,
            liveStreamId = source.liveStreamId,
            playSessionId = info.playSessionId
        )
    }

    /** Lets go of live stream [liveStreamId] the server opened (its tuner). Best effort. */
    private suspend fun closeLiveStream(account: ServerAccount, liveStreamId: String) {
        bestEffort {
            http.send(kind.label, "POST", buildUrl(account.address + apiPath, "/LiveStreams/Close", mapOf("liveStreamId" to liveStreamId)), headers(account.token))
        }
    }

    override suspend fun signOut(account: ServerAccount) {
        bestEffort { http.send(kind.label, "POST", buildUrl(account.address + apiPath, "/Sessions/Logout"), headers(account.token)) }
    }

    /** The `MediaBrowser Client=…, Device=…, DeviceId=…, Version=…[, Token=…]` identity header. */
    internal fun headers(token: String?): Map<String, String> = mapOf(
        authHeader to buildString {
            append("MediaBrowser Client=\"").append(client.product.headerValue())
            append("\", Device=\"").append(client.deviceName.headerValue())
            append("\", DeviceId=\"").append(deviceId.headerValue())
            append("\", Version=\"").append(client.version.headerValue()).append('"')
            if (token != null) append(", Token=\"").append(token.headerValue()).append('"')
        }
    )

    /** The TV's filter query for Jellyfin and Emby. Genre names may hold commas; the API splits on "|". */
    internal fun filterQuery(filters: ServerRowFilters): Map<String, String?> = mapOf(
        "genres" to filters.genre,
        "minPremiereDate" to filters.yearFrom?.let { "$it-01-01T00:00:00Z" },
        "maxPremiereDate" to filters.yearTo?.let { "$it-12-31T23:59:59Z" },
        "isPlayed" to when (filters.watched) {
            ServerRowWatched.ANY -> null
            ServerRowWatched.WATCHED -> "true"
            ServerRowWatched.UNWATCHED -> "false"
        },
        "minCommunityRating" to filters.minRating?.toString(),
        "sortBy" to when (filters.sort) {
            ServerRowSort.DATE_ADDED -> "DateCreated,SortName"
            ServerRowSort.TITLE -> "SortName"
            ServerRowSort.RELEASE_DATE -> "PremiereDate,ProductionYear,SortName"
            ServerRowSort.RATING -> "CommunityRating,SortName"
            ServerRowSort.RANDOM -> "Random"
        },
        "sortOrder" to if (filters.descending) "Descending" else "Ascending"
    )

    private fun libraryQuery(lib: ServerLib): Map<String, String?> = mapOf(
        "parentId" to lib.id,
        "recursive" to "true",
        "includeItemTypes" to if (lib.type == "series") "Series" else "Movie"
    )

    private fun itemsEndpoint(account: ServerAccount): Pair<String, Map<String, String?>> =
        if (emby) "/Users/${pathSegment(account.userId)}/Items" to emptyMap() else "/Items" to mapOf("userId" to account.userId)

    private suspend fun items(account: ServerAccount, query: Map<String, String?>): List<MbItem> {
        val endpoint = itemsEndpoint(account)
        return get(account, endpoint.first, endpoint.second + query, MbItems.serializer()).items
    }

    private suspend fun item(account: ServerAccount, itemId: String, fields: String = "MediaSources,ProviderIds,Path"): MbItem {
        val endpoint = if (emby) {
            "/Users/${pathSegment(account.userId)}/Items/${pathSegment(itemId)}" to emptyMap()
        } else {
            "/Items/${pathSegment(itemId)}" to mapOf("userId" to account.userId)
        }
        return get(account, endpoint.first, endpoint.second + ("fields" to fields), MbItem.serializer())
    }

    private suspend fun <T> get(
        account: ServerAccount,
        path: String,
        query: Map<String, String?>,
        deserializer: DeserializationStrategy<T>
    ): T {
        val body = http.send(kind.label, "GET", buildUrl(account.address + apiPath, path, query), headers(account.token)).body
        return try {
            serverJson.decodeFromString(deserializer, body)
        } catch (_: IllegalArgumentException) {
            throw ServerException("${kind.label} sent a response Fetch doesn't understand")
        }
    }

    private fun MbItem.backdrop(root: String): String? =
        backdropImageTags.firstOrNull()?.let { image(root, id, "Backdrop/0", it, maxWidth = 1920) }
            ?: parentBackdropItemId?.let { parent ->
                parentBackdropImageTags.firstOrNull()?.let { image(root, parent, "Backdrop/0", it, maxWidth = 1920) }
            }

    private fun MbItem.logo(root: String): String? =
        imageTags["Logo"]?.let { image(root, id, "Logo", it, maxWidth = 800) }
            ?: parentLogoItemId?.let { parent -> parentLogoImageTag?.let { image(root, parent, "Logo", it, maxWidth = 800) } }

    /** A programme's picture for a wide card: its thumb or backdrop, else its poster. */
    private fun programImage(root: String, item: MbItem): String? =
        item.imageTags["Thumb"]?.let { image(root, item.id, "Thumb", it, maxWidth = 1280) }
            ?: item.backdropImageTags.firstOrNull()?.let { image(root, item.id, "Backdrop/0", it, maxWidth = 1280) }
            ?: item.parentBackdropItemId?.let { parent ->
                item.parentBackdropImageTags.firstOrNull()?.let { image(root, parent, "Backdrop/0", it, maxWidth = 1280) }
            }
            ?: item.imageTags["Primary"]?.let { image(root, item.id, "Primary", it, maxHeight = 600) }

    private fun image(root: String, itemId: String, type: String, tag: String, maxWidth: Int? = null, maxHeight: Int? = null): String =
        buildUrl(
            root,
            "/Items/${pathSegment(itemId)}/Images/$type",
            mapOf("tag" to tag, "maxWidth" to maxWidth?.toString(), "maxHeight" to maxHeight?.toString(), "quality" to "90")
        )

    private companion object {
        const val TICKS_PER_MS = 10_000L
        const val TITLE_LOOKUP_LIMIT = 20
        const val DETAIL_FIELDS = "Overview,Genres,ProviderIds,People,Studios,PremiereDate,EndDate"
        const val MIN_TRANSCODE_KBPS = 300
        const val TRANSCODE_AUDIO_BPS = 192_000L
        const val PROGRAM_CHANNEL_BATCH = 50

        /** The file extension Jellyfin/Emby serve an external subtitle as; null for image formats they cannot convert. */
        fun subtitleFormat(codec: String?): String? = when (val c = codec?.lowercase()?.trim()) {
            null, "", "srt", "subrip" -> "srt"
            "vtt", "webvtt" -> "vtt"
            "ass", "ssa" -> c
            "pgssub", "pgs", "sup", "dvdsub", "dvbsub", "vobsub" -> null
            else -> "srt"
        }
    }
}

private fun MbItem.contentType(): ContentType? = when {
    type.equals("Movie", ignoreCase = true) -> ContentType.MOVIE
    type.equals("Series", ignoreCase = true) -> ContentType.SERIES
    else -> null
}

private fun MbItem.releaseInfo(type: ContentType): String? {
    val start = productionYear ?: return null
    if (type != ContentType.SERIES) return start.toString()
    val end = endDate?.take(4)?.toIntOrNull()
    return when {
        status.equals("Continuing", ignoreCase = true) -> "$start–"
        end != null && end != start -> "$start–$end"
        else -> start.toString()
    }
}

internal fun ContentType.rawType(): String = if (this == ContentType.SERIES) "series" else "movie"

internal fun Double.roundRating(): Float = ((this * 10).roundToLong() / 10.0).toFloat()

@Serializable
internal data class MbPublicInfo(
    @SerialName("ServerName") val serverName: String? = null,
    @SerialName("Version") val version: String? = null,
    @SerialName("ProductName") val productName: String? = null,
    @SerialName("Id") val id: String? = null
)

@Serializable
internal data class MbAuthRequest(
    @SerialName("Username") val username: String,
    @SerialName("Pw") val password: String
)

@Serializable
internal data class MbAuthResult(
    @SerialName("User") val user: MbUser? = null,
    @SerialName("AccessToken") val accessToken: String? = null,
    @SerialName("ServerId") val serverId: String? = null
)

@Serializable
internal data class MbUser(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null
)

@Serializable
internal data class MbItems(
    @SerialName("Items") val items: List<MbItem> = emptyList(),
    @SerialName("TotalRecordCount") val totalRecordCount: Int? = null
)

@Serializable
internal data class MbItem(
    @SerialName("Id") val id: String,
    @SerialName("Name") val name: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("CollectionType") val collectionType: String? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("ProductionYear") val productionYear: Int? = null,
    @SerialName("PremiereDate") val premiereDate: String? = null,
    @SerialName("EndDate") val endDate: String? = null,
    @SerialName("Status") val status: String? = null,
    @SerialName("CommunityRating") val communityRating: Double? = null,
    @SerialName("OfficialRating") val officialRating: String? = null,
    @SerialName("People") val people: List<MbPerson> = emptyList(),
    @SerialName("ParentLogoItemId") val parentLogoItemId: String? = null,
    @SerialName("ParentLogoImageTag") val parentLogoImageTag: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("Genres") val genres: List<String> = emptyList(),
    @SerialName("ProviderIds") val providerIds: Map<String, String?> = emptyMap(),
    @SerialName("ImageTags") val imageTags: Map<String, String> = emptyMap(),
    @SerialName("BackdropImageTags") val backdropImageTags: List<String> = emptyList(),
    @SerialName("ParentBackdropItemId") val parentBackdropItemId: String? = null,
    @SerialName("ParentBackdropImageTags") val parentBackdropImageTags: List<String> = emptyList(),
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("SeriesPrimaryImageTag") val seriesPrimaryImageTag: String? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("IndexNumberEnd") val indexNumberEnd: Int? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("LocationType") val locationType: String? = null,
    @SerialName("UserData") val userData: MbUserData? = null,
    @SerialName("MediaSources") val mediaSources: List<MbMediaSource> = emptyList(),
    @SerialName("ChannelNumber") val channelNumber: String? = null,
    @SerialName("ChannelId") val channelId: String? = null,
    @SerialName("StartDate") val startDate: String? = null,
    @SerialName("EpisodeTitle") val episodeTitle: String? = null,
    @SerialName("IsSports") val isSports: Boolean? = null,
    @SerialName("IsRepeat") val isRepeat: Boolean? = null
) {
    val isMissing: Boolean get() = locationType.equals("Virtual", ignoreCase = true)
    val isLiveChannel: Boolean get() = type.equals("TvChannel", ignoreCase = true)

    /** A guide entry; null without a channel, a title, or a readable start before its end. */
    fun liveProgram(): ServerLiveProgram? {
        val channel = channelId?.takeIf { it.isNotBlank() } ?: return null
        val title = name?.takeIf { it.isNotBlank() } ?: return null
        val start = parseInstantMs(startDate) ?: return null
        val end = parseInstantMs(endDate) ?: return null
        if (end <= start) return null
        return ServerLiveProgram(
            channelItemId = channel,
            title = title,
            startMs = start,
            endMs = end,
            overview = overview?.takeIf { it.isNotBlank() },
            episodeTitle = episodeTitle?.takeIf { it.isNotBlank() },
            genres = if (isSports == true && genres.none { it.equals("Sports", ignoreCase = true) }) genres + "Sports" else genres,
            isRepeat = isRepeat == true
        )
    }
    val isEpisode: Boolean get() = type.equals("Episode", ignoreCase = true)

    fun imdb(): String? = providerIds.entries.firstOrNull { it.key.equals("Imdb", ignoreCase = true) }?.value.imdbOrNull()
}

@Serializable
internal data class MbPerson(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("Role") val role: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("PrimaryImageTag") val primaryImageTag: String? = null
)

@Serializable
internal data class MbUserData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
    @SerialName("Played") val played: Boolean = false,
    @SerialName("LastPlayedDate") val lastPlayedDate: String? = null
)

@Serializable
internal data class MbMediaSource(
    @SerialName("Id") val id: String,
    @SerialName("Type") val type: String? = null,
    @SerialName("Path") val path: String? = null,
    @SerialName("Container") val container: String? = null,
    @SerialName("Size") val size: Long? = null,
    @SerialName("Bitrate") val bitrate: Long? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("DefaultAudioStreamIndex") val defaultAudioStreamIndex: Int? = null,
    @SerialName("MediaStreams") val mediaStreams: List<MbMediaStream> = emptyList()
)

@Serializable
internal data class MbMediaStream(
    @SerialName("Type") val type: String? = null,
    @SerialName("Index") val index: Int? = null,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("Channels") val channels: Int? = null,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null
)

@Serializable
internal data class MbPlaybackReport(
    @SerialName("ItemId") val itemId: String,
    @SerialName("MediaSourceId") val mediaSourceId: String?,
    @SerialName("PositionTicks") val positionTicks: Long,
    @SerialName("IsPaused") val isPaused: Boolean = false,
    @SerialName("PlayMethod") val playMethod: String = "DirectPlay",
    @SerialName("CanSeek") val canSeek: Boolean = true,
    @SerialName("EventName") val eventName: String? = null,
    @SerialName("LiveStreamId") val liveStreamId: String? = null,
    @SerialName("PlaySessionId") val playSessionId: String? = null
)

/**
 * Opening a Live TV channel: Fetch plays any container through mpv, so the profile allows direct
 * play of everything and leaves conversion to the server only when it can't serve the stream.
 */
@Serializable
internal data class MbPlaybackInfoRequest(
    @SerialName("UserId") val userId: String,
    @SerialName("EnableDirectPlay") val enableDirectPlay: Boolean = true,
    @SerialName("EnableDirectStream") val enableDirectStream: Boolean = true,
    @SerialName("EnableTranscoding") val enableTranscoding: Boolean = true,
    @SerialName("AutoOpenLiveStream") val autoOpenLiveStream: Boolean = true,
    @SerialName("IsPlayback") val isPlayback: Boolean = true,
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long = 120_000_000L,
    @SerialName("DeviceProfile") val deviceProfile: MbDeviceProfile = MbDeviceProfile()
)

@Serializable
internal data class MbDeviceProfile(
    @SerialName("Name") val name: String = "Fetch",
    @SerialName("MaxStreamingBitrate") val maxStreamingBitrate: Long = 120_000_000L,
    @SerialName("DirectPlayProfiles") val directPlayProfiles: List<MbDirectPlayProfile> = listOf(MbDirectPlayProfile("Video"), MbDirectPlayProfile("Audio")),
    @SerialName("TranscodingProfiles") val transcodingProfiles: List<MbTranscodingProfile> = listOf(MbTranscodingProfile()),
    @SerialName("SubtitleProfiles") val subtitleProfiles: List<MbSubtitleProfile> = emptyList()
)

@Serializable
internal data class MbDirectPlayProfile(@SerialName("Type") val type: String)

@Serializable
internal data class MbTranscodingProfile(
    @SerialName("Type") val type: String = "Video",
    @SerialName("Container") val container: String = "ts",
    @SerialName("Protocol") val protocol: String = "hls",
    @SerialName("VideoCodec") val videoCodec: String = "h264",
    @SerialName("AudioCodec") val audioCodec: String = "aac",
    @SerialName("Context") val context: String = "Streaming"
)

@Serializable
internal data class MbSubtitleProfile(@SerialName("Format") val format: String, @SerialName("Method") val method: String)

@Serializable
internal data class MbPlaybackInfo(
    @SerialName("MediaSources") val mediaSources: List<MbLiveSource> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("ErrorCode") val errorCode: String? = null
)

@Serializable
internal data class MbLiveSource(
    @SerialName("Id") val id: String,
    @SerialName("Type") val type: String? = null,
    @SerialName("LiveStreamId") val liveStreamId: String? = null,
    @SerialName("SupportsDirectPlay") val supportsDirectPlay: Boolean = false,
    @SerialName("SupportsDirectStream") val supportsDirectStream: Boolean = false,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null
)
