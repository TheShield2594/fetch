package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** Why a title is on a "Because you watched" row: what it shares with the title watched. */
sealed interface SuggestionReason {
    data class SameCollection(val name: String) : SuggestionReason
    data class SameDirector(val name: String) : SuggestionReason
    data class SameCreator(val name: String) : SuggestionReason
    data class SameWriter(val name: String) : SuggestionReason
    data class SameLeadCast(val name: String) : SuggestionReason
}

/** A title on a "Because you watched" row. [id] is TMDB's; [type] is `movie` or `series`. */
data class TmdbSuggestion(
    val id: Int,
    val type: String,
    val title: String,
    val poster: String?,
    val year: Int?,
    val reason: SuggestionReason,
    /** Wide artwork, for the card that ends a movie. */
    val backdrop: String? = null,
    val overview: String? = null
)

/** A person on a title's credits. */
data class SuggestionPerson(val id: Int, val name: String)

/** What a reason is worked out from. [cast] is in billing order; [directors] holds a show's creators. */
data class SuggestionCredits(
    val directors: List<SuggestionPerson> = emptyList(),
    val writers: List<SuggestionPerson> = emptyList(),
    val cast: List<SuggestionPerson> = emptyList()
)

/**
 * "Because you watched" rows, as the Android TV builds them (BecauseYouWatchedService): TMDB's
 * recommendations for a title, each kept only with a reason TMDB's data backs (the same
 * collection, director or creator, writer, or one of the leads), the collection's released
 * titles first. Fewer than [MIN_ITEMS] makes no row.
 */
class TmdbBecauseYouWatched(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    /** The answer, and whether every lookup behind it answered (only then is it worth keeping). */
    data class Result(val items: List<TmdbSuggestion>, val complete: Boolean)

    /**
     * The row for TMDB's [tmdbId] ([type] `movie` or `series`) in [language], as of [today]
     * (`yyyy-MM-dd`, for which collection titles are out); null when TMDB can't be asked. Fewer
     * than [minItems] makes none: Home's row wants [MIN_ITEMS], the card after a movie one.
     */
    suspend fun suggestions(tmdbId: Int, type: String, language: String, today: String, minItems: Int = MIN_ITEMS): Result? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val isSeries = TmdbCertifications.isSeries(type)
        val kind = if (isSeries) "tv" else "movie"
        val lang = "language=${TmdbCertifications.encode(language)}"
        suspend fun <T> get(path: String, query: String?, decode: (String) -> T): T? =
            runCatching { tmdbGet(http, baseUrl, key, path, query)?.let(decode) }.getOrNull()

        val details = get("$kind/$tmdbId", lang) { json.decodeFromString(Details.serializer(), it) } ?: return Result(emptyList(), false)
        val seedCredits = credits(key, tmdbId, isSeries, details) ?: return Result(emptyList(), false)
        var complete = true

        val collectionId = if (isSeries) null else details.collection?.id
        val collection = collectionId?.let { id -> get("collection/$id", lang) { json.decodeFromString(Collection.serializer(), it) } }
        if (collectionId != null && collection == null) complete = false
        val collectionName = collection?.name?.takeIf { it.isNotBlank() }
        val collectionParts = collection?.parts.orEmpty()
        val partIds = collectionParts.map { it.id }.toSet()

        val recommendations = get("$kind/$tmdbId/recommendations", lang) { json.decodeFromString(Results.serializer(), it) }
            ?: return Result(emptyList(), false)
        val candidates = recommendations.results
            .filter { it.id > 0 && it.id != tmdbId && it.matches(isSeries) }
            .distinctBy { it.id }
            .take(MAX_CANDIDATES)

        val fromCollection = if (collectionName == null) emptyList() else collectionParts
            .filter { part -> part.id != tmdbId && part.releaseDate.orEmpty().let { it.isNotBlank() && it <= today } }
            .sortedBy { it.releaseDate }
            .mapNotNull { it.toSuggestion(isSeries = false, SuggestionReason.SameCollection(collectionName)) }

        val semaphore = Semaphore(CONCURRENCY)
        val checked = coroutineScope {
            candidates.filter { it.id !in partIds }.map { candidate ->
                async {
                    semaphore.withPermit {
                        val candidateDetails = if (isSeries) {
                            get("tv/${candidate.id}", lang) { json.decodeFromString(Details.serializer(), it) } ?: return@withPermit false to null
                        } else null
                        val credits = credits(key, candidate.id, isSeries, candidateDetails) ?: return@withPermit false to null
                        val reason = reason(seedCredits, credits, isSeries) ?: return@withPermit true to null
                        true to candidate.toSuggestion(isSeries, reason)
                    }
                }
            }.awaitAll()
        }
        if (checked.any { !it.first }) complete = false
        val items = (fromCollection + checked.mapNotNull { it.second })
            .distinctBy { it.id }
            .take(MAX_ITEMS)
        return Result(if (items.size < minItems) emptyList() else items, complete)
    }

    private suspend fun credits(key: String, id: Int, isSeries: Boolean, tvDetails: Details?): SuggestionCredits? {
        val kind = if (isSeries) "tv" else "movie"
        val response = runCatching {
            tmdbGet(http, baseUrl, key, "$kind/$id/credits")?.let { json.decodeFromString(Credits.serializer(), it) }
        }.getOrNull() ?: return null
        fun people(list: List<Person>) = list.mapNotNull { p -> p.name?.takeIf { it.isNotBlank() }?.let { SuggestionPerson(p.id, it) } }.distinctBy { it.id }
        return SuggestionCredits(
            directors = if (isSeries) people(tvDetails?.createdBy.orEmpty()) else people(response.crew.filter { it.job.equals("Director", ignoreCase = true) }),
            writers = if (isSeries) emptyList() else people(response.crew.filter { it.job?.lowercase() in WRITER_JOBS }),
            cast = people(response.cast)
        )
    }

    companion object {
        const val MAX_CANDIDATES = 20
        const val MAX_ITEMS = 15
        const val MIN_ITEMS = 3
        private const val CONCURRENCY = 4
        private val WRITER_JOBS = setOf("screenplay", "writer")

        /** How many top-billed actors of the title watched count as its leads. */
        const val SEED_LEAD_CAST = 3

        /** How far down a candidate's billing one of those leads may be and still count. */
        const val CANDIDATE_BILLED_CAST = 5

        private val json = TmdbCertifications.json

        /**
         * The strongest reason TMDB's data backs, or null when [candidate] shares nothing with
         * [seed]: such a candidate is dropped, as on the Android TV.
         */
        fun reason(seed: SuggestionCredits, candidate: SuggestionCredits, isSeries: Boolean): SuggestionReason? {
            shared(seed.directors, candidate.directors)?.let {
                return if (isSeries) SuggestionReason.SameCreator(it.name) else SuggestionReason.SameDirector(it.name)
            }
            shared(seed.writers, candidate.writers)?.let { return SuggestionReason.SameWriter(it.name) }
            shared(seed.cast.take(SEED_LEAD_CAST), candidate.cast.take(CANDIDATE_BILLED_CAST))?.let {
                return SuggestionReason.SameLeadCast(it.name)
            }
            return null
        }

        private fun shared(seed: List<SuggestionPerson>, candidate: List<SuggestionPerson>): SuggestionPerson? {
            val ids = candidate.map { it.id }.toSet()
            return seed.firstOrNull { it.id in ids && it.name.isNotBlank() }
        }
    }

    @Serializable
    internal data class Details(
        @SerialName("belongs_to_collection") val collection: CollectionRef? = null,
        @SerialName("created_by") val createdBy: List<Person> = emptyList()
    )

    @Serializable
    internal data class CollectionRef(val id: Int)

    @Serializable
    internal data class Collection(val name: String? = null, val parts: List<Title> = emptyList())

    @Serializable
    internal data class Results(val results: List<Title> = emptyList())

    @Serializable
    internal data class Title(
        val id: Int = 0,
        val title: String? = null,
        val name: String? = null,
        @SerialName("original_title") val originalTitle: String? = null,
        @SerialName("original_name") val originalName: String? = null,
        @SerialName("media_type") val mediaType: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        @SerialName("release_date") val releaseDate: String? = null,
        @SerialName("first_air_date") val firstAirDate: String? = null,
        val overview: String? = null
    ) {
        fun matches(isSeries: Boolean) = when (mediaType?.trim()?.lowercase()) {
            "tv" -> isSeries
            "movie" -> !isSeries
            else -> true
        }

        fun toSuggestion(isSeries: Boolean, reason: SuggestionReason): TmdbSuggestion? {
            val name = listOf(title, name, originalTitle, originalName).firstOrNull { !it.isNullOrBlank() } ?: return null
            val date = if (isSeries) firstAirDate else releaseDate
            return TmdbSuggestion(
                id = id,
                type = if (isSeries) "series" else "movie",
                title = name,
                poster = posterPath?.let { TmdbPeople.IMAGE_BASE + "w500" + it } ?: backdropPath?.let { TmdbPeople.IMAGE_BASE + "w780" + it },
                year = date?.take(4)?.toIntOrNull(),
                reason = reason,
                backdrop = backdropPath?.let { TmdbPeople.IMAGE_BASE + "w1280" + it },
                overview = overview?.takeIf { it.isNotBlank() }
            )
        }
    }

    @Serializable
    internal data class Credits(val cast: List<Person> = emptyList(), val crew: List<Person> = emptyList())

    @Serializable
    internal data class Person(val id: Int = 0, val name: String? = null, val job: String? = null)
}

/**
 * Whether "Because you watched" rows show, and in which language, from the profile's synced
 * `tmdb_settings`, as the Android TV decides it: TMDB on (off unless set) and its More like this
 * on (on unless set).
 */
data class SyncedTmdbSuggestions(val enabled: Boolean = false, val language: String = "en") {
    companion object {
        fun of(settings: JsonObject): SyncedTmdbSuggestions {
            val feature = (settings["features"] as? JsonObject)?.get(SyncedTmdbTrailers.FEATURE) as? JsonObject
            fun value(key: String) = (feature?.get(key) as? JsonObject)?.get("value") as? JsonPrimitive
            val on = value("tmdb_enabled")?.booleanOrNull ?: false
            val moreLikeThis = value("tmdb_use_more_like_this")?.booleanOrNull ?: true
            return SyncedTmdbSuggestions(
                enabled = on && moreLikeThis,
                language = value("tmdb_language")?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() } ?: "en"
            )
        }
    }
}
