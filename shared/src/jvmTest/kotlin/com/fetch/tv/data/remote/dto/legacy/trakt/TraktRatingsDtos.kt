package com.fetch.tv.data.remote.dto.legacy.trakt

// The Moshi DTOs as they were before plan 026 moved them to kotlinx.serialization, kept
// verbatim for TraktDtoParityTest. Never used outside tests.

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/** Body of `sync/ratings` and `sync/ratings/remove` (#652). A removal leaves out [TraktRatingItemDto.rating]. */
@JsonClass(generateAdapter = true)
data class TraktRatingsRequestDto(
    @Json(name = "movies") val movies: List<TraktRatingItemDto>? = null,
    @Json(name = "shows") val shows: List<TraktRatingItemDto>? = null
)

@JsonClass(generateAdapter = true)
data class TraktRatingItemDto(
    @Json(name = "title") val title: String? = null,
    @Json(name = "year") val year: Int? = null,
    @Json(name = "ids") val ids: TraktIdsDto,
    /** 1 to 10; null in a removal. */
    @Json(name = "rating") val rating: Int? = null,
    @Json(name = "rated_at") val ratedAt: String? = null
)

/** One row of `sync/ratings/{type}`: the user's rating of a movie or show. */
@JsonClass(generateAdapter = true)
data class TraktRatedItemDto(
    @Json(name = "rated_at") val ratedAt: String? = null,
    @Json(name = "rating") val rating: Int? = null,
    @Json(name = "type") val type: String? = null,
    @Json(name = "movie") val movie: TraktMovieDto? = null,
    @Json(name = "show") val show: TraktShowDto? = null
)
