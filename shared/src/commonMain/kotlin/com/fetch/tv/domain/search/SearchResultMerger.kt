package com.fetch.tv.domain.search

import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.core.util.normalizeNfd
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.MetaPreview

/**
 * Search results merged across addons (roadmap D3): every catalog's answer folded into one list
 * per type, each title once, best match first. The Android TV's `SearchResultMerger`, platform
 * free, for the Apple TV's Search (the Android TV keeps its own copy for now).
 */
data class MergedSearchResults(
    /** One row per type (movies, then series, then anything else), each ranked. */
    val rows: List<CatalogRow> = emptyList(),
    /** The best match across every type, or null with no results. */
    val topResult: MergedSearchResult? = null
) {
    val isEmpty: Boolean get() = rows.isEmpty()
}

/** One merged title: the copy shown and the addons that returned it. */
data class MergedSearchResult(
    val item: MetaPreview,
    /** Display names of the addons that returned it, in the order they answered. */
    val addonNames: List<String>
)

/** The type filters offered above merged results. */
enum class SearchTypeFilter {
    ALL,
    MOVIES,
    SERIES,
    /** Only titles already saved to the library. */
    IN_LIBRARY
}

/** The base URL of a media server's search row (the Android TV's `ServerCatalog`'s prefix). */
const val SERVER_BASE_URL_PREFIX = "fetch-server://"

/** Synthetic addon id of a merged row; its items carry their own addon in `sourceAddonBaseUrl`. */
const val MERGED_ROW_ADDON_ID = "__merged"

object SearchResultMerger {

    private const val PLACEHOLDER_PREFIX = "__placeholder_"
    private val IMDB_ID = Regex("""tt\d{5,}""")
    private val TMDB_ID = Regex("""^tmdb[:_](?:(?:movie|tv|series)[:_])?(\d+)$""", RegexOption.IGNORE_CASE)
    /** Runs of digits: a year is the first run of exactly four. */
    private val DIGITS = Regex("""\d+""")
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val DIACRITICS = Regex("""\p{Mn}+""")
    private val LEADING_ARTICLE = Regex("""^(the|a|an) """)

    /**
     * Merges [rows] (in addon order) into ranked per-type rows. [rowTitle] names a type's row.
     * [isInLibrary] and [filter] narrow the result; the top result is chosen after filtering.
     *
     * Media-server rows ([isServerRow]) fold in on the same keys. A server title's own id names
     * the server item, so its IMDb and TMDB ids come from [externalIds]. When a server has a
     * title, the server's copy is the one shown and opened, so it plays from the server.
     */
    fun merge(
        rows: List<CatalogRow>,
        query: String,
        filter: SearchTypeFilter = SearchTypeFilter.ALL,
        isInLibrary: (MetaPreview) -> Boolean = { false },
        rowTitle: (String) -> String = { it },
        isServerRow: (CatalogRow) -> Boolean = { it.addonBaseUrl.startsWith(SERVER_BASE_URL_PREFIX) },
        externalIds: (MetaPreview) -> TrackingExternalIds? = { null }
    ): MergedSearchResults {
        val groups = group(rows, isServerRow, externalIds)
        if (groups.isEmpty()) return MergedSearchResults()
        val normalizedQuery = normalizeTitle(query)
        val ranked = groups
            .filter { group -> matchesFilter(group, filter, isInLibrary) }
            // Normalising a title is the costly part, so each group's tier is worked out once.
            .onEach { group -> group.matchTier = matchTier(normalizeTitle(group.item.name), normalizedQuery) }
            .sortedWith(RANK_COMPARATOR)
        if (ranked.isEmpty()) return MergedSearchResults()

        val byType = LinkedHashMap<String, MutableList<Group>>()
        typeOrder(ranked).forEach { byType[it] = mutableListOf() }
        ranked.forEach { group -> byType.getValue(group.typeKey) += group }

        val mergedRows = byType.mapNotNull { (typeKey, typeGroups) ->
            if (typeGroups.isEmpty()) return@mapNotNull null
            val sample = typeGroups.first().item
            CatalogRow(
                addonId = MERGED_ROW_ADDON_ID,
                addonName = "",
                addonBaseUrl = "",
                catalogId = typeKey,
                catalogName = rowTitle(typeKey),
                type = sample.type,
                rawType = typeKey,
                items = typeGroups.map(Group::displayItem),
                isLoading = false,
                hasMore = false
            )
        }
        val top = ranked.first()
        return MergedSearchResults(
            rows = mergedRows,
            topResult = MergedSearchResult(top.displayItem(), top.addonNames)
        )
    }

    /**
     * The key a title is merged on: its IMDb id, else its TMDB id, else null (the title-and-year
     * fallback in [group] takes over).
     */
    fun idKey(item: MetaPreview, externalIds: TrackingExternalIds? = null): String? =
        idKeys(item, externalIds).firstOrNull()

    /**
     * Every id a title is known by: its IMDb key, then its TMDB key. Merging matches on any one
     * of them, so a server title known by both ids meets an addon title known by either.
     */
    fun idKeys(item: MetaPreview, externalIds: TrackingExternalIds? = null): List<String> {
        val imdb = sequenceOf(item.imdbId, item.id, externalIds?.imdb)
            .firstNotNullOfOrNull { value -> value?.let(IMDB_ID::find) }
            ?.let { "imdb:${it.value}" }
        val tmdb = TMDB_ID.find(item.id.trim())?.groupValues?.get(1)
            ?: externalIds?.tmdb?.toString()
        return listOfNotNull(imdb, tmdb?.let { "tmdb:${typeKey(item)}:$it" })
    }

    /** Type, normalised title and release year: the fallback dedupe key. */
    fun titleYearKey(item: MetaPreview): String? {
        val title = normalizeTitle(item.name)
        if (title.isBlank()) return null
        val year = releaseYear(item)
        return "${typeKey(item)}|$title|${year.orEmpty()}"
    }

    fun normalizeTitle(raw: String): String {
        val decomposed = normalizeNfd(raw).replace(DIACRITICS, "")
        return decomposed.lowercase().replace("&", " and ").replace(NON_WORD, " ").trim()
    }

    /**
     * "movie", "series", or the addon's own type for anything else. Stremio's "tv" is live TV
     * channels, not shows, so it keeps a row of its own.
     */
    fun typeKey(item: MetaPreview): String = item.apiType.trim().lowercase().ifBlank { "other" }

    private fun releaseYear(item: MetaPreview): String? =
        sequenceOf(item.releaseInfo, item.released).firstNotNullOfOrNull { value ->
            value?.let { text -> DIGITS.findAll(text).firstOrNull { it.value.length == 4 }?.value }
        }

    private class Group(
        val typeKey: String,
        var item: MetaPreview,
        val firstRow: Int,
        var bestIndex: Int
    ) {
        val idKeys = LinkedHashSet<String>()
        /** Every copy merged in, so "In my library" matches whichever copy is saved. */
        val members = mutableListOf<MetaPreview>()
        var matchTier = 0
        var sourceUrl: String? = null
        /** The shown copy is a media server's, which nothing else replaces. */
        var fromServer = false
        val addonNames = mutableListOf<String>()
        val addonUrls = LinkedHashSet<String>()

        fun displayItem(): MetaPreview =
            if (item.sourceAddonBaseUrl == null && sourceUrl != null) item.copy(sourceAddonBaseUrl = sourceUrl) else item
    }

    private fun group(
        rows: List<CatalogRow>,
        isServerRow: (CatalogRow) -> Boolean,
        externalIds: (MetaPreview) -> TrackingExternalIds?
    ): List<Group> {
        val groups = mutableListOf<Group>()
        val byId = HashMap<String, Group>()
        val byTitleYear = HashMap<String, Group>()
        rows.forEachIndexed { rowIndex, row ->
            val serverRow = isServerRow(row)
            row.items.forEachIndexed { itemIndex, item ->
                if (item.id.startsWith(PLACEHOLDER_PREFIX) || item.id.isBlank()) return@forEachIndexed
                val idKeys = idKeys(item, if (serverRow) externalIds(item) else null)
                val titleYear = titleYearKey(item)
                val existing = idKeys.firstNotNullOfOrNull(byId::get)
                    ?: titleYear?.let(byTitleYear::get)?.takeIf { candidate ->
                        // Two different ids with the same title and year (a remake in the same
                        // year) stay apart; the fallback only joins a title to one without an id.
                        idKeys.isEmpty() || candidate.idKeys.isEmpty()
                    }
                val group = existing ?: Group(
                    typeKey = typeKey(item),
                    item = item,
                    firstRow = rowIndex,
                    bestIndex = itemIndex
                ).also { created ->
                    groups.add(created)
                    if (serverRow) {
                        created.fromServer = true
                        created.sourceUrl = row.addonBaseUrl.takeIf { it.isNotBlank() }
                    }
                }
                if (existing != null) {
                    group.bestIndex = minOf(group.bestIndex, itemIndex)
                    when {
                        // The server has this title: show and open its copy, keeping any artwork
                        // an addon had that the server lacks.
                        serverRow && !group.fromServer -> {
                            val addonCopy = group.item
                            group.item = item.copy(
                                poster = item.poster?.takeIf { it.isNotBlank() } ?: addonCopy.poster,
                                background = item.background?.takeIf { it.isNotBlank() } ?: addonCopy.background,
                                imdbId = item.imdbId ?: addonCopy.imdbId
                            )
                            group.fromServer = true
                            group.sourceUrl = row.addonBaseUrl.takeIf { it.isNotBlank() } ?: group.sourceUrl
                        }
                        group.fromServer -> {
                            if (group.item.poster.isNullOrBlank() && !item.poster.isNullOrBlank()) {
                                group.item = group.item.copy(poster = item.poster)
                            }
                        }
                        // Keep the richest copy on screen: one with artwork beats one without.
                        group.item.poster.isNullOrBlank() && !item.poster.isNullOrBlank() -> group.item = item
                    }
                }
                if (group.addonUrls.add(row.addonBaseUrl.ifBlank { row.addonId })) {
                    group.addonNames += row.addonName
                }
                if (group.sourceUrl == null && row.addonBaseUrl.isNotBlank() && row.addonId != MERGED_ROW_ADDON_ID) {
                    group.sourceUrl = row.addonBaseUrl
                }
                group.members += item
                group.idKeys += idKeys
                idKeys.forEach { if (it !in byId) byId[it] = group }
                titleYear?.let { if (it !in byTitleYear) byTitleYear[it] = group }
            }
        }
        return groups
    }

    private fun matchesFilter(group: Group, filter: SearchTypeFilter, isInLibrary: (MetaPreview) -> Boolean) =
        when (filter) {
            SearchTypeFilter.ALL -> true
            SearchTypeFilter.MOVIES -> group.typeKey == "movie"
            SearchTypeFilter.SERIES -> group.typeKey == "series"
            SearchTypeFilter.IN_LIBRARY -> group.members.any(isInLibrary)
        }

    /**
     * Best match first: how closely the title matches the query, then how many addons returned it
     * (agreement is a strong signal that it's the well-known title), then where the addons put it,
     * then the order the addons answered in.
     */
    private val RANK_COMPARATOR: Comparator<Group> =
        compareBy<Group> { it.matchTier }
            .thenByDescending { it.addonUrls.size }
            .thenBy { it.bestIndex }
            .thenBy { it.firstRow }

    /** 0 exact, 1 exact without a leading article, 2 prefix, 3 a word starts with it, 4 contains, 5 none. */
    internal fun matchTier(title: String, query: String): Int {
        if (query.isBlank()) return 5
        return when {
            title == query -> 0
            title.replace(LEADING_ARTICLE, "") == query.replace(LEADING_ARTICLE, "") -> 1
            title.startsWith(query) -> 2
            " $title".contains(" $query") -> 3
            title.contains(query) -> 4
            else -> 5
        }
    }

    private fun typeOrder(groups: List<Group>): List<String> {
        val present = groups.mapTo(LinkedHashSet()) { it.typeKey }
        val ordered = mutableListOf<String>()
        if ("movie" in present) ordered += "movie"
        if ("series" in present) ordered += "series"
        present.filterTo(ordered) { it != "movie" && it != "series" }
        return ordered
    }

}

/** A library title's ids, as [libraryIdSet] reads them. */
data class LibraryIds(
    val id: String,
    val type: String,
    val imdbId: String? = null,
    val tmdbId: Int? = null
)

/**
 * The keys a library is matched on: each saved id as stored, plus its IMDb and TMDB ids in the
 * form [SearchResultMerger.idKey] gives, so a title an addon returns under another id scheme still
 * shows as saved. TMDB ids are per type, as a movie and a show can share a number.
 */
fun libraryIdSet(entries: Collection<LibraryIds>): Set<String> = buildSet {
    entries.forEach { entry ->
        val trimmed = entry.id.trim()
        val type = entry.type.trim().lowercase()
        // Raw ids are per type: "tmdb:603" names a movie and a show alike.
        if (trimmed.isNotEmpty()) add("$type|$trimmed")
        sequenceOf(entry.imdbId, trimmed).firstNotNullOfOrNull { value -> value?.let(LIBRARY_IMDB_ID::find) }
            ?.let { add("imdb:${it.value}") }
        entry.tmdbId?.let { add("tmdb:$type:$it") }
        LIBRARY_TMDB_ID.find(trimmed)?.let { add("tmdb:$type:${it.groupValues[1]}") }
    }
}

/** How a type is named when no string resource covers it ("tv" reads "TV", "anime" "Anime"). */
fun addonTypeDisplayName(typeKey: String): String =
    if (typeKey.length <= 2) typeKey.uppercase() else typeKey.replaceFirstChar { it.titlecase() }

/** Whether [item] is in the library whose keys are [libraryIds] (see [libraryIdSet]). */
fun isLibraryItem(item: MetaPreview, libraryIds: Set<String>): Boolean {
    if (libraryIds.isEmpty()) return false
    if ("${SearchResultMerger.typeKey(item)}|${item.id.trim()}" in libraryIds) return true
    val key = SearchResultMerger.idKey(item) ?: return false
    return key in libraryIds
}

private val LIBRARY_IMDB_ID = Regex("""tt\d{5,}""")
private val LIBRARY_TMDB_ID = Regex("""^tmdb[:_](?:(?:movie|tv|series)[:_])?(\d+)$""", RegexOption.IGNORE_CASE)

/**
 * The type filters worth offering over merged results: All, Movies and Series (each only when
 * that type is among [typeKeys]) and In my library (when the library [hasLibrary] anything).
 */
fun availableTypeFilters(typeKeys: Set<String>, hasLibrary: Boolean): List<SearchTypeFilter> =
    buildList {
        add(SearchTypeFilter.ALL)
        if ("movie" in typeKeys) add(SearchTypeFilter.MOVIES)
        if ("series" in typeKeys) add(SearchTypeFilter.SERIES)
        if (hasLibrary) add(SearchTypeFilter.IN_LIBRARY)
    }
