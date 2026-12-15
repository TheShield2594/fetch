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
data class CatalogResponseDto(
    @SerialName("metas") val metas: List<MetaPreviewDto?> = emptyList()
)

@Serializable
data class MetaPreviewDto(
    @SerialName("id") val id: String? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("poster") val poster: String? = null,
    @SerialName("posterShape") val posterShape: String? = null,
    @SerialName("background") val background: String? = null,
    @SerialName("logo") val logo: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("releaseInfo") val releaseInfo: String? = null,
    @SerialName("imdbRating") val imdbRating: String? = null,
    @SerialName("genres") @Serializable(with = SkipNullsListSerializer::class) val genres: List<String>? = null,
    @SerialName("runtime") val runtime: String? = null,
    @SerialName("status") val status: String? = null,
    @SerialName("released") val released: String? = null,
    @SerialName("country") val country: String? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("slug") val slug: String? = null,
    @SerialName("landscapePoster") val landscapePoster: String? = null,
    @SerialName("_rawPosterUrl") val rawPosterUrl: String? = null,
    @SerialName("director") @Serializable(with = MoshiAnySerializer::class) val director: Any? = null,
    @SerialName("writer") @Serializable(with = MoshiAnySerializer::class) val writer: Any? = null,
    @SerialName("writers") @Serializable(with = MoshiAnySerializer::class) val writers: Any? = null,
    @SerialName("links") @Serializable(with = SkipNullsListSerializer::class) val links: List<MetaLinkDto>? = null,
    @SerialName("trailers") @Serializable(with = SkipNullsListSerializer::class) val trailers: List<MetaTrailerDto>? = null,
    @SerialName("behaviorHints") val behaviorHints: MetaBehaviorHintsDto? = null,
    @SerialName("trailerStreams") @Serializable(with = SkipNullsListSerializer::class) val trailerStreams: List<TrailerStreamDto>? = null
)
