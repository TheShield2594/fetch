package com.fetch.tv.data.mediaserver.plex

import com.fetch.tv.data.mediaserver.ServerLiveChannel
import com.fetch.tv.data.mediaserver.ServerLiveProgram
import com.fetch.tv.data.mediaserver.ServerLiveSchedule
import java.net.URLDecoder

/**
 * A Plex Live TV channel as a server item id (#683): `livetv:<dvr key>:<channel identifier>`.
 * Plex channels aren't library items, and tuning one needs both its DVR and its guide identifier,
 * so the id carries them. Library rating keys are plain numbers, so the two never collide.
 */
internal data class PlexLiveChannelId(val dvrKey: String, val channelIdentifier: String) {
    fun encode(): String = "$PREFIX$dvrKey:$channelIdentifier"

    companion object {
        private const val PREFIX = "livetv:"

        fun isChannel(itemId: String): Boolean = itemId.startsWith(PREFIX)

        fun parse(itemId: String): PlexLiveChannelId? {
            if (!isChannel(itemId)) return null
            val body = itemId.removePrefix(PREFIX)
            val dvr = body.substringBefore(':', "")
            val channel = body.substringAfter(':', "")
            if (dvr.isBlank() || channel.isBlank()) return null
            return PlexLiveChannelId(dvr, channel)
        }
    }
}

/** Turning Plex's DVR, lineup, grid and subscription answers into the guide's terms. Pure, for tests. */
internal object PlexLiveTv {
    /**
     * [lineup]'s channels that [dvr] has turned on, in lineup order. A DVR with no channel
     * mappings (an older server, or one that leaves them out) keeps them all.
     */
    fun channels(
        dvr: PlexDvr,
        lineup: List<PlexEpgChannel>,
        image: (String?) -> String?
    ): List<ServerLiveChannel> {
        val dvrKey = dvr.key?.takeIf { it.isNotBlank() } ?: return emptyList()
        val mappings = dvr.devices.flatMap { it.channelMappings }
        val disabled = mappings.filterNot { it.isEnabled }.mapNotNull { it.lineupIdentifier }.toSet()
        val enabled = mappings.filter { it.isEnabled }.mapNotNull { it.lineupIdentifier }.toSet()
        return lineup.mapNotNull { channel ->
            val identifier = channel.identifier?.takeIf { it.isNotBlank() }
                ?: channel.key?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val ids = setOfNotNull(channel.identifier, channel.key)
            // A mapping list that names the channel decides; an unnamed one is on unless turned off.
            if (ids.any { it in disabled } && ids.none { it in enabled }) return@mapNotNull null
            val number = (channel.vcn ?: channel.channelVcn)?.takeIf { it.isNotBlank() }
            ServerLiveChannel(
                itemId = PlexLiveChannelId(dvrKey, identifier).encode(),
                name = channel.title?.takeIf { it.isNotBlank() }
                    ?: channel.callSign?.takeIf { it.isNotBlank() }
                    ?: number
                    ?: identifier,
                number = number,
                logo = image(channel.thumb)
            )
        }.distinctBy { it.itemId }
    }

    /**
     * The airings in [grid] on [channels] of [dvrKey] that overlap [fromMs] to [toMs]. An episode
     * shows its series name with the episode title; a movie or a one-off shows its own title.
     */
    fun programs(
        dvrKey: String,
        grid: List<PlexGuideItem>,
        channels: Set<String>,
        fromMs: Long,
        toMs: Long,
        image: (String?) -> String? = { null }
    ): List<ServerLiveProgram> = grid.flatMap { item ->
        val series = item.grandparentTitle?.takeIf { it.isNotBlank() }
        val title = series ?: item.title?.takeIf { it.isNotBlank() } ?: return@flatMap emptyList()
        // Wide art first, as it fills a card and the hero; a poster is better than nothing (#1676).
        val picture = listOf(item.art, item.grandparentArt, item.thumb, item.grandparentThumb)
            .firstOrNull { !it.isNullOrBlank() }?.let(image)
        // The guide's own id for it, which the DVR records by (#1690).
        val guid = listOf(item.guid, item.ratingKey).firstOrNull { it?.startsWith(GUID_PREFIX) == true }
        val genres = item.genres.mapNotNull { it.tag?.trim()?.takeIf(String::isNotEmpty) }.distinct()
        item.media.mapNotNull { airing ->
            val channel = airing.channelIdentifier?.takeIf { it in channels } ?: return@mapNotNull null
            val start = airing.beginsAt?.times(1_000L) ?: return@mapNotNull null
            val end = airing.endsAt?.times(1_000L) ?: return@mapNotNull null
            if (end <= start || end <= fromMs || start >= toMs) return@mapNotNull null
            ServerLiveProgram(
                channelItemId = PlexLiveChannelId(dvrKey, channel).encode(),
                title = title,
                startMs = start,
                endMs = end,
                overview = item.summary,
                episodeTitle = item.title?.takeIf { series != null && it.isNotBlank() && it != series },
                genres = genres,
                image = picture,
                recordId = guid,
                inSeries = series != null
            )
        }
    }.distinctBy { Triple(it.channelItemId, it.startMs, it.title) }.sortedBy { it.startMs }

    /** Finished recordings in [subscriptions]: grabs that completed into a library item, newest first. */
    fun recordings(subscriptions: List<PlexMediaSubscription>): List<PlexGrabItem> =
        subscriptions.asSequence()
            .flatMap { it.grabs.asSequence() }
            .filter { it.status?.lowercase() in COMPLETE }
            .mapNotNull { grab -> grab.item?.takeIf { !it.ratingKey.isNullOrBlank() } }
            .distinctBy { it.ratingKey }
            .sortedByDescending { it.addedAt ?: 0L }
            .toList()

    /**
     * What [subscriptions] will record of the programme [guid]. Watching a channel makes a
     * subscription too, but one that saves to no library, so those are passed over.
     */
    fun schedule(subscriptions: List<PlexMediaSubscription>, guid: String): ServerLiveSchedule {
        val matching = subscriptions.filter { subscription ->
            (subscription.targetLibrarySectionID ?: 0L) > 0L &&
                subscription.grabs.any { it.status?.lowercase() in PENDING && it.item?.guid == guid }
        }
        fun idOf(series: Boolean) = matching.firstOrNull { (it.type == TYPE_SHOW) == series }
            ?.key?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        return ServerLiveSchedule(recordingId = idOf(series = false), seriesId = idOf(series = true))
    }

    /** The request that records one programme, or its [series], from the DVR's template; null when it has none. */
    fun subscriptionQuery(templates: List<PlexSubscriptionTemplate>, series: Boolean): Map<String, String>? {
        val options = templates.flatMap { it.options }.filter {
            !it.parameters.isNullOrBlank() && if (series) it.type == TYPE_SHOW else it.type == TYPE_EPISODE || it.type == TYPE_MOVIE
        }
        val option = options.firstOrNull { it.selected == true } ?: options.firstOrNull() ?: return null
        return buildMap {
            option.parameters.orEmpty().split('&').filter { '=' in it }.forEach { pair ->
                put(decode(pair.substringBefore('=')), decode(pair.substringAfter('=')))
            }
            option.type?.let { put("type", it.toString()) }
            option.targetLibrarySectionID?.let { put("targetLibrarySectionID", it.toString()) }
            option.targetSectionLocationID?.let { put("targetSectionLocationID", it.toString()) }
        }
    }

    private fun decode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    /**
     * The path of the live session a tune started, for the universal transcoder: from the
     * session's uuid, or the grabbed item's own `/livetv/sessions/…` key. Null when the tune
     * answered without one (no free tuner, say).
     */
    fun tunedSessionPath(response: PlexLiveTvContainer): String? {
        val item = response.subscriptions.asSequence()
            .flatMap { it.grabs.asSequence() }
            .mapNotNull { it.item }
            .firstOrNull() ?: return null
        item.media.firstNotNullOfOrNull { it.uuid?.takeIf(String::isNotBlank) }?.let { return "$SESSIONS$it" }
        val key = item.key?.takeIf { it.startsWith(SESSIONS) }
            ?: item.media.flatMap { it.parts }.firstNotNullOfOrNull { part -> part.key?.takeIf { it.startsWith(SESSIONS) } }
            ?: return null
        // A part key points at a file in the session (`…/<uuid>/index.m3u8`); the transcoder wants the session.
        val uuid = key.removePrefix(SESSIONS).substringBefore('/').takeIf { it.isNotBlank() } ?: return null
        return "$SESSIONS$uuid"
    }

    private const val SESSIONS = "/livetv/sessions/"
    private const val GUID_PREFIX = "plex://"
    private const val TYPE_MOVIE = 1
    private const val TYPE_SHOW = 2
    private const val TYPE_EPISODE = 4
    private val COMPLETE = setOf("complete", "completed")
    private val PENDING = setOf("scheduled", "inprogress", "paused", "postprocessing")
}
