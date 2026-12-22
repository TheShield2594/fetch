package com.fetch.tv.data.mediaserver.client

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * A Plex Live TV channel as a server item id: `livetv:<dvr key>:<channel identifier>`, as on the
 * Android TV. Plex channels aren't library items, and tuning one needs both its DVR and its guide
 * identifier, so the id carries them. Library rating keys are plain numbers, so the two never collide.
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

/** Turning Plex's DVR, lineup, grid and tune answers into the guide's terms, as the Android TV does. Pure, for tests. */
internal object PlexLiveTv {
    /**
     * [lineup]'s channels that [dvr] has turned on, in lineup order. A DVR with no channel
     * mappings (an older server, or one that leaves them out) keeps them all.
     */
    fun channels(dvr: PlexDvr, lineup: List<PlexEpgChannel>, image: (String?) -> String?): List<ServerLiveChannel> {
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
                image = picture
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
     * The path of the live session a tune started, for the universal transcoder: from the
     * session's uuid, or the grabbed item's own `/livetv/sessions/…` key. Null when the tune
     * answered without one (no free tuner, say).
     */
    fun tunedSessionPath(response: PlexLiveTvContainer): String? {
        val item = response.subscriptions.asSequence()
            .flatMap { it.grabs.asSequence() }
            .mapNotNull { it.item }
            .firstOrNull() ?: return null
        item.media.firstNotNullOfOrNull { it.uuid?.takeIf(String::isNotBlank) }?.let { return SESSIONS + it }
        val key = item.key?.takeIf { it.startsWith(SESSIONS) }
            ?: item.media.flatMap { it.parts }.firstNotNullOfOrNull { part -> part.key?.takeIf { it.startsWith(SESSIONS) } }
            ?: return null
        // A part key points at a file in the session (`…/<uuid>/index.m3u8`); the transcoder wants the session.
        val uuid = key.removePrefix(SESSIONS).substringBefore('/').takeIf { it.isNotBlank() } ?: return null
        return SESSIONS + uuid
    }

    private const val SESSIONS = "/livetv/sessions/"
    private val COMPLETE = setOf("complete", "completed")
}

// Live TV and DVR. Read leniently: these routes aren't in Plex's public API reference, so the
// shapes come from what Plex Web and other clients receive, and every field is optional.

@Serializable
internal data class PlexLiveTvResponse(
    @SerialName("MediaContainer") val container: PlexLiveTvContainer = PlexLiveTvContainer()
)

@Serializable
internal data class PlexLiveTvContainer(
    @SerialName("Dvr") val dvrs: List<PlexDvr> = emptyList(),
    @SerialName("Channel") val channels: List<PlexEpgChannel> = emptyList(),
    @SerialName("Metadata") val metadata: List<PlexGuideItem> = emptyList(),
    @SerialName("MediaSubscription") val subscriptions: List<PlexMediaSubscription> = emptyList()
)

/** A DVR: its tuners ([devices], with their channel mappings) and the guide it reads ([epgIdentifier]). */
@Serializable
internal data class PlexDvr(
    val key: String? = null,
    val uuid: String? = null,
    val lineup: String? = null,
    val epgIdentifier: String? = null,
    @SerialName("Device") val devices: List<PlexDvrDevice> = emptyList()
)

@Serializable
internal data class PlexDvrDevice(
    @SerialName("ChannelMapping") val channelMappings: List<PlexChannelMapping> = emptyList()
)

/** Which guide channel ([lineupIdentifier]) a tuner channel is, and whether it is turned on. */
@Serializable
internal data class PlexChannelMapping(
    val channelKey: String? = null,
    val deviceIdentifier: String? = null,
    val lineupIdentifier: String? = null,
    val enabled: String? = null
) {
    // Plex writes it as "1"/"0"; a missing value means on.
    val isEnabled: Boolean
        get() = enabled == null || enabled == "1" || enabled.equals("true", ignoreCase = true)
}

/** A channel in a DVR's guide lineup. [identifier] is what the grid and the tune request name it by. */
@Serializable
internal data class PlexEpgChannel(
    val identifier: String? = null,
    val key: String? = null,
    val title: String? = null,
    val callSign: String? = null,
    val vcn: String? = null,
    val channelVcn: String? = null,
    val thumb: String? = null
)

/** A programme in the guide grid: an episode or movie whose [media] are its airings. */
@Serializable
internal data class PlexGuideItem(
    val title: String? = null,
    val grandparentTitle: String? = null,
    val summary: String? = null,
    val art: String? = null,
    val thumb: String? = null,
    val grandparentArt: String? = null,
    val grandparentThumb: String? = null,
    /** The guide's genres ("Sports", "Football"), which Live Now finds games by (#1675). */
    @SerialName("Genre") val genres: List<PlexGuideTag> = emptyList(),
    @SerialName("Media") val media: List<PlexAiring> = emptyList()
)

@Serializable
internal data class PlexGuideTag(val tag: String? = null)

/** One airing: on [channelIdentifier], from [beginsAt] to [endsAt] in epoch seconds. */
@Serializable
internal data class PlexAiring(
    val beginsAt: Long? = null,
    val endsAt: Long? = null,
    val channelIdentifier: String? = null
)

@Serializable
internal data class PlexMediaSubscription(
    @SerialName("MediaGrabOperation") val grabs: List<PlexMediaGrab> = emptyList()
)

/** A recording, or the grab a tune starts. What it grabs is under `Metadata` in JSON, or `Video` on servers that mirror the XML. */
@Serializable
internal data class PlexMediaGrab(
    val status: String? = null,
    @SerialName("Metadata") val metadata: PlexGrabItem? = null,
    @SerialName("Video") val video: PlexGrabItem? = null
) {
    val item: PlexGrabItem? get() = metadata ?: video
}

@Serializable
internal data class PlexGrabItem(
    val ratingKey: String? = null,
    val key: String? = null,
    val title: String? = null,
    val grandparentTitle: String? = null,
    val summary: String? = null,
    val thumb: String? = null,
    val art: String? = null,
    val grandparentThumb: String? = null,
    val addedAt: Long? = null,
    @SerialName("Media") val media: List<PlexGrabMedia> = emptyList()
)

@Serializable
internal data class PlexGrabMedia(
    val uuid: String? = null,
    @SerialName("Part") val parts: List<PlexGrabPart> = emptyList()
)

@Serializable
internal data class PlexGrabPart(val key: String? = null)
