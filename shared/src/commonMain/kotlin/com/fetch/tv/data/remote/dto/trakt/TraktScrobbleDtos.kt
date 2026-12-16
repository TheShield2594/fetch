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
data class TraktScrobbleRequestDto(
    @SerialName("movie") val movie: TraktMovieDto? = null,
    @SerialName("show") val show: TraktShowDto? = null,
    @SerialName("episode") val episode: TraktEpisodeDto? = null,
    @SerialName("progress") val progress: Float,
    @SerialName("app_version") val appVersion: String? = null
)

@Serializable
data class TraktScrobbleResponseDto(
    @SerialName("action") val action: String? = null
)

