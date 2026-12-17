package com.fetch.tv.data.tmdb

import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Discover's filters and TMDB source, as the Android TV's `DiscoverBrowse.kt` and
 * `DiscoverTmdb.kt` have them. Movies and series browse TMDB's discover endpoint when TMDB is on,
 * so year, rating and sort cover the whole catalog; addon catalogs take a genre only.
 */

/** Order of the Discover grid. */
enum class DiscoverSort {
    /** TMDB's popularity order, or each addon catalog's first title, then each one's second. */
    CATALOG,
    RATING,
    NEWEST,
    TITLE
}

/** An inclusive release-year range; a null bound is open. */
data class DiscoverYearRange(val from: Int?, val to: Int?) {
    operator fun contains(year: Int): Boolean = (from == null || year >= from) && (to == null || year <= to)
}

data class DiscoverFilters(
    val yearRange: DiscoverYearRange? = null,
    /** Lowest rating kept, or null for any. */
    val minRating: Int? = null,
    val sort: DiscoverSort = DiscoverSort.CATALOG,
    /** Leaves out titles already watched; on by default, Discover is for finding something new. */
    val hideWatched: Boolean = true
) {
    /** Year, rating or sort set: what only TMDB can apply, and what hides the shelves. */
    val queriesSource: Boolean get() = yearRange != null || minRating != null || sort != DiscoverSort.CATALOG
}

object DiscoverRules {
    /** Rating thresholds the Rating filter offers. */
    val RATING_THRESHOLDS: List<Int> = listOf(5, 6, 7, 8)

    /** Decades the Year filter offers, the current one first; older titles share one "before" range. */
    const val DECADE_COUNT = 5

    const val TMDB_PAGE_SIZE = 20

    /** TMDB answers discover pages up to this one and refuses later ones. */
    const val TMDB_MAX_PAGE = 500

    /** Votes a title needs for the Rating sort, as the detail page's "Top rated" rails ask. */
    const val TOP_RATED_MIN_VOTES = 200

    /** Votes a title needs under a rating filter or the Newest and Title sorts, so one-vote 10s stay out. */
    const val MIN_VOTES = 20

    /** How many titles the Trending shelf holds. */
    const val SHELF_SIZE = 20

    /** The Year filter's ranges: this year, the last [DECADE_COUNT] decades, then everything before them. */
    fun yearRanges(currentYear: Int): List<DiscoverYearRange> {
        val currentDecade = currentYear.floorDiv(10) * 10
        val decades = (0 until DECADE_COUNT).map { index ->
            val start = currentDecade - index * 10
            DiscoverYearRange(start, start + 9)
        }
        val oldest = currentDecade - (DECADE_COUNT - 1) * 10
        return listOf(DiscoverYearRange(currentYear, currentYear)) + decades + DiscoverYearRange(null, oldest - 1)
    }

    /** TMDB's media type for a Discover type. */
    fun mediaType(type: String): String = if (TmdbCertifications.isSeries(type)) "tv" else "movie"

    /** The TMDB sort for [sort] on [type]; TMDB names the title sort after the field it reads. */
    fun sortBy(sort: DiscoverSort, type: String): String {
        val tv = mediaType(type) == "tv"
        return when (sort) {
            DiscoverSort.CATALOG -> "popularity.desc"
            DiscoverSort.RATING -> "vote_average.desc"
            DiscoverSort.NEWEST -> if (tv) "first_air_date.desc" else "primary_release_date.desc"
            DiscoverSort.TITLE -> if (tv) "name.asc" else "title.asc"
        }
    }

    /** The vote floor a query needs, or null for none (popularity, no rating filter). */
    fun minVotes(filters: DiscoverFilters): Int? = when {
        filters.sort == DiscoverSort.RATING -> TOP_RATED_MIN_VOTES
        filters.minRating != null || filters.sort != DiscoverSort.CATALOG -> MIN_VOTES
        else -> null
    }

    /**
     * The release-date bounds of a query (`yyyy-MM-dd`): the Year filter's range, and under Newest
     * nothing after [today], so the sort starts on what is out rather than on announced titles.
     */
    fun dateBounds(filters: DiscoverFilters, today: String): Pair<String?, String?> {
        val range = filters.yearRange
        val from = range?.from?.let { "$it-01-01" }
        val rangeEnd = range?.to?.let { "$it-12-31" }
        val newestEnd = today.takeIf { filters.sort == DiscoverSort.NEWEST }
        // ISO dates compare as strings.
        val end = listOfNotNull(rangeEnd, newestEnd).minOrNull()
        return from to end
    }

    /** The TMDB page a cursor at [skip] asks for, counted from 1. */
    fun tmdbPage(skip: Int): Int = skip.coerceAtLeast(0) / TMDB_PAGE_SIZE + 1

    /** Whether a catalog's id or name reads as popular right now (Cinemeta's is "top", "Popular"). */
    fun isTrending(id: String, name: String): Boolean = listOf(id, name).any { text ->
        val lower = text.lowercase()
        "trending" in lower || "popular" in lower || hasWord(lower, "top") || hasWord(lower, "hot")
    }

    /** Whether [word] stands alone in [text] (no letter or digit either side); string search, no regex (#1541). */
    private fun hasWord(text: String, word: String): Boolean {
        var at = text.indexOf(word)
        while (at >= 0) {
            val before = text.getOrNull(at - 1)
            val after = text.getOrNull(at + word.length)
            if ((before == null || !before.isLetterOrDigit()) && (after == null || !after.isLetterOrDigit())) return true
            at = text.indexOf(word, at + 1)
        }
        return false
    }

    /**
     * The first release year in [texts] ("2019", "2019–2022", "2019-05-01"): four digits from
     * 1800 to 2999 with no digit either side, as the Android TV's `discoverYear`. String search,
     * no regex (#1541).
     */
    fun firstYear(vararg texts: String?): Int? {
        for (text in texts) {
            if (text == null) continue
            var start = 0
            while (start < text.length) {
                if (!text[start].isAsciiDigit()) {
                    start++
                    continue
                }
                var end = start
                while (end < text.length && text[end].isAsciiDigit()) end++
                if (end - start == 4) {
                    val year = text.substring(start, end).toInt()
                    if (year in 1800..2999) return year
                }
                start = end
            }
        }
        return null
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    /** [title] as the title sort reads it: trimmed, lowercased, without a leading "the", "an" or "a". */
    fun titleSortKey(title: String): String {
        val trimmed = title.trim().lowercase()
        for (article in listOf("the", "an", "a")) {
            if (trimmed.length > article.length && trimmed.startsWith(article) && trimmed[article.length].isWhitespace()) {
                return trimmed.substring(article.length).trimStart()
            }
        }
        return trimmed
    }

    /**
     * See all's filters on the titles already loaded, as the Android TV's `applyDiscoverFilters`:
     * a year range and a lowest rating keep the titles that have them; Hide watched leaves out
     * watched ones; the sort reorders what is left (titles without a rating or year last), and
     * catalog order keeps the catalog's.
     */
    fun <T> filterLoaded(
        items: List<T>,
        filters: DiscoverFilters,
        year: (T) -> Int?,
        rating: (T) -> Double?,
        title: (T) -> String,
        isWatched: (T) -> Boolean
    ): List<T> {
        val range = filters.yearRange
        val minRating = filters.minRating
        val filtered = if (range == null && minRating == null && !filters.hideWatched) {
            items
        } else {
            items.filter { item ->
                (range == null || year(item)?.let { it in range } == true) &&
                    (minRating == null || (rating(item) ?: -1.0) >= minRating) &&
                    (!filters.hideWatched || !isWatched(item))
            }
        }
        return when (filters.sort) {
            DiscoverSort.CATALOG -> filtered
            DiscoverSort.RATING -> filtered.sortedWith(compareBy<T> { rating(it) == null }.thenByDescending { rating(it) ?: 0.0 })
            DiscoverSort.NEWEST -> filtered.sortedWith(compareBy<T> { year(it) == null }.thenByDescending { year(it) ?: 0 })
            DiscoverSort.TITLE -> filtered.sortedBy { titleSortKey(title(it)) }
        }
    }

    /** Round-robin merge: the first title of each page, then the second of each, and so on. */
    fun <T> interleave(pages: List<List<T>>): List<T> {
        val longest = pages.maxOfOrNull { it.size } ?: 0
        val merged = ArrayList<T>(pages.sumOf { it.size })
        for (index in 0 until longest) pages.forEach { page -> page.getOrNull(index)?.let(merged::add) }
        return merged
    }
}

/** A title from TMDB's discover endpoint. */
data class TmdbDiscoverTitle(
    val id: Int,
    val type: String,
    val title: String,
    val poster: String?,
    val year: Int?
)

class TmdbDiscover(
    private val http: HttpTransport,
    private val apiKey: () -> String?,
    private val baseUrl: String = TmdbCertifications.DEFAULT_BASE_URL
) {
    val isConfigured: Boolean get() = !apiKey().isNullOrBlank()

    /** Genres by media type and language; a failed read is not kept, so the next try asks again. */
    private val genreCache = HashMap<String, List<Pair<String, Int>>>()

    /** One discover page: its titles and whether TMDB has a later one. */
    data class Page(val titles: List<TmdbDiscoverTitle>, val hasMore: Boolean)

    /** The genres TMDB offers for [type] in [language], in its order (name to id); null when the read failed. */
    suspend fun genres(type: String, language: String): List<Pair<String, Int>>? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val mediaType = DiscoverRules.mediaType(type)
        val cacheKey = "$mediaType:$language"
        genreCache[cacheKey]?.let { return it }
        val body = runCatching {
            tmdbGet(http, baseUrl, key, "genre/$mediaType/list", "language=${TmdbCertifications.encode(language)}")
        }.getOrNull() ?: return null
        val genres = runCatching { json.decodeFromString(Genres.serializer(), body) }.getOrNull()?.genres
            ?.mapNotNull { genre -> genre.name?.trim()?.takeIf { it.isNotEmpty() }?.let { it to genre.id } }
            ?.distinctBy { it.first.lowercase() }
            ?: return null
        genreCache[cacheKey] = genres
        return genres
    }

    /**
     * Page [page] (from 1) of [type] with [genreId] and [filters]' year, rating and sort sent to
     * TMDB, in [language], as of [today] (`yyyy-MM-dd`). Null when it could not be read.
     */
    suspend fun page(type: String, genreId: Int?, filters: DiscoverFilters, page: Int, language: String, today: String): Page? {
        val key = apiKey()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val asked = page.coerceIn(1, DiscoverRules.TMDB_MAX_PAGE)
        val mediaType = DiscoverRules.mediaType(type)
        val tv = mediaType == "tv"
        val (from, to) = DiscoverRules.dateBounds(filters, today)
        val dateField = if (tv) "first_air_date" else "primary_release_date"
        val query = listOfNotNull(
            "language=${TmdbCertifications.encode(language)}",
            "page=$asked",
            "sort_by=${DiscoverRules.sortBy(filters.sort, type)}",
            "include_adult=false",
            from?.let { "$dateField.gte=$it" },
            to?.let { "$dateField.lte=$it" },
            DiscoverRules.minVotes(filters)?.let { "vote_count.gte=$it" },
            filters.minRating?.let { "vote_average.gte=$it" },
            genreId?.let { "with_genres=$it" }
        ).joinToString("&")
        val body = runCatching { tmdbGet(http, baseUrl, key, "discover/$mediaType", query) }.getOrNull() ?: return null
        val results = runCatching { json.decodeFromString(Results.serializer(), body) }.getOrNull() ?: return null
        val seriesType = if (tv) "series" else "movie"
        val titles = results.results.distinctBy { it.id }.mapNotNull { result ->
            val name = listOf(result.title, result.name, result.originalTitle, result.originalName).firstOrNull { !it.isNullOrBlank() }
                ?: return@mapNotNull null
            if (result.id <= 0) return@mapNotNull null
            TmdbDiscoverTitle(
                id = result.id,
                type = seriesType,
                title = name,
                poster = result.posterPath?.takeIf { it.isNotBlank() }?.let { TmdbPeople.IMAGE_BASE + "w500" + it }
                    ?: result.backdropPath?.takeIf { it.isNotBlank() }?.let { TmdbPeople.IMAGE_BASE + "w780" + it },
                year = (result.releaseDate ?: result.firstAirDate)?.take(4)?.toIntOrNull()
            )
        }
        val lastPage = minOf(results.totalPages ?: asked, DiscoverRules.TMDB_MAX_PAGE)
        return Page(titles, hasMore = asked < lastPage)
    }

    @Serializable
    internal data class Genres(val genres: List<Genre> = emptyList())

    @Serializable
    internal data class Genre(val id: Int = 0, val name: String? = null)

    @Serializable
    internal data class Results(
        val results: List<Result> = emptyList(),
        @SerialName("total_pages") val totalPages: Int? = null
    )

    @Serializable
    internal data class Result(
        val id: Int = 0,
        val title: String? = null,
        val name: String? = null,
        @SerialName("original_title") val originalTitle: String? = null,
        @SerialName("original_name") val originalName: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        @SerialName("release_date") val releaseDate: String? = null,
        @SerialName("first_air_date") val firstAirDate: String? = null
    )

    private companion object {
        val json = TmdbCertifications.json
    }
}

/** Whether Discover may ask TMDB: the profile's synced `tmdb_settings` TMDB switch, and its language. */
data class SyncedTmdbDiscover(val enabled: Boolean = false, val language: String = "en") {
    companion object {
        fun of(settings: kotlinx.serialization.json.JsonObject): SyncedTmdbDiscover {
            val feature = (settings["features"] as? kotlinx.serialization.json.JsonObject)?.get(SyncedTmdbTrailers.FEATURE)
                as? kotlinx.serialization.json.JsonObject
            fun value(key: String) = ((feature?.get(key) as? kotlinx.serialization.json.JsonObject)?.get("value")
                as? kotlinx.serialization.json.JsonPrimitive)
            val on = value("tmdb_enabled")?.let { it.content.toBooleanStrictOrNull() } ?: false
            val language = value("tmdb_language")?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: "en"
            return SyncedTmdbDiscover(on, language)
        }
    }
}
