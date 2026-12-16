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
data class TraktListIdsDto(
    @SerialName("trakt") val trakt: Long? = null,
    @SerialName("slug") val slug: String? = null
)

@Serializable
data class TraktListSummaryDto(
    @SerialName("name") val name: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("privacy") val privacy: String? = null,
    @SerialName("share_link") val shareLink: String? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("display_numbers") val displayNumbers: Boolean? = null,
    @SerialName("allow_comments") val allowComments: Boolean? = null,
    @SerialName("sort_by") val sortBy: String? = null,
    @SerialName("sort_how") val sortHow: String? = null,
    @SerialName("item_count") val itemCount: Int? = null,
    @SerialName("comment_count") val commentCount: Int? = null,
    @SerialName("likes") val likes: Int? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("ids") val ids: TraktListIdsDto? = null,
    @SerialName("user") val user: TraktUserDto? = null,
    @SerialName("images") val images: TraktListImagesDto? = null
)

@Serializable
data class TraktListImagesDto(
    @SerialName("posters") @Serializable(with = SkipNullsListSerializer::class) val posters: List<String>? = null
)

@Serializable
data class TraktProminentListDto(
    @SerialName("like_count") val likeCount: Int? = null,
    @SerialName("comment_count") val commentCount: Int? = null,
    @SerialName("list") val list: TraktListSummaryDto? = null
)

@Serializable
data class TraktCreateOrUpdateListRequestDto(
    @SerialName("name") val name: String,
    @SerialName("description") val description: String? = null,
    @SerialName("privacy") val privacy: String? = null
)

@Serializable
data class TraktReorderListsRequestDto(
    @SerialName("rank") @Serializable(with = SkipNullsListSerializer::class) val rank: List<Long>
)

@Serializable
data class TraktReorderListsResponseDto(
    @SerialName("updated") val updated: Int? = null,
    @SerialName("skipped_ids") @Serializable(with = SkipNullsListSerializer::class) val skippedIds: List<Long>? = null
)

@Serializable
data class TraktListItemDto(
    @SerialName("rank") val rank: Int? = null,
    @SerialName("id") val id: Long? = null,
    @SerialName("listed_at") val listedAt: String? = null,
    @SerialName("notes") val notes: String? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("season") val season: TraktListSeasonDto? = null,
    @SerialName("episode") val episode: TraktEpisodeDto? = null,
    @SerialName("person") val person: TraktListPersonDto? = null
)

@Serializable
data class TraktListSeasonDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

@Serializable
data class TraktListPersonDto(
    @SerialName("name") val name: String? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

@Serializable
data class TraktListItemsMutationRequestDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktListMovieRequestItemDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktListShowRequestItemDto>? = null
)

@Serializable
data class TraktListMovieRequestItemDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

@Serializable
data class TraktListShowRequestItemDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

@Serializable
data class TraktListItemsMutationResponseDto(
    @SerialName("added") val added: TraktListMutationCountDto? = null,
    @SerialName("existing") val existing: TraktListMutationCountDto? = null,
    @SerialName("deleted") val deleted: TraktListMutationCountDto? = null,
    @SerialName("not_found") val notFound: TraktListMutationNotFoundDto? = null,
    @SerialName("list") val list: TraktListMutationSummaryDto? = null
)

@Serializable
data class TraktListMutationCountDto(
    @SerialName("movies") val movies: Int? = null,
    @SerialName("shows") val shows: Int? = null,
    @SerialName("seasons") val seasons: Int? = null,
    @SerialName("episodes") val episodes: Int? = null,
    @SerialName("people") val people: Int? = null
)

@Serializable
data class TraktListMutationNotFoundDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktMovieDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktShowDto>? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktListSeasonDto>? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktEpisodeDto>? = null,
    @SerialName("people") @Serializable(with = SkipNullsListSerializer::class) val people: List<TraktListPersonDto>? = null
)

@Serializable
data class TraktListMutationSummaryDto(
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("item_count") val itemCount: Int? = null
)
