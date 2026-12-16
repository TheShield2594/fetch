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
import kotlinx.serialization.json.JsonObject

@Serializable
data class TraktLastActivitiesResponseDto(
    @SerialName("all") val all: String? = null,
    @SerialName("movies") val movies: TraktLastActivitiesMediaDto? = null,
    @SerialName("episodes") val episodes: TraktLastActivitiesMediaDto? = null
)

@Serializable
data class TraktLastActivitiesMediaDto(
    @SerialName("watched_at") val watchedAt: String? = null,
    @SerialName("paused_at") val pausedAt: String? = null
)

@Serializable
data class TraktPlaybackItemDto(
    @SerialName("id") val id: Long? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("progress") val progress: Float? = null,
    @SerialName("paused_at") val pausedAt: String? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("episode") val episode: TraktEpisodeDto? = null
)

@Serializable
data class TraktWatchedMovieItemDto(
    @SerialName("plays") val plays: Int? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null,
    @SerialName("last_updated_at") val lastUpdatedAt: String? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null
)

@Serializable
data class TraktWatchedShowItemDto(
    @SerialName("plays") val plays: Int? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null,
    @SerialName("last_updated_at") val lastUpdatedAt: String? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktWatchedShowSeasonDto>? = null
)

@Serializable
data class TraktWatchedShowSeasonDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktWatchedShowEpisodeDto>? = null
)

@Serializable
data class TraktWatchedShowEpisodeDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("plays") val plays: Int? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null
)

@Serializable
data class TraktUserEpisodeHistoryItemDto(
    @SerialName("id") val id: Long? = null,
    @SerialName("watched_at") val watchedAt: String? = null,
    @SerialName("action") val action: String? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("episode") val episode: TraktEpisodeDto? = null
)

@Serializable
data class TraktShowProgressResponseDto(
    @SerialName("aired") val aired: Int? = null,
    @SerialName("completed") val completed: Int? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktShowSeasonProgressDto>? = null
)

@Serializable
data class TraktShowSeasonProgressDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktShowEpisodeProgressDto>? = null
)

@Serializable
data class TraktShowEpisodeProgressDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("completed") val completed: Boolean? = null,
    @SerialName("last_watched_at") val lastWatchedAt: String? = null
)

@Serializable
data class TraktHistoryRemoveRequestDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktMovieDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktHistoryShowRemoveDto>? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktEpisodeDto>? = null
)

@Serializable
data class TraktHistoryShowRemoveDto(
    @SerialName("ids") val ids: TraktIdsDto,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktHistorySeasonRemoveDto>? = null
)

@Serializable
data class TraktHistorySeasonRemoveDto(
    @SerialName("number") val number: Int,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktHistoryEpisodeRemoveDto>? = null
)

@Serializable
data class TraktHistoryEpisodeRemoveDto(
    @SerialName("number") val number: Int
)

@Serializable
data class TraktHistoryRemoveResponseDto(
    @SerialName("deleted") val deleted: TraktHistoryRemoveCountDto? = null,
    @SerialName("not_found") val notFound: TraktHistoryRemoveNotFoundDto? = null
)

@Serializable
data class TraktHistoryRemoveCountDto(
    @SerialName("movies") val movies: Int? = null,
    @SerialName("episodes") val episodes: Int? = null,
    @SerialName("shows") val shows: Int? = null,
    @SerialName("seasons") val seasons: Int? = null
)

@Serializable
data class TraktHistoryRemoveNotFoundDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktMovieDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktShowDto>? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<JsonObject>? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktEpisodeDto>? = null,
    @SerialName("ids") @Serializable(with = SkipNullsListSerializer::class) val ids: List<Long>? = null
)

@Serializable
data class TraktHistoryAddRequestDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktHistoryMovieAddDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktHistoryShowAddDto>? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktHistorySeasonAddDto>? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktHistoryEpisodeAddDto>? = null
)

@Serializable
data class TraktHistoryMovieAddDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("watched_at") val watchedAt: String? = null
)

@Serializable
data class TraktHistoryShowAddDto(
    @SerialName("title") val title: String? = null,
    @SerialName("year") val year: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktHistorySeasonAddDto>? = null,
    @SerialName("watched_at") val watchedAt: String? = null
)

@Serializable
data class TraktHistorySeasonAddDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktHistoryEpisodeAddDto>? = null,
    @SerialName("watched_at") val watchedAt: String? = null
)

@Serializable
data class TraktHistoryEpisodeAddDto(
    @SerialName("number") val number: Int? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null,
    @SerialName("watched_at") val watchedAt: String? = null
)

@Serializable
data class TraktHistoryAddResponseDto(
    @SerialName("added") val added: TraktHistoryRemoveCountDto? = null,
    @SerialName("not_found") val notFound: TraktHistoryAddNotFoundDto? = null
)

@Serializable
data class TraktHistoryAddNotFoundDto(
    @SerialName("movies") @Serializable(with = SkipNullsListSerializer::class) val movies: List<TraktMovieDto>? = null,
    @SerialName("shows") @Serializable(with = SkipNullsListSerializer::class) val shows: List<TraktShowDto>? = null,
    @SerialName("seasons") @Serializable(with = SkipNullsListSerializer::class) val seasons: List<TraktHistorySeasonAddDto>? = null,
    @SerialName("episodes") @Serializable(with = SkipNullsListSerializer::class) val episodes: List<TraktEpisodeDto>? = null
)

@Serializable
data class TraktHiddenItemDto(
    @SerialName("hidden_at") val hiddenAt: String? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("movie") val movie: TraktMovieDto? = null
)
