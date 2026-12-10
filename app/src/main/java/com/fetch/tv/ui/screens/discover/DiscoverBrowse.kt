package com.fetch.tv.ui.screens.discover

import com.fetch.tv.domain.model.MetaPreview
import java.util.Locale

/**
 * Discover browses every addon catalog of the chosen type at once, or, for movies and series with
 * TMDB on, TMDB's discover endpoint (DiscoverTmdb.kt). This file holds the pure parts: which
 * catalogs to ask, how their pages merge, and the filters. Year, rating and sort are sent to TMDB,
 * which applies them to the whole catalog; addon catalogs only take a genre, so on them Discover
 * offers the genre and Hide watched alone rather than filters that could only cover a sample.
 *
 * See all still filters and sorts its one loaded row on the device with [applyDiscoverFilters].
 */

/** Order of the Discover grid (and of See all's row). */
enum class DiscoverSort {
    /** Catalog order: TMDB's popularity order, or each addon catalog's first title, then each one's second. */
    CATALOG,
    RATING,
    NEWEST,
    TITLE
}

/** An inclusive release-year range; a null bound is open. */
data class DiscoverYearRange(val from: Int?, val to: Int?) {
    operator fun contains(year: Int): Boolean =
        (from == null || year >= from) && (to == null || year <= to)
}

data class DiscoverFilters(
    val yearRange: DiscoverYearRange? = null,
    /** Lowest IMDb rating kept, or null for any rating (unrated titles included). */
    val minRating: Int? = null,
    val sort: DiscoverSort = DiscoverSort.CATALOG,
    /** Leaves out titles already watched (#857); on by default in Discover, off in See all. */
    val hideWatched: Boolean = false
) {
    val narrowsResults: Boolean
        get() = yearRange != null || minRating != null || hideWatched

    /** Whether the grid is re-ordered (Rating, Newest, Title) rather than in catalog order. */
    val sorted: Boolean
        get() = sort != DiscoverSort.CATALOG

    /** Year, rating or sort set: what Discover sends to TMDB rather than applies on the device. */
    val queriesSource: Boolean
        get() = yearRange != null || minRating != null || sorted

    /** Anything away from Discover's defaults ([DISCOVER_DEFAULT_FILTERS]), which the Reset chip clears (#857). */
    val anySet: Boolean
        get() = this != DISCOVER_DEFAULT_FILTERS

    /** Only what Discover applies to loaded titles on the device: Hide watched. */
    fun forDevice(): DiscoverFilters = DiscoverFilters(hideWatched = hideWatched)

    /** What a catalog that can't take year, rating or sort keeps of these filters. */
    fun supportedBy(filtersAtSource: Boolean): DiscoverFilters = if (filtersAtSource) this else forDevice()
}

/** Discover opens with watched titles left out: it is for finding something new. */
internal val DISCOVER_DEFAULT_FILTERS = DiscoverFilters(hideWatched = true)

/** What "Clear filters" sets when a filtered grid comes back empty: nothing narrowing it, Hide watched included. */
internal val DISCOVER_CLEARED_FILTERS = DiscoverFilters()

/** Rating thresholds offered by the Rating filter. */
internal val DISCOVER_RATING_THRESHOLDS: List<Int> = listOf(5, 6, 7, 8)

/** Decades offered by the Year filter, the current one first. Older titles share one "before" bucket. */
internal const val DISCOVER_DECADE_COUNT = 5

/**
 * The Year filter's ranges for [currentYear]: this year, the last [DISCOVER_DECADE_COUNT] decades,
 * then everything before them.
 */
internal fun discoverYearRanges(currentYear: Int): List<DiscoverYearRange> {
    val currentDecade = Math.floorDiv(currentYear, 10) * 10
    val decades = (0 until DISCOVER_DECADE_COUNT).map { index ->
        val start = currentDecade - index * 10
        DiscoverYearRange(from = start, to = start + 9)
    }
    val oldestDecade = currentDecade - (DISCOVER_DECADE_COUNT - 1) * 10
    return listOf(DiscoverYearRange(from = currentYear, to = currentYear)) +
        decades +
        DiscoverYearRange(from = null, to = oldestDecade - 1)
}

/** Identity used to merge and de-duplicate titles across catalogs. */
internal fun discoverItemKey(item: MetaPreview): String = com.fetch.tv.ui.components.browseItemKey(item.apiType, item.id)

private val YEAR_PATTERN = Regex("""(?<!\d)(1[89]\d{2}|2\d{3})(?!\d)""")

/** The first release year in `releaseInfo` ("2019", "2019–2022"), else in `released`. */
internal fun MetaPreview.discoverYear(): Int? =
    sequenceOf(releaseInfo, released)
        .mapNotNull { value -> value?.let { YEAR_PATTERN.find(it)?.value?.toIntOrNull() } }
        .firstOrNull()

/** Content types Discover can browse, movies and series first, then the rest as the addons list them. */
internal fun discoverTypes(catalogs: List<DiscoverCatalog>): List<String> {
    val types = catalogs.map { it.type }.distinct()
    val preferred = listOf("movie", "series").filter { it in types }
    return preferred + (types - preferred.toSet())
}

/** The type to open on: the one last browsed, else the current one, else movies, else the first. */
internal fun resolveDiscoverType(
    types: List<String>,
    preferredType: String?,
    currentType: String?
): String? =
    types.firstOrNull { it == preferredType }
        ?: types.firstOrNull { it == currentType }
        ?: types.firstOrNull()

/**
 * A genre option that means "no genre": some addons list "None" among their genres for an
 * unfiltered catalog. Shown as a genre it only repeats "All genres", so pickers leave it out.
 */
internal fun isNoGenreOption(genre: String): Boolean =
    genre.isBlank() || genre.trim().equals("none", ignoreCase = true)

/** The TMDB catalog Discover browses [type] through, or null when that type uses the addons' catalogs. */
internal fun discoverTmdbCatalog(catalogs: List<DiscoverCatalog>, type: String): DiscoverCatalog? =
    catalogs.firstOrNull { it.type == type && it.tmdb != null }

/** Whether [type] is browsed through TMDB, which takes year, rating and sort as well as genre. */
internal fun discoverFiltersAtSource(catalogs: List<DiscoverCatalog>, type: String): Boolean =
    discoverTmdbCatalog(catalogs, type) != null

/**
 * Every genre any catalog of [type] offers, de-duplicated ignoring case, first spelling kept. A
 * type browsed through TMDB offers TMDB's genres only, since only its catalog is asked.
 */
internal fun discoverGenres(catalogs: List<DiscoverCatalog>, type: String): List<String> =
    (discoverTmdbCatalog(catalogs, type)?.let(::listOf) ?: catalogs.filter { it.type == type && it.tmdb == null })
        .asSequence()
        .flatMap { it.genres.asSequence() }
        .filterNot(::isNoGenreOption)
        .distinctBy { it.trim().lowercase(Locale.ROOT) }
        .toList()

/**
 * The catalogs a Discover query asks. A type browsed through TMDB asks TMDB alone. Otherwise, with
 * a genre, only catalogs that list it. Without one, every catalog that can be browsed without a
 * genre; only when none of those exist do genre-required catalogs join, on their default genre.
 */
internal fun selectDiscoverSources(
    catalogs: List<DiscoverCatalog>,
    type: String,
    genre: String?
): List<DiscoverCatalog> {
    discoverTmdbCatalog(catalogs, type)?.let { tmdb ->
        return if (genre.isNullOrBlank() || tmdb.genres.any { it.equals(genre, ignoreCase = true) }) listOf(tmdb) else emptyList()
    }
    val ofType = catalogs.filter { it.type == type }
    if (!genre.isNullOrBlank()) {
        return ofType.filter { catalog -> catalog.genres.any { it.equals(genre, ignoreCase = true) } }
    }
    // A required catalog whose default is "None" is its unfiltered view: it belongs under
    // All genres, now that "None" isn't offered as a genre of its own.
    val browsable = ofType.filter { !it.genreRequired || it.defaultGenre?.let(::isNoGenreOption) == true }
    return browsable.ifEmpty { ofType.filter { it.defaultGenre != null } }
}

/** The genre value to send to [catalog]: its own spelling of [genre], else its required default. */
internal fun discoverGenreArg(catalog: DiscoverCatalog, genre: String?): String? {
    if (!genre.isNullOrBlank()) {
        return catalog.genres.firstOrNull { it.equals(genre, ignoreCase = true) } ?: genre
    }
    return catalog.defaultGenre.takeIf { catalog.genreRequired }
}

/** Round-robin merge: the first title of each page, then the second of each, and so on. */
internal fun interleaveDiscoverPages(pages: List<List<MetaPreview>>): List<MetaPreview> {
    val longest = pages.maxOfOrNull { it.size } ?: 0
    val merged = ArrayList<MetaPreview>(pages.sumOf { it.size })
    for (index in 0 until longest) {
        pages.forEach { page -> page.getOrNull(index)?.let(merged::add) }
    }
    return merged
}

/**
 * Appends one paging round (one page per catalog, in catalog order) to [existing]. Titles already
 * merged keep their place, so loading more never reorders what the catalog order already showed.
 */
internal fun appendDiscoverRound(
    existing: List<MetaPreview>,
    roundPages: List<List<MetaPreview>>
): List<MetaPreview> {
    val seen = existing.mapTo(HashSet(existing.size * 2)) { discoverItemKey(it) }
    val added = interleaveDiscoverPages(roundPages).filter { seen.add(discoverItemKey(it)) }
    return if (added.isEmpty()) existing else existing + added
}

/**
 * Applies the year and rating filters, then the sort. Titles without a year or rating drop out
 * only when that filter is set; sorts keep them, after the titles that have one. Sorts are stable,
 * so ties keep catalog order.
 */
internal fun applyDiscoverFilters(
    items: List<MetaPreview>,
    filters: DiscoverFilters,
    /** Whether a title is watched, for Hide watched (#857). */
    isWatched: (MetaPreview) -> Boolean = { false }
): List<MetaPreview> {
    val yearRange = filters.yearRange
    val minRating = filters.minRating
    val filtered = if (!filters.narrowsResults) {
        items
    } else {
        items.filter { item ->
            val yearOk = yearRange == null || item.discoverYear()?.let { it in yearRange } == true
            val rating = item.imdbRating
            val ratingOk = minRating == null || (rating ?: -1f) >= minRating
            val watchedOk = !filters.hideWatched || !isWatched(item)
            yearOk && ratingOk && watchedOk
        }
    }
    return when (filters.sort) {
        DiscoverSort.CATALOG -> filtered
        DiscoverSort.RATING -> filtered.sortedWith(
            compareBy<MetaPreview> { it.imdbRating == null }.thenByDescending { it.imdbRating ?: 0f }
        )
        DiscoverSort.NEWEST -> filtered.sortedWith(
            compareBy<MetaPreview> { it.discoverYear() == null }.thenByDescending { it.discoverYear() ?: 0 }
        )
        // Library's title order, articles dropped (#849).
        DiscoverSort.TITLE -> filtered.sortedWith(com.fetch.tv.ui.util.titleSortComparator<MetaPreview> { it.name })
    }
}

/** [DiscoverFilters] as stored per profile (#851). */
internal fun DiscoverFilters.toStored(): com.fetch.tv.data.local.StoredDiscoverFilters =
    com.fetch.tv.data.local.StoredDiscoverFilters(
        sort = sort.takeIf { it != DiscoverSort.CATALOG }?.name,
        minRating = minRating,
        yearRange = yearRange?.let { "${it.from ?: ""}..${it.to ?: ""}" },
        hideWatched = hideWatched
    )

/**
 * Stored filters back as [DiscoverFilters]; anything unreadable falls back to its default, and
 * Hide watched never stored falls back to Discover's default, on.
 */
internal fun com.fetch.tv.data.local.StoredDiscoverFilters.toDiscoverFilters(): DiscoverFilters {
    val range = yearRange?.split("..")?.takeIf { it.size == 2 }?.let { (from, to) ->
        DiscoverYearRange(from = from.toIntOrNull(), to = to.toIntOrNull())
            .takeIf { it.from != null || it.to != null }
    }
    return DiscoverFilters(
        yearRange = range,
        minRating = minRating?.takeIf { it in DISCOVER_RATING_THRESHOLDS },
        sort = DiscoverSort.entries.firstOrNull { it.name == sort } ?: DiscoverSort.CATALOG,
        hideWatched = hideWatched ?: DISCOVER_DEFAULT_FILTERS.hideWatched
    )
}

/*
 * Shelves above the grid (#858). With no genre, year, rating or sort set, Discover opens on the
 * Trending row and the genre tiles, then the full grid under an "All movies" heading. Setting one
 * of those hides them; Hide watched, on by default, doesn't.
 */

/** How many titles a Discover shelf holds. */
internal const val DISCOVER_SHELF_SIZE = 20

/** Catalog ids or names that read as popular right now; Cinemeta's is id "top", name "Popular". */
private val TRENDING_CATALOG_PATTERN = Regex("""(?i)trending|popular|\btop\b|\bhot\b""")

/** Whether the shelves show: no genre, and nothing narrowing or re-ordering the grid but Hide watched. */
internal fun discoverShowsShelves(filters: DiscoverFilters, genre: String?): Boolean =
    genre.isNullOrBlank() && !filters.queriesSource

/**
 * Whether Discover shows its shelves now: with no genre or filter set, over the grid, and over an
 * error or empty state too (#906), where Trending and Genres may have loaded though the grid
 * didn't. Not while the grid loads, and not with no catalogs at all.
 */
internal fun discoverShelvesAllowed(state: DiscoverUiState): Boolean {
    if (!discoverShowsShelves(state.filters, state.selectedGenre)) return false
    if (state.results.isNotEmpty()) return true
    return state.initialized && !state.loading && !state.loadingMore && state.catalogs.isNotEmpty()
}

/**
 * The catalog the Trending shelf reads: the first addon catalog of [type] whose id or name says it
 * is popular or trending and that can be browsed without a genre. Null when no addon has one.
 */
internal fun discoverTrendingCatalog(catalogs: List<DiscoverCatalog>, type: String): DiscoverCatalog? =
    catalogs.firstOrNull { catalog ->
        catalog.type == type &&
            catalog.tmdb == null &&
            !catalog.genreRequired &&
            (TRENDING_CATALOG_PATTERN.containsMatchIn(catalog.catalogId) ||
                TRENDING_CATALOG_PATTERN.containsMatchIn(catalog.catalogName))
    }
