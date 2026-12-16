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

/** Body of `sync/ratings` and `sync/ratings/remove` (#652). A removal leaves out [TraktRatingItemDto.rating]. */
@Serializable
data class TraktRatingsRequestDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktRatingItemDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktRatingItemDto>? = null
)

@Serializable
data class TraktRatingItemDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto,
    /** 1 to 10; null in a removal. */
    @SerialName("rating") val rating: Int? = null,
    @SerialName("rated_at") val ratedAt: String? = null
)

/** One row of `sync/ratings/{type}`: the user's rating of a movie or show. */
@Serializable
data class TraktRatedItemDto(
    @SerialName("rated_at") val ratedAt: String? = null,
    @SerialName("rating") val rating: Int? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null,
    @SerialName("show") val show: TraktShowDto? = null
)
