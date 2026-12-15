@file:UseSerializers(
    MoshiStringSerializer::class,
    MoshiIntSerializer::class,
    MoshiLongSerializer::class,
    MoshiDoubleSerializer::class,
    MoshiBooleanSerializer::class
)

package com.fetch.tv.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
data class StreamResponseDto(
    @SerialName("streams") @Serializable(with = SkipNullsListSerializer::class) val streams: List<StreamDto>? = null
)

@Serializable
data class StreamDto(
    @SerialName("name") val name: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("url") val url: String? = null,
    @SerialName("ytId") val ytId: String? = null,
    @SerialName("infoHash") val infoHash: String? = null,
    @SerialName("fileIdx") val fileIdx: Int? = null,
    @SerialName("externalUrl") val externalUrl: String? = null,
    @SerialName("behaviorHints") val behaviorHints: BehaviorHintsDto? = null,
    @SerialName("sources") @Serializable(with = SkipNullsListSerializer::class) val sources: List<String>? = null,
    @SerialName("subtitles") @Serializable(with = SkipNullsListSerializer::class) val subtitles: List<SubtitleDto>? = null,
    @SerialName("clientResolve") val clientResolve: StreamClientResolveDto? = null
)

@Serializable
data class StreamClientResolveDto(
    @SerialName("type") val type: String? = null,
    @SerialName("infoHash") val infoHash: String? = null,
    @SerialName("fileIdx") val fileIdx: Int? = null,
    @SerialName("torrentName") val torrentName: String? = null,
    @SerialName("filename") val filename: String? = null,
    /** Set by debrid-resolving addons when the file is already in the debrid service's cache. */
    @SerialName("isCached") val isCached: Boolean? = null,
    @SerialName("stream") val stream: StreamClientResolveStreamDto? = null
)

@Serializable
data class StreamClientResolveStreamDto(
    @SerialName("raw") val raw: StreamClientResolveRawDto? = null
)

@Serializable
data class StreamClientResolveRawDto(
    @SerialName("torrentName") val torrentName: String? = null,
    @SerialName("filename") val filename: String? = null,
    @SerialName("parsed") val parsed: StreamClientResolveParsedDto? = null
)

@Serializable
data class StreamClientResolveParsedDto(
    @SerialName("raw_title") val rawTitle: String? = null,
    @SerialName("parsed_title") val parsedTitle: String? = null,
    @SerialName("resolution") val resolution: String? = null,
    @SerialName("quality") val quality: String? = null,
    @SerialName("hdr") @Serializable(with = SkipNullsListSerializer::class) val hdr: List<String>? = null,
    @SerialName("codec") val codec: String? = null,
    @SerialName("audio") @Serializable(with = SkipNullsListSerializer::class) val audio: List<String>? = null,
    @SerialName("channels") @Serializable(with = SkipNullsListSerializer::class) val channels: List<String>? = null,
    @SerialName("languages") @Serializable(with = SkipNullsListSerializer::class) val languages: List<String>? = null,
    @SerialName("group") val group: String? = null,
    @SerialName("edition") val edition: String? = null
)

@Serializable
data class BehaviorHintsDto(
    @SerialName("notWebReady") val notWebReady: Boolean? = null,
    @SerialName("bingeGroup") val bingeGroup: String? = null,
    @SerialName("countryWhitelist") @Serializable(with = SkipNullsListSerializer::class) val countryWhitelist: List<String>? = null,
    @SerialName("proxyHeaders") val proxyHeaders: ProxyHeadersDto? = null,
    @SerialName("videoHash") val videoHash: String? = null,
    @SerialName("videoSize") val videoSize: Long? = null,
    @SerialName("filename") val filename: String? = null,
    @SerialName("audioDelayMs") val audioDelayMs: Double? = null
)

@Serializable
data class ProxyHeadersDto(
    @SerialName("request") @Serializable(with = SkipNullValuesMapSerializer::class) val request: Map<String, String>? = null,
    @SerialName("response") @Serializable(with = SkipNullValuesMapSerializer::class) val response: Map<String, String>? = null
)

@Serializable
data class SubtitleDto(
    @SerialName("id") val id: String? = null,
    // Nullable on purpose: many addons leave `lang` (and sometimes `url`) out, and a
    // required field here would make Moshi reject the addon's whole stream or meta
    // response over one bad subtitle entry. The mapper drops or defaults them.
    @SerialName("url") val url: String? = null,
    @SerialName("lang") val lang: String? = null,
    @SerialName("headers") @Serializable(with = SkipNullValuesMapSerializer::class) val headers: Map<String, String>? = null,
    // Not part of the Stremio protocol, but sent by several subtitle addons (#774).
    @SerialName("label") val label: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("release") val release: String? = null,
    @SerialName("releaseName") val releaseName: String? = null,
    @SerialName("hearing_impaired") val hearingImpaired: Boolean? = null,
    @SerialName("hi") val hi: Boolean? = null
)

