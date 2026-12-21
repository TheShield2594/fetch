package com.fetch.tv.kit

import com.fetch.tv.domain.model.CatalogRow as AddonRow
import com.fetch.tv.domain.search.SearchHistory
import com.fetch.tv.domain.search.SearchTypeFilter
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * One search's answers, as every addon catalog that takes a search gave them, for
 * [FetchKit.arrangeSearch] to merge (as the Android TV's Search shows them) under each filter
 * without asking again. [hasLibrary]: the profile has saved titles, so "In my library" is offered.
 */
class SearchResultsSummary internal constructor(
    val query: String,
    internal val rows: List<AddonRow>,
    internal val libraryKeys: Set<String>,
    /** How many catalogs were asked: none means no installed addon can search. */
    val catalogsAsked: Int
) {
    val hasLibrary: Boolean get() = libraryKeys.isNotEmpty()

    /** Whether any catalog found anything. */
    val isEmpty: Boolean get() = rows.all { it.items.isEmpty() }
}

/**
 * Search's results under one filter: the [topResult] (the best match, with the addons that
 * found it in [topSources]), one row per type ([rows], movies, then shows, then other types),
 * and the [filters] worth offering ([SearchFilters]) for the results unfiltered.
 */
class SearchArrangement(
    val topResult: MetaSummary?,
    val topSources: List<String>,
    val rows: List<CatalogRow>,
    val filters: List<String>
)

/** Search's type filters, as the Android TV's `SearchTypeFilter`. */
object SearchFilters {
    const val ALL = "all"
    const val MOVIES = "movies"
    const val SERIES = "series"
    const val IN_LIBRARY = "library"

    internal fun of(key: String): SearchTypeFilter = when (key) {
        MOVIES -> SearchTypeFilter.MOVIES
        SERIES -> SearchTypeFilter.SERIES
        IN_LIBRARY -> SearchTypeFilter.IN_LIBRARY
        else -> SearchTypeFilter.ALL
    }

    internal fun keyOf(filter: SearchTypeFilter): String = when (filter) {
        SearchTypeFilter.MOVIES -> MOVIES
        SearchTypeFilter.SERIES -> SERIES
        SearchTypeFilter.IN_LIBRARY -> IN_LIBRARY
        SearchTypeFilter.ALL -> ALL
    }
}

/**
 * A person TMDB finds for a search, for Search's People row: [knownFor] their best-known titles
 * ("Inception, Interstellar"), and [preferCrew] when they are known for work behind the camera,
 * which their cast page then shows first.
 */
class PersonHitSummary(val tmdbId: Int, val name: String, val photo: String?, val knownFor: String?, val preferCrew: Boolean)

/**
 * The open profile's recent searches on this Apple TV, newest first ([SearchHistory]), kept in
 * its folder as a JSON list, as the Android TV keeps them per profile on the device.
 */
internal object SearchHistoryFile {
    const val FILE = "search_history.json"

    private val codec = ListSerializer(String.serializer())

    fun decode(text: String?): List<String> =
        text?.let { runCatching { SearchHistory.normalize(Json.decodeFromString(codec, it)) }.getOrNull() }.orEmpty()

    fun encode(searches: List<String>): String? = searches.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(codec, it) }
}

/** The name of a merged row of [typeKey] ("movie", "series", another addon type), in English for `tr`. */
internal fun searchRowTitle(typeKey: String): String = when (typeKey) {
    "movie" -> "Movies"
    "series" -> "Series"
    "other" -> "Other"
    else -> com.fetch.tv.domain.search.addonTypeDisplayName(typeKey)
}

/** Which of a person's credits their cast page shows first ([FetchKit.personPage]). */
object PersonCredits {
    /** By what they are known for: crew work for a director or writer, else their acting. */
    const val AUTO = "auto"
    const val CREW = "crew"
    const val CAST = "cast"
}

/** A cast page card's caption: the year and their role ("2010 · Director, Writer"). */
internal fun personCreditCaption(year: Int?, role: String?): String? =
    listOfNotNull(year?.toString(), role?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty { null }
