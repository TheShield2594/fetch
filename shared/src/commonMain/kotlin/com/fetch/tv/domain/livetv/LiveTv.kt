package com.fetch.tv.domain.livetv

import com.fetch.tv.core.util.parseIsoInstantMillis
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.Video

/**
 * A channel in the Live TV guide, on the Android TV and the Apple TV. [videoId] and [type] are
 * what its sources are asked for with.
 */
data class LiveChannel(
    val sourceKey: String,
    val videoId: String,
    val type: String,
    val name: String,
    /** Its channel number, when the source gives one (a media server; addons don't). */
    val number: String? = null,
    val logo: String? = null,
    val description: String? = null,
    /** Its id in an XMLTV guide (a playlist's `tvg-id`): addons build channel ids from it. */
    val tvgId: String? = null
) {
    /** One key for each channel of each source, for favourites and the guide. */
    val key: String get() = "$sourceKey|$videoId"
}

/** A programme in the guide, in epoch milliseconds. */
data class LiveProgramme(
    val channelKey: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    /** What it's about, when the source says (#751). */
    val description: String? = null,
    /** The guide's categories or genres ("Sports", "Football"), when it gives any (Live Now). */
    val categories: List<String> = emptyList(),
    /** The guide marks it as a repeat (XMLTV `<previously-shown>`). */
    val previouslyShown: Boolean = false,
    /** A picture of it, when the guide has one (#1676); an http(s) address. */
    val image: String? = null,
    /** The media server's id for it, to record it by (#1690); null when it can't be recorded. */
    val recordId: String? = null,
    /** It's an episode, so its whole series can be recorded too. */
    val inSeries: Boolean = false,
    /** Where it can be watched from its start, once it has begun (#1695); an http(s) address. */
    val catchUpUrl: String? = null
)

/** [url] as a picture's address: trimmed, and only when it is an http(s) one, as guides also hold file names. */
fun guideImageUrl(url: String?): String? = httpAddress(url)

/** [url] trimmed, when it is an http(s) address. */
internal fun httpAddress(url: String?): String? = url?.trim()?.takeIf {
    it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
}

/**
 * The guide's time window, as the Android TV's: three hours wide, starting on a half hour, moving
 * by half hours, never before now's half hour and never past about a day ahead.
 */
object LiveGuideWindow {
    const val SLOT_MS = 30 * 60 * 1000L
    const val WIDTH_MS = 3 * 60 * 60 * 1000L
    const val MAX_AHEAD_MS = 24 * 60 * 60 * 1000L
    /** How far back a guide with programmes to watch again goes (#1695). */
    const val CATCH_UP_MS = 24 * 60 * 60 * 1000L

    fun startFor(nowMs: Long): Long = nowMs - (nowMs % SLOT_MS)

    fun latestStart(nowMs: Long): Long = startFor(nowMs) + MAX_AHEAD_MS - WIDTH_MS

    /** [windowStartMs] kept in range; [behindMs] is how far before now it may start. */
    fun clamp(windowStartMs: Long, nowMs: Long, behindMs: Long = 0L): Long =
        windowStartMs.coerceIn(startFor(nowMs) - behindMs, latestStart(nowMs))

    /** The window moved by [slots] half hours, clamped. */
    fun shift(windowStartMs: Long, slots: Int, nowMs: Long, behindMs: Long = 0L): Long =
        clamp(startFor(windowStartMs) + slots * SLOT_MS, nowMs, behindMs)
}

/**
 * Live TV from addons, as the Android TV reads it: catalogs of the Stremio `tv` type (IPTV and
 * live-TV addons), each a source of channels, which may be narrowed by the catalog's own genres.
 */
object LiveTvAddons {
    /** The Stremio type of live TV. */
    const val LIVE_TYPE = "tv"
    const val GENRE_EXTRA = "genre"
    /** How many channels a catalog is paged up to, as on the Android TV. */
    const val MAX_CHANNELS = 2_000

    /** Genres read, at most, to find a source's favourites when it can't be listed without one. */
    const val MAX_FAVOURITE_GENRES = 30
    const val DEFAULT_PAGE_SIZE = 100
    /** A programme with no runtime and nothing after it is shown this long. */
    const val LAST_PROGRAMME_FALLBACK_MS = 30 * 60 * 1000L

    /**
     * Whether [catalog] lists live channels the guide can show: of the `tv` type, not search
     * only, and needing nothing but `skip` or a `genre` it gives options for.
     */
    fun isLiveCatalog(catalog: CatalogDescriptor): Boolean =
        catalog.apiType.equals(LIVE_TYPE, ignoreCase = true) &&
            !catalog.isSearchOnlyCatalog() &&
            catalog.extraRequired.all { isChoosable(catalog, it) } &&
            catalog.extra.none { it.isRequired && !isChoosable(catalog, it.name) }

    private fun isChoosable(catalog: CatalogDescriptor, name: String): Boolean =
        name.equals("skip", ignoreCase = true) || (name.equals(GENRE_EXTRA, ignoreCase = true) && genres(catalog).isNotEmpty())

    /** The catalog's genre options (a category or a country), blank ones left out. */
    fun genres(catalog: CatalogDescriptor): List<String> =
        catalog.extra.firstOrNull { it.name.equals(GENRE_EXTRA, ignoreCase = true) }?.options.orEmpty().filter { it.isNotBlank() }

    /** The catalog can't be listed without a genre, so the guide has no "All". */
    fun genreRequired(catalog: CatalogDescriptor): Boolean =
        catalog.extra.any { it.name.equals(GENRE_EXTRA, ignoreCase = true) && it.isRequired } ||
            catalog.extraRequired.any { it.equals(GENRE_EXTRA, ignoreCase = true) }

    fun sourceKey(addon: Addon, catalog: CatalogDescriptor): String = "addon:${addon.baseUrl}:${catalog.apiType}:${catalog.id}"

    /** The addon's name, with the catalog's when it says something more. */
    fun label(addon: Addon, catalog: CatalogDescriptor): String =
        if (catalog.name.isBlank() || catalog.name.equals(addon.displayName, ignoreCase = true)) addon.displayName
        else "${addon.displayName} · ${catalog.name}"

    /** Whether [addon] answers meta requests for channels of [type], where some keep their programmes. */
    fun servesMeta(addon: Addon, type: String): Boolean = addon.resources.any { resource ->
        resource.name == "meta" && resource.types.ifEmpty { addon.rawTypes }.any { it.equals(type, ignoreCase = true) }
    }

    /** [item] of a catalog of [catalogType] as a channel of [sourceKey]. */
    fun channelOf(sourceKey: String, catalogType: String, item: MetaPreview): LiveChannel = LiveChannel(
        sourceKey = sourceKey,
        videoId = item.id,
        type = item.rawType.ifBlank { catalogType },
        name = item.name,
        logo = item.logo ?: item.poster,
        description = item.description,
        tvgId = item.id.substringAfterLast(':').takeIf { it.isNotBlank() && it != item.id }
    )

    /**
     * [existing] with the channels of one more [page] added: the first of each id, up to
     * [MAX_CHANNELS]. Paging stops when a page adds none.
     */
    fun added(existing: List<LiveChannel>, page: List<LiveChannel>): List<LiveChannel> {
        val seen = existing.mapTo(HashSet()) { it.videoId }
        val out = existing.toMutableList()
        for (channel in page) {
            if (out.size >= MAX_CHANNELS) break
            if (channel.videoId.isBlank() || !seen.add(channel.videoId)) continue
            out += channel
        }
        return out
    }

    /**
     * A channel's programmes from its meta's `videos`, as the Android TV reads them: each one
     * with a `released` time starts then and runs for its runtime, else until the next starts.
     * Videos without a time aren't programmes.
     */
    fun programmesFromVideos(channelKey: String, videos: List<Video>): List<LiveProgramme> {
        // Untitled entries are left out first, so the one before runs on to the next shown.
        val timed = videos.mapNotNull { video ->
            if (video.title.isBlank()) return@mapNotNull null
            val start = video.released?.trim()?.let(::parseIsoInstantMillis) ?: return@mapNotNull null
            video to start
        }.sortedBy { it.second }
        return timed.mapIndexedNotNull { index, (video, start) ->
            val next = timed.getOrNull(index + 1)?.second
            val end = video.runtime?.takeIf { it > 0 }?.let { start + it * 60_000L } ?: next ?: (start + LAST_PROGRAMME_FALLBACK_MS)
            if (end <= start) null else {
                LiveProgramme(
                    channelKey = channelKey,
                    title = video.title.trim(),
                    startMs = start,
                    endMs = end,
                    description = video.overview?.takeIf { it.isNotBlank() },
                    image = guideImageUrl(video.thumbnail),
                    // A programme that has begun with a stream of its own is one to watch again.
                    // One that needs headers can't be opened by its address alone.
                    catchUpUrl = video.streams.firstNotNullOfOrNull { stream ->
                        httpAddress(stream.url).takeIf { stream.behaviorHints?.proxyHeaders == null }
                    }
                )
            }
        }
    }

    /** What is on at [nowMs] and what follows it, from a channel's programmes. */
    fun nowAndNext(programmes: List<LiveProgramme>, nowMs: Long): Pair<LiveProgramme?, LiveProgramme?> {
        val sorted = programmes.sortedBy { it.startMs }
        val now = sorted.firstOrNull { it.startMs <= nowMs && nowMs < it.endMs }
        val next = sorted.firstOrNull { it.startMs >= (now?.endMs ?: nowMs) }
        return now to next
    }
}
