package com.fetch.desktop.search

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.tv.data.tmdb.TmdbPersonHit
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.search.SERVER_BASE_URL_PREFIX
import com.fetch.tv.domain.search.SearchResultMerger
import com.fetch.tv.domain.search.SearchTypeFilter
import com.fetch.tv.domain.search.availableTypeFilters
import com.fetch.tv.domain.search.isLibraryItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One place a search asks: an addon's catalog, or a media server's library. [row] is its empty answer. */
class SearchSource(val row: CatalogRow, val ask: suspend (query: String) -> List<MetaPreview>) {
    val key: String get() = listOf(row.addonBaseUrl, row.rawType, row.catalogId).joinToString("\n")

    companion object {
        fun addon(addon: Addon, catalog: CatalogDescriptor, ask: suspend (String) -> List<MetaPreview>) = SearchSource(
            CatalogRow(
                addonId = addon.id, addonName = addon.displayName, addonBaseUrl = addon.baseUrl,
                catalogId = catalog.id, catalogName = catalog.name, type = catalog.type, rawType = catalog.apiType,
                items = emptyList(), hasMore = false
            ),
            ask
        )

        /** Library [libraryId] of server [accountId], marked as a server's so the merger shows its copy of a title. */
        fun server(accountId: String, label: String, libraryId: String, libraryName: String, type: String, ask: suspend (String) -> List<MetaPreview>) = SearchSource(
            CatalogRow(
                addonId = SERVER_ID, addonName = label, addonBaseUrl = SERVER_BASE_URL_PREFIX + accountId,
                catalogId = "$accountId|$libraryId", catalogName = libraryName, type = ContentType.fromString(type), rawType = type,
                items = emptyList(), hasMore = false
            ),
            ask
        )

        private const val SERVER_ID = "media-server"
    }
}

/** What Search shows: the best match and who has it, a row per type, and the filters worth offering. */
data class SearchResults(
    val top: MetaPreview? = null,
    val topSources: List<String> = emptyList(),
    val rows: List<CatalogRow> = emptyList(),
    val filters: List<SearchTypeFilter> = listOf(SearchTypeFilter.ALL),
    /** The filter applied: the chosen one while these results offer it, else all of them. */
    val filter: SearchTypeFilter = SearchTypeFilter.ALL
)

/**
 * Merges [answers] (in the order their sources are listed) as the TVs' Search does: each title
 * once, whichever addons and servers returned it, best match first ([SearchResultMerger]).
 * [shown] drops what this profile may not see before anything is ranked.
 */
fun mergeSearch(
    answers: List<CatalogRow>,
    query: String,
    wanted: SearchTypeFilter = SearchTypeFilter.ALL,
    libraryIds: Set<String> = emptySet(),
    shown: (MetaPreview) -> Boolean = { true }
): SearchResults {
    val rows = answers.map { row -> row.copy(items = row.items.filter(shown)) }
    val all = SearchResultMerger.merge(rows, query)
    val filters = availableTypeFilters(all.rows.mapTo(HashSet()) { it.catalogId }, hasLibrary = libraryIds.isNotEmpty())
    val filter = wanted.takeIf { it in filters } ?: SearchTypeFilter.ALL
    val merged = if (filter == SearchTypeFilter.ALL) all
    else SearchResultMerger.merge(rows, query, filter, isInLibrary = { isLibraryItem(it, libraryIds) })
    return SearchResults(
        top = merged.topResult?.item?.withoutServerSource(),
        topSources = merged.topResult?.addonNames.orEmpty().filter { it.isNotBlank() }.distinct(),
        rows = merged.rows.map { row -> row.copy(items = row.items.map { it.withoutServerSource() }) },
        filters = filters,
        filter = filter
    )
}

/** A server is no addon to ask for details, and its address here means nothing in a library synced to other devices. */
private fun MetaPreview.withoutServerSource() =
    if (sourceAddonBaseUrl?.startsWith(SERVER_BASE_URL_PREFIX) == true) copy(sourceAddonBaseUrl = null) else this

/**
 * The Search page: what is typed, asked of every addon catalog and media server library that can
 * search at once, and of TMDB for people. Answers join the merged results as they come; one that
 * fails or takes too long adds nothing.
 */
class SearchState(
    private val scope: CoroutineScope,
    private val sources: () -> List<SearchSource>,
    /** People by name; empty without TMDB. */
    private val askPeople: suspend (query: String) -> List<TmdbPersonHit>,
    /** The keys of the profile's saved titles, for "In my library". */
    private val libraryIds: () -> Set<String>,
    private val shown: (MetaPreview) -> Boolean
) {
    var query by mutableStateOf("")
        private set
    var filter by mutableStateOf(SearchTypeFilter.ALL)
    var people: List<TmdbPersonHit> by mutableStateOf(emptyList())
        private set
    /** Something is still being asked (or is about to be, once typing pauses). */
    var searching by mutableStateOf(false)
        private set
    /** Every addon and server asked failed: not the same as finding nothing. */
    var failed by mutableStateOf(false)
        private set

    private val answers = mutableStateListOf<CatalogRow>()
    private var answered by mutableStateOf("")
    private var job: Job? = null

    /** The sources the last search asked. */
    private var asked: List<String> = emptyList()

    /** What to show now. Merges afresh on each read, so read it once per composition. */
    val results: SearchResults get() = mergeSearch(answers, answered, filter, libraryIds(), shown)

    /** Whether anything installed or connected can search. */
    val canSearch: Boolean get() = sources().isNotEmpty()

    /** Searches for [text] once typing pauses for [DEBOUNCE_MS]. */
    fun search(text: String) {
        query = text
        job?.cancel()
        val wanted = text.trim()
        if (wanted.length < MIN_LENGTH) {
            clear()
            searching = false
            return
        }
        searching = true
        job = scope.launch {
            delay(DEBOUNCE_MS)
            clear()
            answered = wanted
            val sources = sources()
            asked = sources.map { it.key }
            // In the sources' own order whatever answers first, as the merger ranks by it last.
            answers.addAll(sources.map { it.row })
            // Each source reports for itself: a shared count can miss one when two answer at once.
            val succeeded = coroutineScope {
                launch { people = answer { askPeople(wanted) }.orEmpty() }
                sources.mapIndexed { index, source ->
                    async {
                        val items = answer { source.ask(wanted) }
                        if (items != null) answers[index] = source.row.copy(items = items)
                        items != null
                    }
                }.awaitAll()
            }
            failed = sources.isNotEmpty() && succeeded.none { it }
            searching = false
        }
    }

    /** Asks again when what can be searched is no longer what was: a server or addon gone takes its results along. */
    fun sourcesChanged() {
        if (query.trim().length >= MIN_LENGTH && sources().map { it.key } != asked) search(query)
    }

    private fun clear() {
        answers.clear()
        people = emptyList()
        failed = false
    }

    /** What [ask] found; null when it failed or took too long. */
    private suspend fun <T> answer(ask: suspend () -> T): T? = try {
        withTimeoutOrNull(ANSWER_TIMEOUT_MS) { ask() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val MIN_LENGTH = 2
        const val DEBOUNCE_MS = 350L
        private const val ANSWER_TIMEOUT_MS = 20_000L
    }
}
