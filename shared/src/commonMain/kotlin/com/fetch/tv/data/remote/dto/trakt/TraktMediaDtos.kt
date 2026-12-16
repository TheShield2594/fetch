@file:UseSerializers(
    MoshiStringSerializer::class,
    MoshiIntSerializer::class,
    MoshiLongSerializer::class,
    MoshiDoubleSerializer::class,
    MoshiFloatSerializer::class,
    MoshiBooleanSerializer::class
)

package com.fetch.tv.data.remote.dto.trakt

import com.fetch.tv.data.remote.dto.MoshiBooleanSerializer
import com.fetch.tv.data.remote.dto.MoshiDoubleSerializer
import com.fetch.tv.data.remote.dto.MoshiFloatSerializer
import com.fetch.tv.data.remote.dto.MoshiIntSerializer
import com.fetch.tv.data.remote.dto.MoshiLongSerializer
import com.fetch.tv.data.remote.dto.MoshiStringSerializer
import com.fetch.tv.data.remote.dto.SkipNullsListSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
data class TraktIdsDto(
    @SerialName("trakt") val trakt: Int? = null,
    @SerialName("slug") val slug: String? = null,
    @SerialName("imdb") val imdb: String? = null,
    @SerialName("tmdb") val tmdb: Int? = null,
    @SerialName("tvdb") val tvdb: Int? = null
)

@Serializable
data class TraktMovieDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("tagline") val tagline: String? = null,
    @SerialName("overview") val overview: String? = null,
    @SerialName("released") val released: String? = null,
    @SerialName("runtime") val runtime: Int? = null,
    @SerialName("country") val country: String? = null,
    @SerialName("status") val status: String? = null,
    @SerialName("rating") val rating: Double? = null,
    @SerialName("genres") @Serializable(with = SkipNullsListSerializer::class) val genres: List<String>? = null,
    @SerialName("certification") val certification: String? = null,
    @SerialName("languages") @Serializable(with = SkipNullsListSerializer::class) val languages: List<String>? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("images") val images: TraktImagesDto? = null
)

@Serializable
data class TraktShowDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("tagline") val tagline: String? = null,
    @SerialName("overview") val overview: String? = null,
    @SerialName("first_aired") val firstAired: String? = null,
    @SerialName("runtime") val runtime: Int? = null,
    @SerialName("network") val network: String? = null,
    @SerialName("country") val country: String? = null,
    @SerialName("status") val status: String? = null,
    @SerialName("rating") val rating: Double? = null,
    @SerialName("genres") @Serializable(with = SkipNullsListSerializer::class) val genres: List<String>? = null,
    @SerialName("certification") val certification: String? = null,
    @SerialName("languages") @Serializable(with = SkipNullsListSerializer::class) val languages: List<String>? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("images") val images: TraktImagesDto? = null
)

@Serializable
data class TraktImagesDto(
    @SerialName("fanart") @Serializable(with = SkipNullsListSerializer::class) val fanart: List<String>? = null,
    @SerialName("poster") @Serializable(with = SkipNullsListSerializer::class) val poster: List<String>? = null,
    @SerialName("logo") @Serializable(with = SkipNullsListSerializer::class) val logo: List<String>? = null,
    @SerialName("clearart") @Serializable(with = SkipNullsListSerializer::class) val clearart: List<String>? = null,
    @SerialName("banner") @Serializable(with = SkipNullsListSerializer::class) val banner: List<String>? = null,
    @SerialName("thumb") @Serializable(with = SkipNullsListSerializer::class) val thumb: List<String>? = null
)

@Serializable
data class TraktSeasonDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktEpisodeDto>? = null
)

@Serializable
data class TraktEpisodeDto(
    @SerialName("title") val title: String? = null,
    @SerialName("season") val season: Int? = null,
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

/** One episode on the profile's Trakt calendar: the instant it airs, the episode and its show. */
@Serializable
data class TraktCalendarShowDto(
    @SerialName("first_aired") val firstAired: String? = null,
    @SerialName("episode") val episode: TraktEpisodeDto? = null,
    @SerialName("show") val show: TraktShowDto? = null
)
