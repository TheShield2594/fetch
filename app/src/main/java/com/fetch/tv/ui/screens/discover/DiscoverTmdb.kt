package com.fetch.tv.ui.screens.discover

import com.fetch.tv.BuildConfig
import com.fetch.tv.core.tmdb.TmdbService
import com.fetch.tv.data.local.TmdbSettingsDataStore
import com.fetch.tv.data.remote.api.TmdbApi
import com.fetch.tv.data.remote.api.TmdbDiscoverResult
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import retrofit2.Response
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/*
 * Discover's TMDB source. Addon catalogs only take a genre, so year, rating and sort could only
 * ever run on the titles already loaded (#843, #864). TMDB's discover endpoint takes all of them,
 * so with TMDB on, Discover asks it for movies and series and the filters cover the whole catalog.
 * Other types (anime, channels, TV) stay on the addons' catalogs, which keep type and genre only.
 */

/**
 * How long Discover waits for TMDB's genre lists before showing its catalogs without them, so a
 * TMDB that stops answering can't keep the addons' catalogs off screen. Retry reads them again.
 */
internal const val DISCOVER_TMDB_GENRES_TIMEOUT_MS = 5_000L

/** The content types Discover browses through TMDB when it can. */
internal val DISCOVER_TMDB_TYPES: List<String> = listOf("movie", "series")

/** Titles on one TMDB discover page. */
internal const val DISCOVER_TMDB_PAGE_SIZE = 20

/** TMDB answers discover pages up to this one and refuses later ones. */
internal const val DISCOVER_TMDB_MAX_PAGE = 500

/** Votes a title needs for the Rating sort, as the detail page's "Top rated" rails ask. */
internal const val DISCOVER_TMDB_TOP_RATED_MIN_VOTES = 200

/**
 * Votes a title needs under a rating filter or the Newest and Title sorts. Without it those fill
 * with titles one person rated 10, or that nobody has heard of.
 */
internal const val DISCOVER_TMDB_MIN_VOTES = 20

/** The catalog id of Discover's TMDB catalogs; one per type, so the id repeats across types. */
internal const val DISCOVER_TMDB_CATALOG_ID = "tmdb_discover"
internal const val DISCOVER_TMDB_ADDON_ID = "fetch.tmdb.discover"

/**
 * What a TMDB catalog is browsed with: the TMDB language, and the genres TMDB offers for its
 * type, by name (as shown and stored) to id (as sent). Part of the catalog, so a language change
 * rebuilds the catalogs and reloads the grid.
 */
data class DiscoverTmdbConfig(
    val language: String,
    val genreIds: Map<String, Int>
)

/** TMDB's media type for a Discover type. */
internal fun discoverTmdbMediaType(type: String): String = if (type.equals("series", ignoreCase = true)) "tv" else "movie"

/** The TMDB sort for [sort] on [type]. TMDB names the title sort after the field it reads. */
internal fun discoverTmdbSortBy(sort: DiscoverSort, type: String): String {
    val tv = discoverTmdbMediaType(type) == "tv"
    return when (sort) {
        DiscoverSort.CATALOG -> "popularity.desc"
        DiscoverSort.RATING -> "vote_average.desc"
        DiscoverSort.NEWEST -> if (tv) "first_air_date.desc" else "primary_release_date.desc"
        DiscoverSort.TITLE -> if (tv) "name.asc" else "title.asc"
    }
}

/** The vote floor a query needs, or null for none (popularity, no rating filter). */
internal fun discoverTmdbMinVotes(filters: DiscoverFilters): Int? = when {
    filters.sort == DiscoverSort.RATING -> DISCOVER_TMDB_TOP_RATED_MIN_VOTES
    filters.minRating != null || filters.sort != DiscoverSort.CATALOG -> DISCOVER_TMDB_MIN_VOTES
    else -> null
}

/**
 * The release-date bounds of a query, as TMDB dates: the Year filter's range, and under Newest
 * nothing after [today], so the sort starts on what is out rather than on announced titles.
 */
internal fun discoverTmdbDateBounds(filters: DiscoverFilters, today: LocalDate): Pair<String?, String?> {
    val range = filters.yearRange
    val from = range?.from?.let { "$it-01-01" }
    val rangeEnd = range?.to?.let { LocalDate.of(it, 12, 31) }
    val newestEnd = today.takeIf { filters.sort == DiscoverSort.NEWEST }
    val end = listOfNotNull(rangeEnd, newestEnd).minOrNull()
    return from to end?.toString()
}

/** The TMDB page a cursor at [skip] asks for, counted from 1. */
internal fun discoverTmdbPage(skip: Int): Int = skip.coerceAtLeast(0) / DISCOVER_TMDB_PAGE_SIZE + 1

@Singleton
class DiscoverTmdbSource internal constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
    private val tmdbSettingsDataStore: TmdbSettingsDataStore,
    private val apiKey: String,
    private val today: () -> LocalDate
) {
    @Inject
    constructor(
        tmdbApi: TmdbApi,
        tmdbService: TmdbService,
        tmdbSettingsDataStore: TmdbSettingsDataStore
    ) : this(tmdbApi, tmdbService, tmdbSettingsDataStore, BuildConfig.TMDB_API_KEY, { LocalDate.now() })

    /** Genres by media type and language; a failed read is not kept, so Retry asks again. */
    private val genreCache = ConcurrentHashMap<String, List<Pair<String, Int>>>()

    /**
     * The TMDB language Discover browses in, or null while it can't use TMDB: the build has no
     * key, or TMDB metadata is off for the profile. The privacy notice says TMDB is asked only
     * when TMDB metadata is on, so Discover follows that setting rather than the key alone.
     */
    internal val language: Flow<String?> = tmdbSettingsDataStore.settings
        .map { settings -> settings.language.takeIf { apiKey.isNotBlank() && settings.enabled } }
        .distinctUntilChanged()

    /** The genres TMDB offers for [type] in [language], in its order, or null when the read failed. */
    internal suspend fun genres(type: String, language: String): List<Pair<String, Int>>? {
        val mediaType = discoverTmdbMediaType(type)
        val key = "$mediaType:$language"
        genreCache[key]?.let { return it }
        val genres = request {
            if (mediaType == "tv") tmdbApi.getTvGenres(apiKey, language) else tmdbApi.getMovieGenres(apiKey, language)
        }?.genres
            ?.mapNotNull { genre -> genre.name.trim().takeIf { it.isNotEmpty() }?.let { it to genre.id } }
            ?.distinctBy { it.first.lowercase() }
            ?: return null
        genreCache[key] = genres
        return genres
    }

    /**
     * One page of [type] for the grid: [genre] (a name from [config]) and [filters]' year, rating
     * and sort sent to TMDB. Null when the page could not be read. Titles that have an IMDb id go
     * by it, as the addons' titles do, so watched, saved, hidden and progress all find them.
     */
    internal suspend fun page(
        type: String,
        genre: String?,
        filters: DiscoverFilters,
        skip: Int,
        config: DiscoverTmdbConfig
    ): CatalogRow? {
        val page = discoverTmdbPage(skip).coerceAtMost(DISCOVER_TMDB_MAX_PAGE)
        val genreId = genre?.let { g -> config.genreIds.entries.firstOrNull { it.key.equals(g, ignoreCase = true) }?.value }
        // A genre TMDB doesn't list (a stale one) would silently browse everything instead.
        if (genre != null && genreId == null) return null
        val mediaType = discoverTmdbMediaType(type)
        val (fromDate, toDate) = discoverTmdbDateBounds(filters, today())
        val sortBy = discoverTmdbSortBy(filters.sort, type)
        val minVotes = discoverTmdbMinVotes(filters)
        val minRating = filters.minRating?.toDouble()
        val body = request {
            if (mediaType == "tv") {
                tmdbApi.discoverTv(
                    apiKey = apiKey,
                    language = config.language,
                    page = page,
                    sortBy = sortBy,
                    firstAirDateLte = toDate,
                    voteCountGte = minVotes,
                    withGenres = genreId?.toString(),
                    firstAirDateGte = fromDate,
                    voteAverageGte = minRating
                )
            } else {
                tmdbApi.discoverMovies(
                    apiKey = apiKey,
                    language = config.language,
                    page = page,
                    sortBy = sortBy,
                    releaseDateLte = toDate,
                    voteCountGte = minVotes,
                    withGenres = genreId?.toString(),
                    releaseDateGte = fromDate,
                    voteAverageGte = minRating
                )
            }
        } ?: return null
        val genreNames = config.genreIds.entries.associate { (name, id) -> id to name }
        val items = resolveImdbIds(body.results.orEmpty(), type, genreNames)
        val lastPage = minOf(body.totalPages ?: page, DISCOVER_TMDB_MAX_PAGE)
        return CatalogRow(
            addonId = DISCOVER_TMDB_ADDON_ID,
            addonName = "TMDB",
            addonBaseUrl = "",
            catalogId = DISCOVER_TMDB_CATALOG_ID,
            catalogName = "TMDB",
            type = ContentType.fromString(type),
            rawType = type,
            items = items,
            hasMore = page < lastPage,
            currentPage = page,
            supportsSkip = true,
            skipStep = DISCOVER_TMDB_PAGE_SIZE,
            nextSkip = page * DISCOVER_TMDB_PAGE_SIZE
        )
    }

    private suspend fun resolveImdbIds(
        results: List<TmdbDiscoverResult>,
        type: String,
        genreNames: Map<Int, String>
    ): List<MetaPreview> = coroutineScope {
        val mediaType = discoverTmdbMediaType(type)
        results
            .distinctBy { it.id }
            .map { result ->
                async {
                    // A failed lookup keeps the TMDB id; the detail page resolves those too.
                    val imdbId = try {
                        tmdbService.tmdbToImdb(result.id, mediaType)?.takeIf { it.isNotBlank() }
                    } catch (error: CancellationException) {
                        // TmdbService shares a lookup in flight between callers, and the caller
                        // that started it being cancelled cancels it for the others too. Only this
                        // load's own cancellation stops it; otherwise the TMDB id stands in.
                        currentCoroutineContext().ensureActive()
                        null
                    } catch (_: Exception) {
                        null
                    }
                    result.toDiscoverPreview(type, imdbId, genreNames)
                }
            }
            .awaitAll()
            .filterNotNull()
    }

    /** The body of a successful request; null for an HTTP error or a failure to connect. */
    private suspend fun <T> request(call: suspend () -> Response<T>): T? = withContext(Dispatchers.IO) {
        try {
            call().takeIf { it.isSuccessful }?.body()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
}

/** A TMDB discover result as a Discover card; null when it has no title. */
internal fun TmdbDiscoverResult.toDiscoverPreview(
    type: String,
    imdbId: String?,
    genreNames: Map<Int, String>
): MetaPreview? {
    val title = sequenceOf(title, name, originalTitle, originalName)
        .firstOrNull { !it.isNullOrBlank() }
        ?: return null
    val date = (releaseDate ?: firstAirDate)?.takeIf { it.isNotBlank() }
    return MetaPreview(
        id = imdbId ?: "tmdb:$id",
        type = ContentType.fromString(type),
        rawType = type,
        name = title,
        poster = tmdbImageUrl(posterPath, "w500") ?: tmdbImageUrl(backdropPath, "w780"),
        posterShape = PosterShape.POSTER,
        background = tmdbImageUrl(backdropPath, "w1280"),
        logo = null,
        description = overview?.takeIf { it.isNotBlank() },
        releaseInfo = date?.take(4),
        released = date,
        // No votes is no rating, not a rating of 0.
        imdbRating = voteAverage?.toFloat()?.takeIf { (voteCount ?: 0) > 0 },
        voteCount = voteCount,
        genres = genreIds.orEmpty().mapNotNull { genreNames[it] },
        imdbId = imdbId
    )
}

private fun tmdbImageUrl(path: String?, size: String): String? =
    path?.takeIf { it.isNotBlank() }?.let { "https://image.tmdb.org/t/p/$size$it" }
