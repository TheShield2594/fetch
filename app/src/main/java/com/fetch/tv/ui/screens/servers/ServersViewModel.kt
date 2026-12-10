package com.fetch.tv.ui.screens.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.ServerLibraryRef
import com.fetch.tv.data.mediaserver.ServerRepository
import com.fetch.tv.data.mediaserver.ServersUiState
import com.fetch.tv.data.mediaserver.serverFailure
import com.fetch.tv.domain.model.CatalogRow
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ServerShelf(
    val key: String,
    val title: String,
    val row: CatalogRow? = null,
    val failure: ServerFailure? = null
)

@HiltViewModel
/**
 * The Servers page: one shelf per media-server library the user picked. It was a Library tab
 * until the Library kept to the user's own titles; browsing a server's catalog is its own job.
 */
class ServersViewModel @Inject constructor(
    private val serverCatalog: ServerCatalog,
    repository: ServerRepository,
    private val parentalControls: com.fetch.tv.core.parental.ParentalControls,
    watchProgressRepository: com.fetch.tv.domain.repository.WatchProgressRepository,
    watchedSeriesStateHolder: com.fetch.tv.data.local.WatchedSeriesStateHolder,
    metaRepository: com.fetch.tv.domain.repository.MetaRepository,
    layoutPreferences: com.fetch.tv.data.local.LayoutPreferenceDataStore,
    val posterOptions: com.fetch.tv.ui.components.posteroptions.PosterOptionsController
) : ViewModel() {
    init {
        posterOptions.bind(viewModelScope)
    }

    private val metaPrefetcher = com.fetch.tv.ui.components.FocusMetaPrefetcher(viewModelScope, metaRepository, watchProgressRepository)

    val watchedMovieIds: StateFlow<Set<String>> = watchProgressRepository.observeWatchedMovieIds()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())
    val watchedSeriesIds: StateFlow<Set<String>> = watchedSeriesStateHolder.fullyWatchedSeriesIds

    /** The card size and corners set in Layout, as the other browse pages use. */
    val cardWidthDp: StateFlow<Int> = layoutPreferences.posterCardWidthDp
        .stateIn(viewModelScope, SharingStarted.Eagerly, 126)
    val cardCornerRadiusDp: StateFlow<Int> = layoutPreferences.posterCardCornerRadiusDp
        .stateIn(viewModelScope, SharingStarted.Eagerly, com.fetch.tv.domain.model.THEME_CARD_CORNER_RADIUS)

    /** The backdrop already cached for a title, handed to the detail page as Library does (#847). */
    fun cachedBackdrop(id: String, type: String): String? = metaPrefetcher.cachedBackdrop(id, type)

    val servers: StateFlow<ServersUiState> = repository.uiState
    private val _shelves = MutableStateFlow<List<ServerShelf>?>(null)
    // Titles above the active profile's limit, or hidden from it, are left out of each shelf.
    val shelves: StateFlow<List<ServerShelf>?> = com.fetch.tv.core.util.derivedStateFlow(_shelves, parentalControls.filterRevision) { shelves, _ ->
        if (shelves == null || !parentalControls.filtersContent()) {
            shelves
        } else {
            shelves.map { shelf -> shelf.copy(row = shelf.row?.let(parentalControls::filterRow)) }
        }
    }
    private var loadJob: Job? = null
    private var loadedRevision: Int? = null
    var focusedShelfKey: String? = null
        private set
    val focusedIndexes = mutableMapOf<String, Int>()

    fun onItemFocused(shelfKey: String, index: Int) {
        focusedShelfKey = shelfKey
        focusedIndexes[shelfKey] = index
    }

    fun load() {
        val revision = servers.value.revision
        if (loadedRevision == revision && _shelves.value != null) return
        loadedRevision = revision
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _shelves.value = coroutineScope {
                serverCatalog.libraries().map { ref -> async { shelf(ref) } }.awaitAll()
            }
        }
    }

    /** Loads every shelf again even though the server list hasn't changed, for Retry. */
    fun reload() {
        loadedRevision = null
        load()
    }

    private suspend fun shelf(ref: ServerLibraryRef): ServerShelf {
        val key = "${ref.connection.id}:${ref.library.id}"
        return try {
            ServerShelf(key, ref.title, row = serverCatalog.row(ref.connection.id, ref.library.id))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            ServerShelf(key, ref.title, failure = error.serverFailure())
        }
    }
}
