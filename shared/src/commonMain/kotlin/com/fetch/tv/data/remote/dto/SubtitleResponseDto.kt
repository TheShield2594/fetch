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
data class SubtitleResponseDto(
    @SerialName("subtitles") @Serializable(with = SkipNullsListSerializer::class) val subtitles: List<SubtitleItemDto>? = null
)

@Serializable
data class SubtitleItemDto(
    @SerialName("id") val id: String? = null,
    @SerialName("url") val url: String? = null,
    @SerialName("lang") val lang: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("headers") @Serializable(with = SkipNullValuesMapSerializer::class) val headers: Map<String, String>? = null,
    // Not part of the Stremio protocol, but sent by several subtitle addons (#774).
    @SerialName("label") val label: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("release") val release: String? = null,
    @SerialName("releaseName") val releaseName: String? = null,
    @SerialName("hearing_impaired") val hearingImpaired: Boolean? = null,
    @SerialName("hi") val hi: Boolean? = null
)

