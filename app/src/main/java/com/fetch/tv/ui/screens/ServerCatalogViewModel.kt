package com.fetch.tv.ui.screens

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.data.mediaserver.ServerException
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.mediaserver.ServerFailure
import com.fetch.tv.data.mediaserver.serverFailure
import com.fetch.tv.domain.model.CatalogRow
import com.fetch.tv.domain.model.mergeCatalogPage
import com.fetch.tv.domain.model.nextCatalogSkip
import com.fetch.tv.data.mediaserver.messageRes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class ServerCatalogViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val serverCatalog: ServerCatalog,
    @ApplicationContext private val context: Context
) : ViewModel() {
    private val collection = ServerItemRef.parse(savedStateHandle.get<String>("itemId"))
    private val connectionId = savedStateHandle.get<String>("addonId")?.let(ServerCatalog::connectionIdFromAddonId)
    private val catalogId = savedStateHandle.get<String>("catalogId")
    // A failed first load is an Error, so the screen says why and offers Retry rather than
    // showing the catalog as empty. Page loads after the first live on the row itself
    // (CatalogRow.isLoading), since the grid stays up while they run.
    private val _state = MutableStateFlow<ScreenState<CatalogRow>>(ScreenState.Loading)
    val state: StateFlow<ScreenState<CatalogRow>> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var loadMoreJob: Job? = null
    /** When the last page request failed; further requests wait [LOAD_MORE_RETRY_DELAY_MS]. */
    private var loadMoreFailedAtMs: Long = 0L

    init {
        reload()
    }

    /** Runs the first-page load again, for Retry after a failure. */
    fun reload() {
        loadJob?.cancel()
        // A page request from before the reload would merge into the new first page.
        loadMoreJob?.cancel()
        loadMoreJob = null
        loadMoreFailedAtMs = 0L
        _state.update { current ->
            if (current is ScreenState.Content) current.copy(refreshing = true) else ScreenState.Loading
        }
        loadJob = viewModelScope.launch {
            _state.value = try {
                ScreenState.Content(
                    when {
                        collection != null -> serverCatalog.collectionRow(collection)
                        connectionId != null && catalogId != null -> serverCatalog.row(connectionId, catalogId)
                        else -> throw ServerException(ServerFailure.NOT_FOUND)
                    }
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ScreenState.Error(context.getString(error.serverFailure().messageRes()))
            }
        }
    }

    fun loadMore() {
        val current = _state.value.contentOrNull ?: return
        if (current.isLoading || !current.hasMore) return
        // After a failed page, the grid's end keeps asking; space the retries out.
        if (android.os.SystemClock.elapsedRealtime() - loadMoreFailedAtMs < LOAD_MORE_RETRY_DELAY_MS) return
        updateRow { it.copy(isLoading = true) }
        loadMoreJob = viewModelScope.launch {
            try {
                val page = serverCatalog.page(current, current.nextCatalogSkip())
                updateRow { row -> row.mergeCatalogPage(page).copy(isLoading = false) }
            } catch (error: CancellationException) {
                updateRow { it.copy(isLoading = false) }
                throw error
            } catch (_: Exception) {
                // One failed page (a timeout, say) shouldn't end pagination for good: keep
                // hasMore so the next scroll to the end tries again.
                loadMoreFailedAtMs = android.os.SystemClock.elapsedRealtime()
                updateRow { it.copy(isLoading = false) }
            }
        }
    }

    /** Changes the row on screen; does nothing while there isn't one. */
    private fun updateRow(change: (CatalogRow) -> CatalogRow) {
        _state.update { state -> if (state is ScreenState.Content) state.copy(value = change(state.value)) else state }
    }

    private companion object {
        const val LOAD_MORE_RETRY_DELAY_MS = 3_000L
    }
}
