// A verbatim copy of the Moshi DTO before plan 026 (2d) moved the addon DTOs to kotlinx.serialization;
// AddonDtoParityTest holds the new ones to it. Delete with that test.
package com.fetch.tv.data.remote.dto.legacy

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class SubtitleResponseDto(
    @Json(name = "subtitles") val subtitles: List<SubtitleItemDto>? = null
)

@JsonClass(generateAdapter = true)
data class SubtitleItemDto(
    @Json(name = "id") val id: String? = null,
    @Json(name = "url") val url: String? = null,
    @Json(name = "lang") val lang: String? = null,
    @Json(name = "language") val language: String? = null,
    @Json(name = "headers") val headers: Map<String, String>? = null,
    // Not part of the Stremio protocol, but sent by several subtitle addons (#774).
    @Json(name = "label") val label: String? = null,
    @Json(name = "title") val title: String? = null,
    @Json(name = "release") val release: String? = null,
    @Json(name = "releaseName") val releaseName: String? = null,
    @Json(name = "hearing_impaired") val hearingImpaired: Boolean? = null,
    @Json(name = "hi") val hi: Boolean? = null
)

