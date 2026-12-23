package com.fetch.tv.core.livetv

import android.util.Log
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.client.ServerLiveSchedule
import com.fetch.tv.data.mediaserver.ServerRepository
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveProgramme
import com.fetch.tv.domain.livetv.LiveTvAddons
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.repository.AddonRepository
import com.fetch.tv.domain.repository.CatalogRepository
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

private const val SERVER_KEY_PREFIX = "server:"

/** Where Live TV channels come from (#660): an addon's `tv` catalog, or a media server. */
sealed interface LiveTvSource {
    val key: String
    val label: String

    data class AddonCatalog(val addon: Addon, val catalog: CatalogDescriptor) : LiveTvSource {
        override val key: String get() = LiveTvAddons.sourceKey(addon, catalog)

        /**
         * The catalog's own `genre` options (#751): large live addons use them for a category or a
         * country ("News", "🇬🇧 United Kingdom"). Empty when it declares none.
         */
        val genreOptions: List<String> get() = LiveTvAddons.genres(catalog)

        /** The catalog can't be listed without a genre, so the guide has no "All". */
        val genreRequired: Boolean get() = LiveTvAddons.genreRequired(catalog)

        override val label: String get() = LiveTvAddons.label(addon, catalog)
    }

    data class MediaServer(val connectionId: String, override val label: String) : LiveTvSource {
        override val key: String get() = "$SERVER_KEY_PREFIX$connectionId"
    }
}

/** An addon's channels couldn't be listed; [httpStatus] is its answer, when it gave one (#1692). */
class LiveTvSourceException(message: String, val httpStatus: Int?) : Exception(message)

/** A recording on a media server, played like a film. */
data class LiveTvRecording(
    val videoId: String,
    val title: String,
    val image: String?,
    val description: String?,
    val sourceLabel: String
)

/**
 * Live TV from the sources a profile already has (#660): addon catalogs of the Stremio `tv` type
 * (IPTV and live-TV addons), and Live TV on Jellyfin, Emby and Plex servers. A server's guide
 * comes with it. Addons have no guide in the Stremio protocol, so theirs comes from
 * [AddonGuideSource]: an XMLTV file set for the addon, or programmes in a channel's meta (#684).
 * A channel with neither shows as live without programmes.
 */
@Singleton
class LiveTvRepository @Inject constructor(
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
    private val serverRepository: ServerRepository,
    private val addonGuide: AddonGuideSource
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Every enabled addon catalog that lists live channels. */
    val addonSources: Flow<List<LiveTvSource.AddonCatalog>> = addonRepository.getInstalledAddons()
        .map { addons -> liveCatalogs(addons) }
        .distinctUntilChanged()

    private val serversWithChannels = MutableStateFlow<Set<String>>(emptySet())
    @Volatile
    private var probedServers: Set<String>? = null

    /**
     * Whether there is anything to show: a live addon catalog, or a server that answered with
     * channels when last asked ([probeServers]). Drives the sidebar entry.
     */
    val hasSources: Flow<Boolean> = combine(addonSources, serversWithChannels) { addons, servers ->
        addons.isNotEmpty() || servers.isNotEmpty()
    }.distinctUntilChanged()

    /** Media servers with Live TV channels, as found by [probeServers]. */
    val serverSources: StateFlow<Set<String>> = serversWithChannels.asStateFlow()

    /**
     * Asks each signed-in Jellyfin and Emby server whether it has Live TV, once per set of
     * connections. Quiet on failure: a server that can't be reached just isn't a source.
     */
    fun probeServers() {
        // Reading the connections can touch storage, so even that is off the caller's thread.
        scope.launch {
            val connections = serverRepository.enabledConnections()
            val ids = connections.mapTo(HashSet()) { it.id }
            synchronized(this@LiveTvRepository) {
                if (ids == probedServers) return@launch
                probedServers = ids
            }
            val found = connections.mapNotNull { connection ->
                val channels = runSuspendCatching {
                    withTimeoutOrNull(SERVER_PROBE_TIMEOUT_MS) {
                        serverRepository.call(connection.id) { provider, session -> provider.liveTvChannels(session) }
                    }
                }.onFailure { Log.d(TAG, "No Live TV from ${connection.id}: ${it.message}") }.getOrNull()
                connection.id.takeIf { !channels.isNullOrEmpty() }
            }.toSet()
            serversWithChannels.value = found
        }
    }

    /** The addon catalogs and servers to show, addon ones first, in addon order. */
    suspend fun sources(): List<LiveTvSource> {
        val addons = addonSources.first()
        val servers = serverRepository.enabledConnections()
            .filter { it.id in serversWithChannels.value }
            .map { LiveTvSource.MediaServer(it.id, serverRepository.sourceLabel(it)) }
        return addons + servers
    }

    /**
     * The source with [key], without waiting for [probeServers]: a channel that plays came from a
     * server that has Live TV (#1688). Null when its addon is gone.
     */
    suspend fun source(key: String): LiveTvSource? {
        val connectionId = key.removePrefix(SERVER_KEY_PREFIX).takeIf { it != key }
            ?: return addonSources.first().firstOrNull { it.key == key }
        return serverRepository.enabledConnections().firstOrNull { it.id == connectionId }
            ?.let { LiveTvSource.MediaServer(it.id, serverRepository.sourceLabel(it)) }
    }

    /**
     * The channels of [source]. [genre] narrows an addon catalog to one of its
     * [LiveTvSource.AddonCatalog.genreOptions] (#751); null lists it whole.
     */
    suspend fun channels(source: LiveTvSource, genre: String? = null): List<LiveTvChannel> =
        channelListing(source, genre).channels

    /** [channels], and whether that is all of them: a page after the first may have failed. */
    suspend fun channelListing(source: LiveTvSource, genre: String? = null): LiveTvChannelListing = when (source) {
        is LiveTvSource.AddonCatalog -> addonChannels(source, genre?.takeIf { it.isNotBlank() })
        is LiveTvSource.MediaServer -> serverRepository.call(source.connectionId) { provider, session ->
            provider.liveTvChannels(session)
        }.map { channel ->
            LiveTvChannel(
                sourceKey = source.key,
                videoId = ServerItemRef(source.connectionId, channel.itemId).encode(),
                type = LIVE_TYPE,
                name = channel.name,
                number = channel.number,
                logo = channel.logo,
                description = channel.currentProgram?.title
            )
        }.let(::LiveTvChannelListing)
    }

    /**
     * The guide for [channels] between [fromMs] and [toMs]. For an addon the guide passes only
     * the rows on screen, as each channel can be a request of its own (#684).
     */
    suspend fun programs(
        source: LiveTvSource,
        channels: List<LiveTvChannel>,
        fromMs: Long,
        toMs: Long,
        metaLookups: Boolean = true
    ): List<LiveTvProgram> {
        if (channels.isEmpty()) return emptyList()
        if (source is LiveTvSource.AddonCatalog) {
            return addonGuide.programs(source.addon, channels, fromMs, toMs, metaLookups)
        }
        if (source !is LiveTvSource.MediaServer) return emptyList()
        val byItemId = channels.associateBy { ServerItemRef.parse(it.videoId)?.itemId }
        val programs = serverRepository.call(source.connectionId) { provider, session ->
            provider.liveTvPrograms(session, byItemId.keys.filterNotNull(), fromMs, toMs)
        }
        return programs.mapNotNull { program ->
            val channel = byItemId[program.channelItemId] ?: return@mapNotNull null
            LiveTvProgram(
                channelKey = channel.key,
                title = program.episodeTitle?.takeIf { it.isNotBlank() }?.let { "${program.title}: $it" } ?: program.title,
                startMs = program.startMs,
                endMs = program.endMs,
                description = program.overview,
                categories = program.genres,
                previouslyShown = program.isRepeat,
                image = program.image,
                recordId = program.recordId,
                inSeries = program.inSeries
            )
        }
    }

    /**
     * How [source]'s guide can be read: from a whole guide (a server, or an addon with an XMLTV
     * file set), one request per channel (an addon whose channel metas list programmes), or not
     * at all. Live Now reads a whole guide for every channel, and the other kind only for a few.
     */
    suspend fun guideKind(source: LiveTvSource): GuideKind = when (source) {
        is LiveTvSource.MediaServer -> GuideKind.WHOLE
        is LiveTvSource.AddonCatalog -> when {
            addonGuide.hasGuideFile(source.addon) -> GuideKind.WHOLE
            LiveTvAddons.servesMeta(source.addon, source.catalog.apiType) -> GuideKind.PER_CHANNEL
            else -> GuideKind.NONE
        }
    }

    enum class GuideKind { WHOLE, PER_CHANNEL, NONE }

    /** What [channel]'s server will record of [program] (#1690); null when it can't be recorded there. */
    suspend fun schedule(channel: LiveTvChannel, program: LiveTvProgram): ServerLiveSchedule? {
        val recordId = program.recordId ?: return null
        val connectionId = ServerItemRef.parse(channel.videoId)?.connectionId ?: return null
        return serverRepository.call(connectionId) { provider, session -> provider.liveTvSchedule(session, recordId) }
    }

    /** Records [program] once, or its whole [series]; a recording that is already set is taken back. */
    suspend fun toggleRecording(channel: LiveTvChannel, program: LiveTvProgram, schedule: ServerLiveSchedule, series: Boolean) {
        val recordId = program.recordId ?: return
        val connectionId = ServerItemRef.parse(channel.videoId)?.connectionId ?: return
        val existing = if (series) schedule.seriesId else schedule.recordingId
        serverRepository.call(connectionId) { provider, session ->
            if (existing != null) {
                provider.cancelLiveTvRecording(session, existing, series)
            } else {
                provider.recordLiveTv(session, recordId, series)
            }
        }
    }

    /** Recordings from every server with Live TV, newest first per server. */
    suspend fun recordings(): List<LiveTvRecording> = coroutineScope {
        serverRepository.enabledConnections()
            .filter { it.id in serversWithChannels.value }
            .map { connection ->
                async {
                    runSuspendCatching {
                        serverRepository.call(connection.id) { provider, session -> provider.liveTvRecordings(session, RECORDINGS_LIMIT) }
                    }.getOrDefault(emptyList()).map { title ->
                        LiveTvRecording(
                            videoId = title.preview.id,
                            title = title.preview.name,
                            image = title.preview.poster,
                            description = title.preview.description,
                            sourceLabel = serverRepository.sourceLabel(connection)
                        )
                    }
                }
            }
            .awaitAll()
            .flatten()
    }

    /**
     * Every channel of an addon catalog (#749): pages through it with `skip` until a page adds
     * nothing new or [MAX_ADDON_CHANNELS] is reached, since an IPTV addon can list hundreds of
     * channels. Ids are de-duplicated across pages, so the guide's keys stay unique. A failed
     * first page is an error; a failed later page keeps what already loaded.
     */
    private suspend fun addonChannels(source: LiveTvSource.AddonCatalog, genre: String?): LiveTvChannelListing {
        val addon = source.addon
        val catalog = source.catalog
        val supportsSkip = catalog.extra.any { it.name.equals("skip", ignoreCase = true) }
        val pageSize = catalog.pageSize ?: LiveTvAddons.DEFAULT_PAGE_SIZE
        var channels = emptyList<LiveTvChannel>()
        var skip = 0
        var firstPage = true
        while (true) {
            val result = catalogRepository.getCatalog(
                addonBaseUrl = addon.baseUrl,
                addonId = addon.id,
                addonName = addon.displayName,
                catalogId = catalog.id,
                catalogName = catalog.name,
                type = catalog.apiType,
                skip = skip,
                skipStep = pageSize,
                extraArgs = if (genre != null) mapOf(GENRE_EXTRA to genre) else emptyMap(),
                supportsSkip = supportsSkip
            ).first { it !is NetworkResult.Loading }
            val row = when (result) {
                is NetworkResult.Success -> result.data
                is NetworkResult.Error -> if (firstPage) throw LiveTvSourceException(result.message, result.code) else return LiveTvChannelListing(channels, complete = false)
                NetworkResult.Loading -> break
            }
            firstPage = false
            val before = channels.size
            channels = LiveTvAddons.added(channels, row.items.map { LiveTvAddons.channelOf(source.key, catalog.apiType, it) })
            val more = supportsSkip && row.hasMore && row.nextSkip > skip &&
                channels.size > before && channels.size < MAX_ADDON_CHANNELS
            if (!more) break
            skip = row.nextSkip
        }
        return LiveTvChannelListing(channels)
    }

    companion object {
        private const val TAG = "LiveTvRepository"

        /** The Stremio type of live TV, and what a server channel is opened as. */
        const val LIVE_TYPE = LiveTvAddons.LIVE_TYPE
        /** How many channels an addon catalog is paged up to (#749). */
        internal const val MAX_ADDON_CHANNELS = LiveTvAddons.MAX_CHANNELS
        private const val SERVER_PROBE_TIMEOUT_MS = 8_000L
        private const val RECORDINGS_LIMIT = 30
        /** The Stremio extra live addons filter channels by (#751). */
        const val GENRE_EXTRA = LiveTvAddons.GENRE_EXTRA

        /**
         * Catalogs of the Stremio `tv` type that can be browsed: not search-only, and not needing
         * an extra the guide has no way to choose. A required `genre` with options is fine: the
         * guide shows the options as filters and starts on the first (#751).
         */
        internal fun liveCatalogs(addons: List<Addon>): List<LiveTvSource.AddonCatalog> =
            addons.enabledAddons().flatMap { addon ->
                addon.catalogs.filter(LiveTvAddons::isLiveCatalog).map { LiveTvSource.AddonCatalog(addon, it) }
            }
    }
}

/** A source's [channels]; not [complete] when some couldn't be listed. */
class LiveTvChannelListing(val channels: List<LiveTvChannel>, val complete: Boolean = true)
