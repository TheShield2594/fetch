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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

@Serializable
data class TraktCommentDto(
    @SerialName("id") val id: Long,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("comment") val comment: String? = null,
    @SerialName("spoiler") val spoiler: Boolean? = null,
    @SerialName("review") val review: Boolean? = null,
    @SerialName("likes") val likes: Int? = null,
    @SerialName("user_stats") val userStats: TraktCommentUserStatsDto? = null,
    @SerialName("user") val user: TraktCommentUserDto? = null
)

@Serializable
data class TraktCommentUserStatsDto(
    @SerialName("rating") val rating: Int? = null,
    @SerialName("play_count") val playCount: Int? = null,
    @SerialName("completed_count") val completedCount: Int? = null
)

@Serializable
data class TraktCommentUserDto(
    @SerialName("username") val username: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("private") val isPrivate: Boolean? = null,
    @SerialName("vip") val vip: Boolean? = null,
    @SerialName("vip_ep") val vipEp: Boolean? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)

@Serializable
data class TraktSearchResultDto(
    @SerialName("type") val type: String? = null,
    @SerialName("score") val score: Double? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("list") val list: TraktListSummaryDto? = null
)
