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
data class MetaResponseDto(
    @SerialName("meta") val meta: MetaDto? = null
)

@Serializable
data class MetaDto(
    @SerialName("id") val id: String,
    @SerialName("type") val type: String,
    @SerialName("name") val name: String,
    @SerialName("poster") val poster: String? = null,
    @SerialName("posterShape") val posterShape: String? = null,
    @SerialName("background") val background: String? = null,
    @SerialName("logo") val logo: String? = null,
    @SerialName("landscapePoster") val landscapePoster: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("releaseInfo") val releaseInfo: String? = null,
    @SerialName("released") val released: String? = null,
    @SerialName("status") val status: String? = null,
    @SerialName("imdbRating") val imdbRating: String? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("slug") val slug: String? = null,
    @SerialName("genres") @Serializable(with = SkipNullsListSerializer::class) val genres: List<String>? = null,
    @SerialName("runtime") val runtime: String? = null,
    // Stremio addons are inconsistent here (string vs list). Keep it tolerant.
    @SerialName("director") @Serializable(with = MoshiAnySerializer::class) val director: Any? = null,
    // Addons are inconsistent: may be `writer` (string/list) or `writers`.
    @SerialName("writer") @Serializable(with = MoshiAnySerializer::class) val writer: Any? = null,
    @SerialName("writers") @Serializable(with = MoshiAnySerializer::class) val writers: Any? = null,
    @SerialName("cast") @Serializable(with = MoshiAnySerializer::class) val cast: Any? = null,
    @SerialName("videos") @Serializable(with = SkipNullsListSerializer::class) val videos: List<VideoDto>? = null,
    @SerialName("country") val country: String? = null,
    @SerialName("awards") val awards: String? = null,
    @SerialName("language") val language: String? = null,
    @SerialName("links") @Serializable(with = SkipNullsListSerializer::class) val links: List<MetaLinkDto>? = null,
    @SerialName("trailers") @Serializable(with = SkipNullsListSerializer::class) val trailers: List<MetaTrailerDto>? = null,
    @SerialName("behaviorHints") val behaviorHints: MetaBehaviorHintsDto? = null,
    @SerialName("trailerStreams") @Serializable(with = SkipNullsListSerializer::class) val trailerStreams: List<TrailerStreamDto>? = null,
    @SerialName("app_extras") val appExtras: AppExtrasDto? = null,
    @SerialName("_rawPosterUrl") val rawPosterUrl: String? = null,
    @SerialName("_hasPoster") val hasPoster: Boolean? = null,
    @SerialName("_hasBackground") val hasBackground: Boolean? = null,
    @SerialName("_hasLandscapePoster") val hasLandscapePoster: Boolean? = null,
    @SerialName("_hasLogo") val hasLogo: Boolean? = null,
    @SerialName("_hasLinks") val hasLinks: Boolean? = null,
    @SerialName("_hasVideos") val hasVideos: Boolean? = null
)

@Serializable
data class TrailerStreamDto(
    @SerialName("ytId") val ytId: String? = null
)

@Serializable
data class AppExtrasDto(
    @SerialName("cast") @Serializable(with = SkipNullsListSerializer::class) val cast: List<AppExtrasCastMemberDto>? = null,
    @SerialName("directors") @Serializable(with = SkipNullsListSerializer::class) val directors: List<AppExtrasCastMemberDto>? = null,
    @SerialName("writers") @Serializable(with = SkipNullsListSerializer::class) val writers: List<AppExtrasCastMemberDto>? = null,
    @SerialName("releaseDates") val releaseDates: MetaReleaseDatesEnvelopeDto? = null,
    @SerialName("certificationLocal") val certificationLocal: String? = null,
    @SerialName("certification") val certification: String? = null
)

@Serializable
data class AppExtrasCastMemberDto(
    // Nullable so one nameless entry can't fail the whole meta response; mapPeople drops it.
    @SerialName("name") val name: String? = null,
    @SerialName("character") val character: String? = null,
    @SerialName("photo") val photo: String? = null,
    @SerialName("tmdbId") val tmdbId: Int? = null
)

@Serializable
data class VideoDto(
    @SerialName("id") val id: String,
    @SerialName("name") val name: String? = null,
    @SerialName("title") val title: String? = null,
    @SerialName("released") val released: String? = null,
    @SerialName("thumbnail") val thumbnail: String? = null,
    @SerialName("streams") @Serializable(with = SkipNullsListSerializer::class) val streams: List<StreamDto>? = null,
    @SerialName("season") val season: Int? = null,
    @SerialName("episode") val episode: Int? = null,
    @SerialName("number") val number: Int? = null,
    @SerialName("overview") val overview: String? = null,
    @SerialName("description") val description: String? = null,
    @SerialName("runtime") val runtime: String? = null,
    @SerialName("rating") val rating: String? = null,
    @SerialName("available") val available: Boolean? = null
)

@Serializable
data class MetaLinkDto(
    // Nullable so one malformed link can't fail the whole meta/catalog response;
    // MetaLinkDto.toDomain() drops links without a name or url.
    @SerialName("name") val name: String? = null,
    @SerialName("category") val category: String? = null,
    @SerialName("url") val url: String? = null
)

@Serializable
data class MetaTrailerDto(
    @SerialName("source") val source: String? = null,
    @SerialName("type") val type: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("ytId") val ytId: String? = null,
    @SerialName("lang") val lang: String? = null
)

@Serializable
data class MetaBehaviorHintsDto(
    @SerialName("defaultVideoId") val defaultVideoId: String? = null,
    @SerialName("hasScheduledVideos") val hasScheduledVideos: Boolean? = null
)

@Serializable
data class MetaReleaseDatesEnvelopeDto(
    @SerialName("results") @Serializable(with = SkipNullsListSerializer::class) val results: List<MetaReleaseDateCountryDto>? = null
)

@Serializable
data class MetaReleaseDateCountryDto(
    @SerialName("iso_3166_1") val iso31661: String,
    @SerialName("release_dates") @Serializable(with = SkipNullsListSerializer::class) val releaseDates: List<MetaReleaseDateDto>? = null
)

@Serializable
data class MetaReleaseDateDto(
    @SerialName("certification") val certification: String? = null,
    @SerialName("descriptors") @Serializable(with = SkipNullsListSerializer::class) val descriptors: List<String>? = null,
    @SerialName("iso_639_1") val iso6391: String? = null,
    @SerialName("note") val note: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("type") val type: Int? = null
)
