package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A person's page, as the Android TV's cast page shows it. */
data class TmdbPerson(
    val id: Int,
    val name: String,
    val biography: String?,
    val photo: String?,
    val birthday: String?,
    val deathday: String?,
    val placeOfBirth: String?,
    /** "Acting", "Directing" and so on. */
    val knownFor: String?,
    /** Their titles, most popular first, once each: their acting, or their crew work for one known for that. */
    val credits: List<TmdbCredit>,
    /**
     * The Android TV's cast page rows (`PersonFilmography`): their movies and their shows (released
     * newest first, then announced soonest first, then undated), roles joined ("Director, Writer"),
     * appearances as themselves and on talk or news shows left out unless that is all they have.
     */
    val movies: List<TmdbCredit> = emptyList(),
    val shows: List<TmdbCredit> = emptyList(),
    /** Their best-known released titles (popularity times votes), at most [PersonFilmography.KNOWN_FOR_LIMIT]. */
    val knownForTitles: List<TmdbCredit> = emptyList(),
    /** Whether [movies] and [shows] are their crew work (a director's, a writer's). */
    val crewFirst: Boolean = false
)

/**
 * A person TMDB finds by name, for Search's People row: what they are [knownFor] (up to two
 * titles), and [preferCrew] when they are known for directing, writing and so on rather than acting.
 */
data class TmdbPersonHit(
    val id: Int,
    val name: String,
    val photo: String?,
    val knownFor: List<String>,
    val preferCrew: Boolean
)

/** A movie or show in a person's credits. [id] is TMDB's; [type] is `movie` or `series`. */
data class TmdbCredit(
    val id: Int,
    val type: String,
    val title: String,
    val poster: String?,
    /** The year it came out; null when not known. */
    val year: Int?,
    /** Their part: the character, or the job. */
    val role: String?,
    /** Release or first-air date ("yyyy-MM-dd"); null when not announced. */
    val date: String? = null,
    val popularity: Double = 0.0,
    val voteCount: Int = 0
)

/**
 * TMDB's people, for the Apple TV's cast pages: a person's details and their credits (the
 * Android TV's `TmdbMetadataService.fetchPersonDetail`), a person found by name for an addon that
 * lists only names, and the IMDb id of a credit, which is how addons find it.
 */
class TmdbPeople(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    private fun key(): String = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: throw TmdbException(NO_KEY)

    /** The person named [name] TMDB finds first (the most popular); null when none. */
    suspend fun find(name: String): Int? {
        val query = "query=${TmdbCertifications.encode(name.trim())}&include_adult=false"
        val body = tmdbGet(http, baseUrl, key(), "search/person", query) ?: return null
        return json.decodeFromString(SearchResponse.serializer(), body).results.firstOrNull()?.id
    }

    /**
     * People matching [query], most relevant first, as the Android TV's `TmdbPeopleSearch`: those
     * with a name and a photo or a known-for title (TMDB returns many near-empty stubs), at most
     * [MAX_SEARCH_RESULTS].
     */
    suspend fun search(query: String, language: String = "en"): List<TmdbPersonHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val params = "query=${TmdbCertifications.encode(trimmed)}&include_adult=false&language=${TmdbCertifications.encode(language)}"
        val body = tmdbGet(http, baseUrl, key(), "search/person", params) ?: return emptyList()
        return hitsOf(json.decodeFromString(PeopleSearchResponse.serializer(), body).results)
    }

    /**
     * [id]'s page in [language] ("en", "pt-BR"); null when TMDB has no such person. [preferCrew]
     * shows their crew work first (opened from a title's directors and writers); null decides by
     * what they are known for, as the Android TV's cast page does. [today] places unreleased titles.
     */
    suspend fun person(id: Int, language: String = "en", preferCrew: Boolean? = null, today: LocalDate? = null): TmdbPerson? {
        val key = key()
        val lang = "language=${TmdbCertifications.encode(language)}"
        val person = tmdbGet(http, baseUrl, key, "person/$id", lang)
            ?.let { json.decodeFromString(PersonResponse.serializer(), it) } ?: return null
        val credits = tmdbGet(http, baseUrl, key, "person/$id/combined_credits", lang)
            ?.let { json.decodeFromString(CreditsResponse.serializer(), it) } ?: CreditsResponse()
        val crewFirst = preferCrew ?: PersonFilmography.prefersCrew(person.knownForDepartment)
        val rows = today?.let { PersonFilmography.rows(credits, crewFirst, it) }
        return TmdbPerson(
            id = id,
            name = person.name.orEmpty(),
            biography = person.biography?.trim()?.takeIf { it.isNotEmpty() },
            photo = person.profilePath?.let { IMAGE_BASE + "h632" + it },
            birthday = person.birthday?.takeIf { it.isNotBlank() },
            deathday = person.deathday?.takeIf { it.isNotBlank() },
            placeOfBirth = person.placeOfBirth?.takeIf { it.isNotBlank() },
            knownFor = person.knownForDepartment,
            credits = creditsOf(credits, preferCrew = person.knownForDepartment != null && person.knownForDepartment != "Acting"),
            movies = rows?.movies.orEmpty(),
            shows = rows?.shows.orEmpty(),
            knownForTitles = rows?.knownFor.orEmpty(),
            crewFirst = crewFirst
        )
    }

    /** The IMDb id of TMDB's [id] ([type] `movie` or `series`); null when TMDB has none. */
    suspend fun imdbId(id: Int, type: String): String? {
        val path = (if (TmdbCertifications.isSeries(type)) "tv" else "movie") + "/$id/external_ids"
        val body = tmdbGet(http, baseUrl, key(), path) ?: return null
        return json.decodeFromString(ExternalIds.serializer(), body).imdbId?.takeIf { it.startsWith("tt") }
    }

    /** TMDB's id for IMDb's [imdbId] ([type] `movie` or `series`); null when TMDB has none. */
    suspend fun tmdbId(imdbId: String, type: String): Int? {
        val body = tmdbGet(http, baseUrl, key(), "find/$imdbId", "external_source=imdb_id") ?: return null
        val found = json.decodeFromString(FindResponse.serializer(), body)
        return (if (TmdbCertifications.isSeries(type)) found.tvResults else found.movieResults).firstOrNull()?.id
    }

    companion object {
        const val IMAGE_BASE = "https://image.tmdb.org/t/p/"
        const val MAX_SEARCH_RESULTS = 20
        const val NO_KEY = "Cast pages need a TMDB key. Add one in your Fetch website's settings."

        private val json = TmdbCertifications.json

        /** Talk shows, news and the like that only list a person as a guest. */
        private val SKIPPED_GENRES = setOf(10763, 10767)

        /**
         * One credit per title, most popular first. For movies and for TV apart, as on the
         * Android TV: the acting credits, or with [preferCrew] (a director, say) the crew ones
         * when there are any, else whichever there are. Appearances on talk shows and news are
         * left out.
         */
        internal fun creditsOf(credits: CreditsResponse, preferCrew: Boolean): List<TmdbCredit> {
            fun usable(list: List<CreditResponse>, mediaType: String) = list
                .filter { it.mediaType == mediaType }
                .filter { credit -> credit.genreIds.none { it in SKIPPED_GENRES } }
            fun choose(mediaType: String): List<CreditResponse> {
                val cast = usable(credits.cast, mediaType)
                val crew = usable(credits.crew, mediaType)
                return when {
                    preferCrew && crew.isNotEmpty() -> crew
                    cast.isNotEmpty() -> cast
                    else -> crew
                }
            }
            val seen = HashSet<String>()
            return (choose("movie") + choose("tv"))
                .sortedByDescending { it.popularity }
                .filter { seen.add("${it.mediaType}:${it.id}") }
                .map(::toCredit)
        }

        internal fun toCredit(credit: CreditResponse): TmdbCredit {
            val date = (if (credit.mediaType == "tv") credit.firstAirDate else credit.releaseDate)
                ?: credit.releaseDate ?: credit.firstAirDate
            return TmdbCredit(
                id = credit.id,
                type = if (credit.mediaType == "tv") "series" else "movie",
                title = credit.title ?: credit.name.orEmpty(),
                poster = credit.posterPath?.let { IMAGE_BASE + "w342" + it },
                year = date?.take(4)?.toIntOrNull(),
                role = (credit.character ?: credit.job)?.trim()?.takeIf { it.isNotEmpty() },
                date = date?.takeIf { it.isNotBlank() },
                popularity = credit.popularity,
                voteCount = credit.voteCount
            )
        }

        /** Search's people: named, not adult, with a photo or a known-for title, once each. */
        internal fun hitsOf(results: List<PersonSearchResult>): List<TmdbPersonHit> {
            val seen = HashSet<Int>()
            return results.asSequence()
                .filter { it.adult != true }
                .mapNotNull { result ->
                    val name = result.name?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val knownFor = result.knownFor
                        .mapNotNull { (it.title ?: it.name)?.trim()?.takeIf(String::isNotEmpty) }
                        .distinct()
                        .take(2)
                    val photo = result.profilePath?.takeIf { it.isNotBlank() }?.let { IMAGE_BASE + "w185" + it }
                    if (photo == null && knownFor.isEmpty()) return@mapNotNull null
                    TmdbPersonHit(
                        id = result.id,
                        name = name,
                        photo = photo,
                        knownFor = knownFor,
                        preferCrew = result.knownForDepartment != null && !result.knownForDepartment.equals("Acting", ignoreCase = true)
                    )
                }
                .filter { seen.add(it.id) }
                .take(MAX_SEARCH_RESULTS)
                .toList()
        }
    }
}

@Serializable
internal data class SearchResponse(val results: List<SearchResult> = emptyList())

@Serializable
internal data class SearchResult(val id: Int)

@Serializable
internal data class PeopleSearchResponse(val results: List<PersonSearchResult> = emptyList())

@Serializable
internal data class PersonSearchResult(
    val id: Int,
    val name: String? = null,
    val adult: Boolean? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null,
    @SerialName("known_for") val knownFor: List<KnownForTitle> = emptyList()
)

@Serializable
internal data class KnownForTitle(val title: String? = null, val name: String? = null)

@Serializable
internal data class PersonResponse(
    val name: String? = null,
    val biography: String? = null,
    @SerialName("profile_path") val profilePath: String? = null,
    val birthday: String? = null,
    val deathday: String? = null,
    @SerialName("place_of_birth") val placeOfBirth: String? = null,
    @SerialName("known_for_department") val knownForDepartment: String? = null
)

@Serializable
internal data class CreditsResponse(val cast: List<CreditResponse> = emptyList(), val crew: List<CreditResponse> = emptyList())

@Serializable
internal data class CreditResponse(
    val id: Int,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    val popularity: Double = 0.0,
    @SerialName("vote_count") val voteCount: Int = 0,
    val character: String? = null,
    val job: String? = null,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList()
)

@Serializable
internal data class ExternalIds(@SerialName("imdb_id") val imdbId: String? = null)
