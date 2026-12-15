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
data class AddonManifestDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("version") val version: String,
    @SerialName("description") val description: String? = null,
    @SerialName("logo") val logo: String? = null,
    @SerialName("background") val background: String? = null,
    @SerialName("catalogs") @Serializable(with = SkipNullsListSerializer::class) val catalogs: List<CatalogDescriptorDto> = emptyList(),
    @SerialName("resources") @Serializable(with = SkipNullsListSerializer::class) val resources: List<@Serializable(with = MoshiAnySerializer::class) Any> = emptyList(),
    @SerialName("types") @Serializable(with = SkipNullsListSerializer::class) val types: List<String> = emptyList(),
    @SerialName("idPrefixes") @Serializable(with = SkipNullsListSerializer::class) val idPrefixes: List<String> = emptyList(),
    @SerialName("behaviorHints") val behaviorHints: AddonBehaviorHintsDto? = null,
    @SerialName("stremioAddonsConfig") val stremioAddonsConfig: StremioAddonsConfigDto? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("configVersion") val configVersion: Long? = null,
    @SerialName("_timestamp") val timestamp: Long? = null
)

@Serializable
data class CatalogDescriptorDto(
    @SerialName("type") val type: String,
    @SerialName("id") val id: String,
    @SerialName("name") val name: String,
    @SerialName("extra") @Serializable(with = SkipNullsListSerializer::class) val extra: List<@Serializable(with = MoshiAnySerializer::class) Any>? = null,
    @SerialName("pageSize") val pageSize: Int? = null,
    @SerialName("showInHome") val showInHome: Boolean? = null,
    @SerialName("extraSupported") @Serializable(with = SkipNullsListSerializer::class) val extraSupported: List<String>? = null,
    @SerialName("extraRequired") @Serializable(with = SkipNullsListSerializer::class) val extraRequired: List<String>? = null
)

@Serializable
data class AddonBehaviorHintsDto(
    @SerialName("configurable") val configurable: Boolean? = null,
    @SerialName("configurationRequired") val configurationRequired: Boolean? = null,
    @SerialName("newEpisodeNotifications") val newEpisodeNotifications: Boolean? = null
)

@Serializable
data class StremioAddonsConfigDto(
    @SerialName("issuer") val issuer: String? = null,
    @SerialName("signature") val signature: String? = null
)
