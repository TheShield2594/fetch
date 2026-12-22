package com.fetch.tv.data.mediaserver.plex

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Live TV and DVR (#683). Read leniently: these routes aren't in Plex's public API reference, so
// the shapes come from what Plex Web and other clients receive, and every field is optional.

@Serializable
internal data class PlexLiveTvResponse(
    @SerialName("MediaContainer") val container: PlexLiveTvContainer = PlexLiveTvContainer()
)

@Serializable
internal data class PlexLiveTvContainer(
    @SerialName("Dvr") val dvrs: List<PlexDvr> = emptyList(),
    @SerialName("Channel") val channels: List<PlexEpgChannel> = emptyList(),
    @SerialName("Metadata") val metadata: List<PlexGuideItem> = emptyList(),
    @SerialName("MediaSubscription") val subscriptions: List<PlexMediaSubscription> = emptyList(),
    @SerialName("SubscriptionTemplate") val templates: List<PlexSubscriptionTemplate> = emptyList()
)

/** The ways a programme can be recorded (#1690): this episode, the whole series and so on. */
@Serializable
internal data class PlexSubscriptionTemplate(
    @SerialName("MediaSubscription") val options: List<PlexSubscriptionOption> = emptyList()
)

/** One of them; [parameters] is the query string, already encoded, that creates it. */
@Serializable
internal data class PlexSubscriptionOption(
    val type: Int? = null,
    val parameters: String? = null,
    val selected: Boolean? = null,
    val targetLibrarySectionID: Long? = null,
    val targetSectionLocationID: Long? = null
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
    val ratingKey: String? = null,
    val guid: String? = null,
    val type: String? = null,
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
    val channelIdentifier: String? = null,
    val channelCallSign: String? = null,
    val channelTitle: String? = null
)

@Serializable
internal data class PlexMediaSubscription(
    val key: String? = null,
    /** The metadata type it records: 1 a film, 2 a whole series, 4 an episode. */
    val type: Int? = null,
    val targetLibrarySectionID: Long? = null,
    @SerialName("MediaGrabOperation") val grabs: List<PlexMediaGrab> = emptyList()
)

/**
 * A recording, or the grab a tune starts. What it grabs is under `Metadata` in JSON, or `Video`
 * on servers that mirror the XML; either is read.
 */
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
    val guid: String? = null,
    val key: String? = null,
    val type: String? = null,
    val title: String? = null,
    val grandparentTitle: String? = null,
    val summary: String? = null,
    val year: Int? = null,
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
