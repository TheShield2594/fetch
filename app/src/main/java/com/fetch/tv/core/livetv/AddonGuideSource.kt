package com.fetch.tv.core.livetv

import android.util.Log
import com.fetch.tv.core.network.NetworkResult
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.domain.livetv.guideImageUrl
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.Video
import com.fetch.tv.domain.repository.MetaRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Guide data for addon channels (#684), which the Stremio protocol doesn't carry:
 * - the addon's own XMLTV guide, when one is set for it in Live TV settings, matched to its
 *   channels by `tvg-id` or by name;
 * - otherwise the channel's meta, when the addon lists programmes there as `videos` with
 *   `released` times, as some IPTV addons do.
 *
 * Only the channels asked for are looked up (the guide asks for the rows on screen), and both
 * kinds are cached: a guide file is read once for a day of programmes, a channel's meta for a while.
 */
@Singleton
class AddonGuideSource internal constructor(
    private val metaRepository: MetaRepository,
    private val xmltvUrls: suspend () -> Map<String, String>,
    private val download: suspend (String) -> InputStream,
    private val clock: () -> Long
) {
    @Inject
    constructor(
        metaRepository: MetaRepository,
        settings: LiveTvSettingsDataStore,
        @Named("addonPermissive") http: OkHttpClient
    ) : this(
        metaRepository = metaRepository,
        xmltvUrls = { settings.xmltvUrls.first() },
        download = { url -> openUrl(http, url) },
        clock = System::currentTimeMillis
    )

    private class CachedGuide(val guide: XmltvGuide?, val loadedAtMs: Long, val coversUntilMs: Long)
    private class CachedPrograms(val programs: List<LiveTvProgram>, val loadedAtMs: Long)

    private val guides = ConcurrentHashMap<String, CachedGuide>()
    private val guideLocks = ConcurrentHashMap<String, Mutex>()
    private val metaPrograms = ConcurrentHashMap<String, CachedPrograms>()

    /**
     * The programmes of [channels] (all from [addon]) that overlap [fromMs] to [toMs]. With
     * [metaLookups] off, only the XMLTV guide is read: a channel it doesn't match gets nothing
     * rather than a meta request each, so a caller can ask for a whole lineup at once (Live Now).
     */
    suspend fun programs(
        addon: Addon,
        channels: List<LiveTvChannel>,
        fromMs: Long,
        toMs: Long,
        metaLookups: Boolean = true
    ): List<LiveTvProgram> {
        if (channels.isEmpty()) return emptyList()
        val guide = xmltvUrl(addon)?.let { xmltv(it, toMs) }
        return coroutineScope {
            channels.map { channel ->
                async {
                    val matched = guide?.match(channel.tvgId, channel.videoId, channel.name)
                    if (matched != null) {
                        guide.programmesFor(matched).map { it.toProgram(channel.key) }
                    } else if (metaLookups && servesMeta(addon, channel.type)) {
                        metaPrograms(addon, channel)
                    } else {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }.filter { it.endMs > fromMs && it.startMs < toMs }
    }

    /** Whether an XMLTV guide file is set for [addon] in Live TV settings. */
    suspend fun hasGuideFile(addon: Addon): Boolean = xmltvUrl(addon) != null

    private suspend fun xmltvUrl(addon: Addon): String? = xmltvUrls()[addon.baseUrl]?.takeIf { it.isNotBlank() }

    /** Forgets the guide files, so a changed or newly set URL is read again. */
    fun clearGuides() {
        guides.clear()
    }

    private suspend fun xmltv(url: String, toMs: Long): XmltvGuide? {
        val lock = guideLocks.getOrPut(url) { Mutex() }
        return lock.withLock {
            val now = clock()
            guides[url]?.takeIf { cached ->
                // A remembered failure only waits out its retry time: how far it "covered" means
                // nothing, and checking it would refetch the file on every scroll ahead.
                now - cached.loadedAtMs < GUIDE_TTL_MS && (cached.guide == null || cached.coversUntilMs >= toMs)
            }?.let { return@withLock it.guide }
            val from = now - GUIDE_KEEP_BEHIND_MS
            val until = maxOf(toMs, now + GUIDE_KEEP_AHEAD_MS)
            val guide = runSuspendCatching {
                withContext(Dispatchers.IO) { download(url).use { XmltvParser.parse(it, from, until) } }
            }.onFailure { Log.w(TAG, "Couldn't read the XMLTV guide: ${it.message}") }.getOrNull()
            // A failed read is remembered for a short while, so the guide doesn't retry on every scroll.
            guides[url] = CachedGuide(guide, if (guide == null) now - GUIDE_TTL_MS + FAILURE_RETRY_MS else now, until)
            guide
        }
    }

    private suspend fun metaPrograms(addon: Addon, channel: LiveTvChannel): List<LiveTvProgram> {
        val now = clock()
        metaPrograms[channel.key]?.takeIf { now - it.loadedAtMs < META_TTL_MS }?.let { return it.programs }
        val meta = runSuspendCatching {
            withTimeoutOrNull(META_TIMEOUT_MS) {
                metaRepository.getMeta(addon.baseUrl, channel.type, channel.videoId).first { it !is NetworkResult.Loading }
            }
        }.getOrNull()
        // Only an answer is cached. A timeout or error isn't "this channel has no guide": caching it
        // would hide the guide for the whole TTL, when the next request may well succeed.
        val success = meta as? NetworkResult.Success ?: return emptyList()
        val programs = success.data.videos?.let { programmesFromVideos(channel.key, it) }.orEmpty()
        metaPrograms[channel.key] = CachedPrograms(programs, now)
        return programs
    }

    internal companion object {
        private const val TAG = "AddonGuideSource"
        private const val GUIDE_TTL_MS = 6 * 60 * 60 * 1000L
        private const val FAILURE_RETRY_MS = 5 * 60 * 1000L
        private const val GUIDE_KEEP_BEHIND_MS = 60 * 60 * 1000L
        private const val GUIDE_KEEP_AHEAD_MS = 26 * 60 * 60 * 1000L
        private const val META_TTL_MS = 30 * 60 * 1000L
        private const val META_TIMEOUT_MS = 10_000L
        /** A programme with no runtime and nothing after it is shown this long. */
        private const val LAST_PROGRAMME_FALLBACK_MS = 30 * 60 * 1000L

        /** Whether [addon] answers meta requests for channels of [type]. */
        fun servesMeta(addon: Addon, type: String): Boolean = addon.resources.any { resource ->
            resource.name == "meta" &&
                (resource.types.ifEmpty { addon.rawTypes }).any { it.equals(type, ignoreCase = true) }
        }

        /**
         * A channel's programmes from its meta's `videos`: each one with a `released` time starts
         * then and runs for its runtime, else until the next one starts. Videos without a time
         * aren't programmes (an addon's archive, say).
         */
        fun programmesFromVideos(channelKey: String, videos: List<Video>): List<LiveTvProgram> {
            val timed = videos.mapNotNull { video ->
                val start = video.released?.let(::parseReleased) ?: return@mapNotNull null
                video to start
            }.sortedBy { it.second }
            return timed.mapIndexedNotNull { index, (video, start) ->
                val next = timed.getOrNull(index + 1)?.second
                val end = video.runtime?.takeIf { it > 0 }?.let { start + it * 60_000L }
                    ?: next
                    ?: (start + LAST_PROGRAMME_FALLBACK_MS)
                val title = video.title.trim().ifEmpty { return@mapIndexedNotNull null }
                if (end <= start) null else {
                    LiveTvProgram(channelKey, title, start, end, image = guideImageUrl(video.thumbnail))
                }
            }
        }

        private fun parseReleased(value: String): Long? =
            runCatching { Instant.parse(value.trim()).toEpochMilli() }.getOrNull()

        private fun openUrl(http: OkHttpClient, url: String): InputStream {
            val request = Request.Builder().url(url).build()
            val response = http.newCall(request).execute()
            if (!response.isSuccessful) {
                response.close()
                throw IOException("HTTP ${response.code}")
            }
            return response.body?.byteStream() ?: throw IOException("Empty guide")
        }
    }
}

private fun XmltvProgramme.toProgram(channelKey: String) = LiveTvProgram(
    channelKey = channelKey,
    title = subTitle?.let { "$title: $it" } ?: title,
    startMs = startMs,
    endMs = endMs,
    categories = categories,
    previouslyShown = previouslyShown,
    image = icon
)
