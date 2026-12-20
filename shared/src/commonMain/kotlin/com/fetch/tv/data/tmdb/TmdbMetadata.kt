package com.fetch.tv.data.tmdb

import com.fetch.tv.data.collections.normalizeTmdbLanguage
import com.fetch.tv.data.collections.tmdbImage
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.domain.model.MetaCastMember
import com.fetch.tv.domain.model.MetaCompany
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A title's details from TMDB, as the Android TV's `TmdbEnrichment` carries them. */
data class TmdbTitle(
    val tmdbId: Int,
    val isSeries: Boolean,
    val title: String?,
    val overview: String?,
    val genres: List<String>,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    /** "2008" for a movie, "2008–2013" or "2019–" for a show. */
    val releaseInfo: String?,
    val releaseDate: String?,
    val status: String?,
    val runtimeMinutes: Int?,
    val countries: List<String>,
    val language: String?,
    val cast: List<MetaCastMember>,
    /** Character "Director". */
    val directors: List<MetaCastMember>,
    /** Character "Writer" (a show's creators). */
    val writers: List<MetaCastMember>,
    val companies: List<MetaCompany>,
    val networks: List<MetaCompany>,
    /** The movie collection it belongs to ("The Lord of the Rings Collection"); null when none. */
    val collectionId: Int?,
    val imdbId: String?,
    /** TMDB's average vote, 0–10; null when nobody has voted. */
    val rating: Double? = null
)

/** One episode as TMDB lists it in a season. */
data class TmdbEpisode(
    val season: Int,
    val episode: Int,
    val title: String?,
    val overview: String?,
    val still: String?,
    val airDate: String?,
    val runtimeMinutes: Int?
)

/** A movie collection and its films, in release order; [parts] carry TMDB ids. */
data class TmdbMovieCollection(val id: Int, val name: String, val parts: List<TmdbCollectionPart>)

data class TmdbCollectionPart(val id: Int, val title: String, val poster: String?, val backdrop: String?, val released: String?)

/**
 * TMDB's details for the Apple TV's title pages, Home and Continue Watching (the Android TV's
 * `TmdbMetadataService`): a title's details, credits and artwork in one request, its seasons'
 * episodes, and its movie collection. Kept for the session; used from one thread.
 */
class TmdbMetadata(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    private val tmdbIds = HashMap<String, Int?>()
    private val titles = HashMap<String, TmdbTitle?>()
    private val seasons = HashMap<String, List<TmdbEpisode>>()
    private val collections = HashMap<String, TmdbMovieCollection?>()

    private suspend fun get(path: String, query: String? = null): String? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return tmdbGet(http, baseUrl, key, path, query)
    }

    /** TMDB's id for an IMDb id (`tt…`, or `tt…:1:2`) or a `tmdb:<id>` id; null when unknown. */
    suspend fun tmdbId(id: String, isSeries: Boolean): Int? {
        parseTmdbId(id)?.let { return it }
        val imdb = id.substringBefore(':').takeIf { it.startsWith("tt") } ?: return null
        val key = "$imdb|$isSeries"
        if (key in tmdbIds) return tmdbIds[key]
        val find = get("find/$imdb", "external_source=imdb_id")
            ?.let { TmdbCertifications.json.decodeFromString(FindResponse.serializer(), it) } ?: return null
        // Only a match of the same kind: a movie's id read as a show's would load another title.
        val found = (if (isSeries) find.tvResults else find.movieResults).firstOrNull()?.id
        tmdbIds[key] = found
        return found
    }

    /** Details, credits and artwork in [language], in one request; null when TMDB has no such title. */
    suspend fun title(tmdbId: Int, isSeries: Boolean, language: String): TmdbTitle? {
        val lang = normalizeTmdbLanguage(language)
        val key = "$tmdbId|$isSeries|$lang"
        if (key in titles) return titles[key]
        val appended = if (isSeries) "aggregate_credits,images,external_ids" else "credits,images,external_ids"
        val code = lang.substringBefore('-')
        val query = "language=${TmdbCertifications.encode(lang)}&append_to_response=$appended" +
            "&include_image_language=${TmdbCertifications.encode("$code,en,null")}"
        val title = get("${type(isSeries)}/$tmdbId", query)
            ?.let { TmdbCertifications.json.decodeFromString(DetailsDto.serializer(), it) }
            ?.toTitle(isSeries, lang)
        titles[key] = title
        return title
    }

    /** A season's episodes; empty when TMDB doesn't have it. */
    suspend fun season(tmdbId: Int, season: Int, language: String): List<TmdbEpisode> {
        val lang = normalizeTmdbLanguage(language)
        val key = "$tmdbId|$season|$lang"
        seasons[key]?.let { return it }
        val dto = get("tv/$tmdbId/season/$season", "language=${TmdbCertifications.encode(lang)}")
            ?.let { TmdbCertifications.json.decodeFromString(SeasonDto.serializer(), it) }
        val episodes = dto?.episodes.orEmpty().mapNotNull { e ->
            val number = e.episodeNumber ?: return@mapNotNull null
            TmdbEpisode(
                season = e.seasonNumber ?: season,
                episode = number,
                title = e.name?.takeIf { it.isNotBlank() },
                overview = e.overview?.takeIf { it.isNotBlank() },
                still = tmdbImage(e.stillPath, "w780"),
                airDate = e.airDate?.takeIf { it.isNotBlank() },
                runtimeMinutes = e.runtime?.takeIf { it > 0 }
            )
        }
        seasons[key] = episodes
        return episodes
    }

    /** Several seasons at once, keyed by (season, episode); a season that fails is left out. */
    suspend fun episodes(tmdbId: Int, seasons: Collection<Int>, language: String): Map<Pair<Int, Int>, TmdbEpisode> = coroutineScope {
        seasons.distinct().map { s ->
            async {
                // One season failing (status, network, an answer that doesn't read) leaves the
                // others; it isn't cached, so it's asked again next time.
                try {
                    season(tmdbId, s, language)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
            }
        }.awaitAll().flatten().associateBy { it.season to it.episode }
    }

    /** A movie collection, its films in release order (unreleased ones, without a date, last). */
    suspend fun collection(id: Int, language: String): TmdbMovieCollection? {
        val lang = normalizeTmdbLanguage(language)
        val key = "$id|$lang"
        if (key in collections) return collections[key]
        val dto = get("collection/$id", "language=${TmdbCertifications.encode(lang)}")
            ?.let { TmdbCertifications.json.decodeFromString(CollectionDto.serializer(), it) }
        val collection = dto?.name?.takeIf { it.isNotBlank() }?.let { name ->
            TmdbMovieCollection(
                id = id,
                name = name,
                parts = dto.parts.filter { it.id > 0 }
                    .sortedBy { it.releaseDate?.takeIf { d -> d.isNotBlank() } ?: "9999" }
                    .mapNotNull { part ->
                        val title = (part.title ?: part.originalTitle)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        TmdbCollectionPart(part.id, title, tmdbImage(part.posterPath, "w342"), tmdbImage(part.backdropPath, "w780"),
                            part.releaseDate?.takeIf { it.isNotBlank() })
                    }
            )
        }
        collections[key] = collection
        return collection
    }

    private fun DetailsDto.toTitle(isSeries: Boolean, lang: String): TmdbTitle {
        // A show's crew member with several jobs counts once for each (as on the Android TV).
        val crew = if (isSeries) aggregateCredits?.crew.orEmpty().flatMap { it.jobCredits() } else credits?.crew.orEmpty()
        val castDtos = if (isSeries) aggregateCredits?.cast.orEmpty().map { it.flatten() } else credits?.cast.orEmpty()
        fun person(p: CreditDto, role: String?) = MetaCastMember(p.name.orEmpty(), role, tmdbImage(p.profilePath, "w185"), p.id)
        val directors = crew.filter { it.job == "Director" }.distinctBy { it.id }.map { person(it, "Director") }
        val writers = if (isSeries) {
            createdBy.map { MetaCastMember(it.name.orEmpty(), "Writer", tmdbImage(it.profilePath, "w185"), it.id) }
        } else {
            crew.filter { it.department == "Writing" }.distinctBy { it.id }.take(4).map { person(it, "Writer") }
        }
        val start = (if (isSeries) firstAirDate else releaseDate)?.take(4)?.takeIf { it.length == 4 }
        val releaseInfo = if (isSeries && start != null) {
            val end = lastAirDate?.take(4)?.takeIf { it.length == 4 }
            if (status == "Ended" || status == "Canceled") (if (end != null && end != start) "$start–$end" else start) else "$start–"
        } else start
        val images = images
        return TmdbTitle(
            tmdbId = id,
            isSeries = isSeries,
            title = (title ?: name)?.takeIf { it.isNotBlank() },
            overview = overview?.takeIf { it.isNotBlank() },
            genres = genres.mapNotNull { it.name?.trim()?.takeIf(String::isNotEmpty) },
            poster = tmdbImage(bestImage(images?.posters.orEmpty(), lang) ?: posterPath, "w500"),
            // A backdrop without text reads best behind the title art, as on the Android TV.
            backdrop = tmdbImage(images?.backdrops.orEmpty().firstOrNull { it.language == null }?.path ?: backdropPath, "w1280"),
            logo = tmdbImage(bestImage(images?.logos.orEmpty(), lang), "w500"),
            releaseInfo = releaseInfo,
            releaseDate = (if (isSeries) firstAirDate else releaseDate)?.takeIf { it.isNotBlank() },
            status = status?.takeIf { it.isNotBlank() },
            runtimeMinutes = runtime?.takeIf { it > 0 } ?: episodeRunTime.firstOrNull { it > 0 },
            countries = (productionCountries.mapNotNull { it.code } + originCountry).distinct(),
            language = originalLanguage?.takeIf { it.isNotBlank() },
            cast = castDtos.sortedBy { it.order ?: Int.MAX_VALUE }.distinctBy { it.id }.take(30)
                .map { person(it, it.character?.takeIf { c -> c.isNotBlank() }) },
            directors = directors,
            writers = writers,
            companies = productionCompanies.mapNotNull { c -> c.name?.let { MetaCompany(it, tmdbImage(c.logoPath, "w300"), c.id) } },
            networks = networks.mapNotNull { c -> c.name?.let { MetaCompany(it, tmdbImage(c.logoPath, "w300"), c.id) } },
            collectionId = belongsToCollection?.id,
            imdbId = (externalIds?.imdbId ?: imdbIdField)?.takeIf { it.startsWith("tt") },
            rating = voteAverage?.takeIf { it > 0.0 }
        )
    }

    companion object {
        fun type(isSeries: Boolean) = if (isSeries) "tv" else "movie"

        /** `tmdb:123` (also `tmdb:123:1:2` for an episode) → 123. */
        fun parseTmdbId(id: String): Int? = id.takeIf { it.startsWith("tmdb:") }?.removePrefix("tmdb:")?.substringBefore(':')?.toIntOrNull()

        /** The image in [lang], else English, else one without text, else the first. */
        private fun bestImage(images: List<ImageDto>, lang: String): String? {
            val code = lang.substringBefore('-')
            return (images.firstOrNull { it.language == code } ?: images.firstOrNull { it.language == "en" }
                ?: images.firstOrNull { it.language == null } ?: images.firstOrNull())?.path
        }
    }
}

@Serializable
private data class NamedDto(val id: Int? = null, val name: String? = null)

@Serializable
private data class CountryDto(@SerialName("iso_3166_1") val code: String? = null)

@Serializable
private data class CompanyDto(val id: Int? = null, val name: String? = null, @SerialName("logo_path") val logoPath: String? = null)

@Serializable
private data class CreatorDto(val id: Int? = null, val name: String? = null, @SerialName("profile_path") val profilePath: String? = null)

@Serializable
private data class CreditDto(
    val id: Int? = null,
    val name: String? = null,
    val character: String? = null,
    val job: String? = null,
    val department: String? = null,
    val order: Int? = null,
    @SerialName("profile_path") val profilePath: String? = null
)

@Serializable
private data class AggregateRoleDto(val character: String? = null, val job: String? = null)

/** A show's `aggregate_credits`: roles and jobs come as lists. */
@Serializable
private data class AggregateCreditDto(
    val id: Int? = null,
    val name: String? = null,
    val department: String? = null,
    val order: Int? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    val roles: List<AggregateRoleDto> = emptyList(),
    val jobs: List<AggregateRoleDto> = emptyList()
) {
    fun flatten() = CreditDto(id, name, roles.firstOrNull()?.character, jobs.firstOrNull()?.job, department, order, profilePath)

    fun jobCredits(): List<CreditDto> =
        jobs.ifEmpty { listOf(AggregateRoleDto()) }.map { CreditDto(id, name, null, it.job, department, order, profilePath) }
}

@Serializable
private data class CreditsDto(val cast: List<CreditDto> = emptyList(), val crew: List<CreditDto> = emptyList())

@Serializable
private data class AggregateCreditsDto(val cast: List<AggregateCreditDto> = emptyList(), val crew: List<AggregateCreditDto> = emptyList())

@Serializable
private data class ImageDto(@SerialName("file_path") val path: String? = null, @SerialName("iso_639_1") val language: String? = null)

@Serializable
private data class ImagesDto(
    val backdrops: List<ImageDto> = emptyList(),
    val logos: List<ImageDto> = emptyList(),
    val posters: List<ImageDto> = emptyList()
)

@Serializable
private data class ExternalIdsDto(@SerialName("imdb_id") val imdbId: String? = null)

@Serializable
private data class DetailsDto(
    val id: Int,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    val genres: List<NamedDto> = emptyList(),
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("last_air_date") val lastAirDate: String? = null,
    val status: String? = null,
    val runtime: Int? = null,
    @SerialName("vote_average") val voteAverage: Double? = null,
    @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
    @SerialName("production_countries") val productionCountries: List<CountryDto> = emptyList(),
    @SerialName("origin_country") val originCountry: List<String> = emptyList(),
    @SerialName("original_language") val originalLanguage: String? = null,
    @SerialName("production_companies") val productionCompanies: List<CompanyDto> = emptyList(),
    val networks: List<CompanyDto> = emptyList(),
    @SerialName("created_by") val createdBy: List<CreatorDto> = emptyList(),
    @SerialName("belongs_to_collection") val belongsToCollection: NamedDto? = null,
    @SerialName("imdb_id") val imdbIdField: String? = null,
    @SerialName("external_ids") val externalIds: ExternalIdsDto? = null,
    val credits: CreditsDto? = null,
    @SerialName("aggregate_credits") val aggregateCredits: AggregateCreditsDto? = null,
    val images: ImagesDto? = null
)

@Serializable
private data class EpisodeDto(
    @SerialName("season_number") val seasonNumber: Int? = null,
    @SerialName("episode_number") val episodeNumber: Int? = null,
    val name: String? = null,
    val overview: String? = null,
    @SerialName("still_path") val stillPath: String? = null,
    @SerialName("air_date") val airDate: String? = null,
    val runtime: Int? = null
)

@Serializable
private data class SeasonDto(val episodes: List<EpisodeDto> = emptyList())

@Serializable
private data class PartDto(
    val id: Int = 0,
    val title: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("backdrop_path") val backdropPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null
)

@Serializable
private data class CollectionDto(val name: String? = null, val parts: List<PartDto> = emptyList())
