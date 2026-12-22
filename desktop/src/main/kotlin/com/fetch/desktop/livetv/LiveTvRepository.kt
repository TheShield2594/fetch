package com.fetch.desktop.livetv

import com.fetch.tv.core.livetv.LiveSports
import com.fetch.tv.data.mediaserver.client.ServerAccount
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.client.ServerLiveChannel
import com.fetch.tv.data.mediaserver.client.ServerLiveProgram
import com.fetch.tv.data.mediaserver.client.ServerRecording
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.domain.livetv.LiveChannel
import com.fetch.tv.domain.livetv.LiveProgramme
import com.fetch.tv.domain.livetv.LiveTvAddons
import com.fetch.tv.domain.livetv.XmltvGuide
import com.fetch.tv.domain.livetv.XmltvParser
import com.fetch.tv.domain.livetv.parse
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.supportsExtra
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/** Where Live TV's channels come from: an addon's catalog, or a media server with Live TV. */
sealed interface LiveSource {
    val key: String
    val label: String
    val genres: List<String> get() = emptyList()
    val genreRequired: Boolean get() = false

    data class AddonCatalog(val addon: Addon, val catalog: CatalogDescriptor) : LiveSource {
        override val key: String get() = LiveTvAddons.sourceKey(addon, catalog)
        override val label: String get() = LiveTvAddons.label(addon, catalog)
        override val genres: List<String> get() = LiveTvAddons.genres(catalog)
        override val genreRequired: Boolean get() = LiveTvAddons.genreRequired(catalog)
    }

    data class Server(val account: ServerAccount, override val label: String) : LiveSource {
        override val key: String get() = "$SERVER_KEY_PREFIX${account.id}"
    }

    companion object {
        const val SERVER_KEY_PREFIX = "server:"
    }
}

/** What Live TV asks of the profile's media servers. */
interface LiveTvServers {
    val liveAccounts: List<ServerAccount>
    fun label(account: ServerAccount): String
    suspend fun liveChannels(account: ServerAccount): List<ServerLiveChannel>
    suspend fun livePrograms(account: ServerAccount, itemIds: List<String>, fromMs: Long, toMs: Long): List<ServerLiveProgram>
    suspend fun liveRecordings(account: ServerAccount, limit: Int): List<ServerRecording>
}

/** A finished recording; [videoId] plays it from its server. */
data class LiveRecording(val videoId: String, val recording: ServerRecording, val sourceLabel: String)

/** A source's channels; [genreWidened] when the genre asked for had none, so every channel is listed. */
data class LiveChannelList(val channels: List<LiveChannel>, val genreWidened: Boolean = false)

/**
 * Live TV's channels and guide, by the Android TV's rules as the Apple TV app has them: an addon
 * catalog is paged through, a genre with no channels lists them all, and the guide is a server's
 * own, the addon's XMLTV file, or the programmes in each channel's meta. Channels carry no
 * ratings, so the caller offers none of this to a profile with limits.
 */
class LiveTvRepository(
    /** Outlives a page: a guide file being read, and a server's guide many rows wait for. */
    private val scope: CoroutineScope,
    private val client: AddonClient,
    private val servers: LiveTvServers,
    private val addons: () -> List<Addon>,
    private val xmltvUrls: () -> Map<String, String>,
    /** Opens a guide file for reading; throws when the server refuses it. */
    private val openGuide: (url: String) -> InputStream,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** The profile's media servers that had channels when last asked; null until [probeServers] ran. */
    @Volatile private var serversWithChannels: Set<String>? = null

    fun addonSources(): List<LiveSource.AddonCatalog> = addons().flatMap { addon ->
        addon.catalogs.filter(LiveTvAddons::isLiveCatalog).map { LiveSource.AddonCatalog(addon, it) }
    }

    /** Each live catalog of the profile's addons, then each media server with channels. */
    fun sources(): List<LiveSource> = addonSources() +
        servers.liveAccounts.filter { it.id in serversWithChannels.orEmpty() }.map { LiveSource.Server(it, servers.label(it)) }

    /** Whether [source]'s guide comes whole, rather than as a request for each channel. */
    fun hasWholeGuide(source: LiveSource): Boolean = when (source) {
        is LiveSource.Server -> true
        is LiveSource.AddonCatalog -> xmltvUrls()[source.addon.baseUrl] != null
    }

    /** Asks each media server whether it has channels. Quiet: one that can't be reached just isn't a source. */
    suspend fun probeServers() = coroutineScope {
        serversWithChannels = servers.liveAccounts.map { account ->
            async {
                val channels = quietly { withTimeoutOrNull(PROBE_TIMEOUT_MS) { servers.liveChannels(account) } }
                account.id.takeIf { !channels.isNullOrEmpty() }
            }
        }.awaitAll().filterNotNull().toSet()
    }

    /** Channels listed so far, by type and id: playing one isn't watching a title. */
    private val listed = ConcurrentHashMap.newKeySet<String>()

    /** Whether [videoId] is a live channel: an item of the `tv` type, or any listed here. (`channel` is Stremio's type for channels of videos.) */
    fun isLiveChannel(type: String, videoId: String): Boolean =
        type.equals(LiveTvAddons.LIVE_TYPE, ignoreCase = true) || "$type|$videoId" in listed

    private fun List<LiveChannel>.markListed() = onEach { listed += "${it.type}|${it.videoId}" }

    /** [source]'s channels, narrowed to [genre]; a later page that fails keeps what loaded. */
    suspend fun channels(source: LiveSource, genre: String?): LiveChannelList = when (source) {
        is LiveSource.Server -> LiveChannelList(serverChannels(source).markListed())
        is LiveSource.AddonCatalog -> {
            val picked = genre?.takeIf { it in source.genres } ?: source.genres.firstOrNull().takeIf { source.genreRequired }
            val channels = paged(source, picked)
            if (channels.isEmpty() && picked != null && !source.genreRequired) LiveChannelList(paged(source, null).markListed(), genreWidened = true)
            else LiveChannelList(channels.markListed())
        }
    }

    /**
     * The channels of [source] among [favourites]. A source that needs a genre is read genre by
     * genre until every one is found: the genres they were made in first ([savedGenres]), then the
     * others up to [LiveTvAddons.MAX_FAVOURITE_GENRES] for one saved without.
     */
    suspend fun favourites(source: LiveSource, favourites: Set<String>, savedGenres: Map<String, String>): List<LiveChannel> {
        val wanted = favourites.filter { it.startsWith("${source.key}|") }.toSet()
        if (wanted.isEmpty()) return emptyList()
        if (source !is LiveSource.AddonCatalog) return channels(source, null).channels.filter { it.key in wanted }
        val genres: List<String?> = if (source.genreRequired) {
            val known = wanted.mapNotNull { savedGenres[it] }.filter { it in source.genres }.distinct()
            val unknown = wanted.any { savedGenres[it] !in source.genres }
            known + if (unknown) (source.genres - known.toSet()).take(LiveTvAddons.MAX_FAVOURITE_GENRES) else emptyList()
        } else {
            listOf(null)
        }
        val found = LinkedHashMap<String, LiveChannel>()
        for (genre in genres) {
            val page = try {
                paged(source, genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // One genre that fails doesn't hide the favourites found in the others.
                if (genres.size == 1) throw e else continue
            }
            page.filter { it.key in wanted }.forEach { found.putIfAbsent(it.key, it) }
            if (found.size == wanted.size) break
        }
        return found.values.toList().markListed()
    }

    private suspend fun serverChannels(source: LiveSource.Server): List<LiveChannel> = servers.liveChannels(source.account).map { channel ->
        LiveChannel(
            sourceKey = source.key,
            videoId = ServerItemRef(source.account.id, channel.itemId).encode(),
            type = LiveTvAddons.LIVE_TYPE,
            name = channel.name,
            number = channel.number,
            logo = channel.logo
        )
    }

    private suspend fun paged(source: LiveSource.AddonCatalog, genre: String?): List<LiveChannel> {
        val extra = if (genre != null) mapOf(LiveTvAddons.GENRE_EXTRA to genre) else emptyMap()
        val supportsSkip = source.catalog.supportsExtra("skip")
        var channels = emptyList<LiveChannel>()
        var skip = 0
        while (true) {
            val page = try {
                withContext(Dispatchers.IO) { client.catalog(source.addon, source.catalog, skip = skip, extra = extra) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (skip == 0) throw e else break
            }
            val before = channels.size
            channels = LiveTvAddons.added(channels, page.map { LiveTvAddons.channelOf(source.key, source.catalog.apiType, it) })
            if (!supportsSkip || page.isEmpty() || channels.size == before || channels.size >= LiveTvAddons.MAX_CHANNELS) break
            skip += page.size
        }
        return channels
    }

    // --- The guide ---

    private class Kept(val programmes: List<LiveProgramme>, val at: Long)

    private val kept = ConcurrentHashMap<String, Kept>()

    private fun fresh(key: String): List<LiveProgramme>? = kept[key]?.takeIf { now() - it.at < GUIDE_TTL_MS }?.programmes

    private fun keep(key: String, programmes: List<LiveProgramme>): List<LiveProgramme> {
        kept[key] = Kept(programmes, now())
        return programmes
    }

    /** What is on [channel] from now on; empty without a guide. A read that fails keeps the guide read before. */
    suspend fun programmes(channel: LiveChannel): List<LiveProgramme> {
        fresh(channel.key)?.let { return it }
        if (channel.sourceKey.startsWith(LiveSource.SERVER_KEY_PREFIX)) return serverProgrammes(channel, listOf(channel))
        val owner = addonSources().firstOrNull { it.key == channel.sourceKey }?.addon ?: return emptyList()
        // The addon's XMLTV guide first; a channel it doesn't name falls back to the meta.
        xmltvUrls()[owner.baseUrl]?.let { guide(it) }?.let { guide ->
            guide.match(channel.tvgId, channel.videoId, channel.name)?.let { id ->
                return keep(channel.key, guide.programmesFor(id).map { it.toProgramme(channel.key) })
            }
        }
        if (!LiveTvAddons.servesMeta(owner, channel.type)) return emptyList()
        val meta = quietly {
            withTimeoutOrNull(META_TIMEOUT_MS) { withContext(Dispatchers.IO) { client.meta(listOf(owner), channel.type, channel.videoId) } }
        } ?: return kept[channel.key]?.programmes.orEmpty()
        return keep(channel.key, LiveTvAddons.programmesFromVideos(channel.key, meta.videos))
    }

    /** Reads the guide of [channels] together, for a server, whose guide is one request for many. */
    suspend fun preload(channels: List<LiveChannel>) {
        val first = channels.firstOrNull { it.sourceKey.startsWith(LiveSource.SERVER_KEY_PREFIX) && fresh(it.key) == null } ?: return
        serverProgrammes(first, channels)
    }

    /** Server guide reads on their way: rows asking at once share one. */
    private val serverReads = HashMap<String, Deferred<Unit>>()
    private val serverReadsLock = Mutex()

    private suspend fun serverProgrammes(channel: LiveChannel, around: List<LiveChannel>): List<LiveProgramme> {
        val ref = ServerItemRef.parse(channel.videoId) ?: return emptyList()
        val account = servers.liveAccounts.firstOrNull { it.id == ref.connectionId } ?: return emptyList()
        serverReadsLock.withLock { serverReads[account.id]?.takeIf { it.isActive } }?.let { pending ->
            pending.join()
            fresh(channel.key)?.let { return it }
        }
        val read = serverReadsLock.withLock {
            scope.async { readServerGuide(account, listOf(channel) + around) }.also { serverReads[account.id] = it }
        }
        read.join()
        return kept[channel.key]?.programmes.orEmpty()
    }

    private suspend fun readServerGuide(account: ServerAccount, channels: List<LiveChannel>) {
        val wanted = channels.distinctBy { it.key }.filter { fresh(it.key) == null }.mapNotNull { channel ->
            ServerItemRef.parse(channel.videoId)?.takeIf { it.connectionId == account.id }?.let { channel to it.itemId }
        }.take(SERVER_GUIDE_BATCH)
        if (wanted.isEmpty()) return
        val at = now()
        val read = quietly {
            withTimeoutOrNull(META_TIMEOUT_MS) { servers.livePrograms(account, wanted.map { it.second }, at, at + SERVER_GUIDE_MS) }
        } ?: return // Kept as it was, and tried again.
        val byChannel = read.groupBy { it.channelItemId }
        wanted.forEach { (channel, itemId) ->
            val programmes = byChannel[itemId].orEmpty().map { program ->
                LiveProgramme(
                    channelKey = channel.key,
                    title = program.episodeTitle?.takeIf { it.isNotBlank() }?.let { "${program.title}: $it" } ?: program.title,
                    startMs = program.startMs,
                    endMs = program.endMs,
                    description = program.overview,
                    categories = program.genres,
                    previouslyShown = program.isRepeat,
                    image = program.image
                )
            }
            keep(channel.key, programmes.ifEmpty { kept[channel.key]?.programmes.orEmpty() })
        }
    }

    private class GuideFile(val guide: XmltvGuide?, val at: Long, val untilMs: Long)

    private val guides = HashMap<String, GuideFile>()
    private val guideLock = Mutex()

    /** The XMLTV guide at [url], a day of it, kept for hours; a failed read is tried again after a few minutes. */
    private suspend fun guide(url: String): XmltvGuide? = guideLock.withLock {
        val at = now()
        guides[url]?.takeIf { if (it.guide == null) at - it.at < XMLTV_RETRY_MS else at - it.at < XMLTV_TTL_MS && it.untilMs >= at + SERVER_GUIDE_MS }
            ?.let { return@withLock it.guide }
        // Read apart from whoever asked first: a big file that outlasts that page is still there for the next.
        val until = at + XMLTV_AHEAD_MS
        val guide = scope.async(Dispatchers.IO) {
            quietly {
                withTimeoutOrNull(XMLTV_TIMEOUT_MS) {
                    runInterruptible { openGuide(url).use { XmltvParser.parse(it, at - XMLTV_BEHIND_MS, until) } }
                }
            }
        }.await()
        guides[url] = GuideFile(guide, at, until)
        guide
    }

    /** Forgets the guides read, after a guide address changed. */
    suspend fun forgetGuides() {
        guideLock.withLock { guides.clear() }
        kept.clear()
    }

    // --- Recordings ---

    suspend fun recordings(): List<LiveRecording> = coroutineScope {
        sources().filterIsInstance<LiveSource.Server>().map { source ->
            async {
                quietly { servers.liveRecordings(source.account, RECORDINGS_LIMIT) }.orEmpty()
                    .map { LiveRecording(ServerItemRef(source.account.id, it.itemId).encode(), it, source.label) }
            }
        }.awaitAll().flatten()
    }

    // --- Live now on Home ---

    /** What a look at the guides found: programmes on or coming up, and each source's channels. */
    class LiveNowLook(val candidates: List<LiveSports.Candidate>, val lineups: Map<String, List<LiveChannel>>)

    /** Looks through every source's guide for Home's Live now row; one that fails or is slow is left out. */
    suspend fun lookForLiveNow(): LiveNowLook = coroutineScope {
        val looks = sources().map { source ->
            async {
                quietly {
                    withTimeoutOrNull(LIVE_NOW_SOURCE_TIMEOUT_MS) {
                        when (source) {
                            is LiveSource.Server -> serverLiveNow(source)
                            is LiveSource.AddonCatalog -> addonLiveNow(source)
                        }
                    }
                }?.let { source.key to it }
            }
        }.awaitAll().filterNotNull()
        LiveNowLook(looks.flatMap { it.second.second }, looks.associate { it.first to it.second.first })
    }

    private suspend fun serverLiveNow(source: LiveSource.Server): Pair<List<LiveChannel>, List<LiveSports.Candidate>> {
        val channels = channels(source, null).channels
        for (read in 0 until LIVE_NOW_SERVER_READS) {
            val missing = channels.filter { fresh(it.key) == null }
            if (missing.isEmpty()) break
            serverProgrammes(missing.first(), missing)
            if (fresh(missing.first().key) == null) break
        }
        return channels to channels.flatMap { c -> kept[c.key]?.programmes.orEmpty().map { LiveSports.Candidate(c, it) } }
    }

    /**
     * Every channel with an XMLTV file; without one, where each channel's guide is a request of
     * its own, only those of its sports genres and those named like sports channels.
     */
    private suspend fun addonLiveNow(source: LiveSource.AddonCatalog): Pair<List<LiveChannel>, List<LiveSports.Candidate>>? {
        val url = xmltvUrls()[source.addon.baseUrl]
        if (url == null && !LiveTvAddons.servesMeta(source.addon, source.catalog.apiType)) return null
        val sports = LinkedHashMap<String, LiveChannel>()
        source.genres.filter(LiveSports::isSportsGenre).take(LIVE_NOW_SPORTS_GENRES).forEach { genre ->
            quietly { paged(source, genre) }?.forEach { sports.putIfAbsent(it.key, it) }
        }
        val every = if (source.genreRequired) emptyList() else paged(source, null)
        if (url != null) {
            val channels = (sports.values + every).distinctBy { it.key }.markListed()
            val guide = guide(url) ?: return null
            val at = now()
            val candidates = withContext(Dispatchers.Default) {
                channels.flatMap { channel ->
                    val id = guide.match(channel.tvgId, channel.videoId, channel.name) ?: return@flatMap emptyList()
                    guide.programmesFor(id).filter { it.endMs > at && it.startMs <= at + UPCOMING_MS }
                        .map { LiveSports.Candidate(channel, it.toProgramme(channel.key), inSportsGenre = channel.key in sports) }
                }
            }
            return every.ifEmpty { channels } to candidates
        }
        val channels = (sports.values + every.filter { LiveSports.isSportsChannelName(it.name) })
            .distinctBy { it.key }.take(LIVE_NOW_LOOKUPS).markListed()
        val candidates = coroutineScope {
            channels.map { c -> async { programmes(c).map { LiveSports.Candidate(c, it, inSportsGenre = c.key in sports) } } }.awaitAll().flatten()
        }
        return channels to candidates
    }

    /** [block]'s result, or null when it fails: a guide or a server that can't be read is left out, not an error. */
    private suspend fun <T> quietly(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val PROBE_TIMEOUT_MS = 8_000L
        private const val META_TIMEOUT_MS = 10_000L
        private const val GUIDE_TTL_MS = 30 * 60 * 1000L
        private const val SERVER_GUIDE_MS = 6 * 60 * 60 * 1000L
        private const val SERVER_GUIDE_BATCH = 100
        private const val XMLTV_TTL_MS = 6 * 60 * 60 * 1000L
        private const val XMLTV_RETRY_MS = 5 * 60 * 1000L
        private const val XMLTV_BEHIND_MS = 60 * 60 * 1000L
        private const val XMLTV_AHEAD_MS = 26 * 60 * 60 * 1000L
        private const val XMLTV_TIMEOUT_MS = 90_000L
        private const val RECORDINGS_LIMIT = 30
        const val LIVE_NOW_TTL_MS = 3 * 60 * 1000L
        private const val LIVE_NOW_SOURCE_TIMEOUT_MS = 20_000L
        private const val LIVE_NOW_LOOKUPS = 40
        private const val LIVE_NOW_SPORTS_GENRES = 4
        private const val LIVE_NOW_SERVER_READS = 10
        /** How far ahead games coming up are looked for, as far as the guide goes. */
        const val UPCOMING_MS = 36 * 60 * 60 * 1000L
    }
}
