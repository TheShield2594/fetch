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
data class TraktDeviceCodeRequestDto(
    @SerialName("client_id") val clientId: String
)

@Serializable
data class TraktDeviceCodeResponseDto(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_url") val verificationUrl: String,
    @SerialName("expires_in") val expiresIn: Int,
    @SerialName("interval") val interval: Int
)

@Serializable
data class TraktDeviceTokenRequestDto(
    @SerialName("code") val code: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null
)

@Serializable
data class TraktRefreshTokenRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null,
    @SerialName("redirect_uri") val redirectUri: String,
    @SerialName("grant_type") val grantType: String = "refresh_token"
)

@Serializable
data class TraktRevokeRequestDto(
    @SerialName("token") val token: String,
    @SerialName("client_id") val clientId: String,
    @SerialName("client_secret") val clientSecret: String? = null
)

@Serializable
data class TraktTokenResponseDto(
    @SerialName("access_token") val accessToken: String,
    // Every answer Trakt sends names it; defaulted so a reply without it still signs in (#1446).
    @SerialName("token_type") val tokenType: String = "bearer",
    @SerialName("expires_in") val expiresIn: Int,
    @SerialName("refresh_token") val refreshToken: String,
    @SerialName("scope") val scope: String? = null,
    @SerialName("created_at") val createdAt: Long
)

@Serializable
data class TraktUserSettingsResponseDto(
    @SerialName("user") val user: TraktUserDto? = null
)

@Serializable
data class TraktUserStatsResponseDto(
    @SerialName("movies") val movies: TraktUserStatsCategoryDto? = null,
    @SerialName("shows") val shows: TraktUserStatsCategoryDto? = null,
    @SerialName("episodes") val episodes: TraktUserStatsCategoryDto? = null
)

@Serializable
data class TraktUserStatsCategoryDto(
    @SerialName("watched") val watched: Int? = null,
    @SerialName("minutes") val minutes: Int? = null
)

@Serializable
data class TraktUserDto(
    @SerialName("username") val username: String? = null,
    /** The display name, which the desktop app falls back to without a username. */
    @SerialName("name") val name: String? = null,
    @SerialName("ids") val ids: TraktIdsDto? = null
)
