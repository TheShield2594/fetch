package com.fetch.tv.ui.screens.collection

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.sync.CollectionSyncService
import com.fetch.tv.data.local.CollectionsDataStore
import com.fetch.tv.data.local.ValidationResult
import com.fetch.tv.domain.model.Collection
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.fetch.tv.ui.screens.ScreenMessage
import com.fetch.tv.ui.screens.ScreenState
import com.fetch.tv.ui.screens.contentOrNull
import javax.inject.Inject

enum class ImportMode { PASTE, FILE, URL }

data class CollectionManagementUiState(
    /** The collections, once the store has been read (#1443). */
    val collections: ScreenState<List<Collection>> = ScreenState.Loading,
    val showImportDialog: Boolean = false,
    val importText: String = "",
    val importError: String? = null,
    val importMode: ImportMode = ImportMode.FILE,
    val importUrl: String = "",
    val validationResult: ValidationResult? = null,
    val validatedJson: String? = null,
    val isLoadingImport: Boolean = false
)

@HiltViewModel
class CollectionManagementViewModel @Inject constructor(
    private val collectionsDataStore: CollectionsDataStore,
    private val collectionSyncService: CollectionSyncService,
    private val okHttpClient: okhttp3.OkHttpClient,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(CollectionManagementUiState())
    val uiState: StateFlow<CollectionManagementUiState> = _uiState.asStateFlow()

    private var collectionsJob: Job? = null

    init {
        observeCollections()
    }

    /** Reads the store again after a failed read. */
    fun retry() {
        _uiState.update { it.copy(collections = ScreenState.Loading) }
        observeCollections()
    }

    private fun observeCollections() {
        collectionsJob?.cancel()
        collectionsJob = viewModelScope.launch {
            collectionsDataStore.collections
                .catch { error ->
                    // A store that can't be read: said on screen, with Retry, rather than an
                    // uncaught failure in the view model's scope.
                    _uiState.update {
                        it.copy(collections = ScreenState.Error(error.message?.let(ScreenMessage::Text) ?: ScreenMessage.Resource(R.string.error_unknown)))
                    }
                }
                .collectLatest { collections ->
                    _uiState.update {
                        it.copy(collections = ScreenState.Content(collections))
                    }
                }
        }
    }

    fun deleteCollection(collectionId: String) {
        viewModelScope.launch {
            collectionsDataStore.removeCollection(collectionId)
            collectionSyncService.triggerPush()
        }
    }

    fun moveUp(index: Int) {
        if (index <= 0) return
        val loaded = loadedCollections() ?: return
        viewModelScope.launch {
            val current = loaded.toMutableList()
            val item = current.removeAt(index)
            current.add(index - 1, item)
            collectionsDataStore.setCollections(current)
            collectionSyncService.triggerPush()
        }
    }

    fun moveDown(index: Int) {
        val current = loadedCollections() ?: return
        if (index >= current.size - 1) return
        viewModelScope.launch {
            val mutableList = current.toMutableList()
            val item = mutableList.removeAt(index)
            mutableList.add(index + 1, item)
            collectionsDataStore.setCollections(mutableList)
            collectionSyncService.triggerPush()
        }
    }

    fun showImportDialog() {
        _uiState.update {
            it.copy(
                showImportDialog = true, importText = "", importError = null,
                importMode = ImportMode.FILE, importUrl = "",
                validationResult = null, validatedJson = null, isLoadingImport = false
            )
        }
    }

    fun hideImportDialog() {
        _uiState.update {
            it.copy(
                showImportDialog = false, importText = "", importError = null,
                importMode = ImportMode.FILE, importUrl = "",
                validationResult = null, validatedJson = null, isLoadingImport = false
            )
        }
    }

    fun updateImportText(text: String) {
        _uiState.update { it.copy(importText = text, importError = null) }
    }

    fun importCollections() {
        val json = _uiState.value.importText.trim()
        if (json.isBlank()) {
            _uiState.update { it.copy(importError = context.getString(R.string.collections_import_paste_json_required)) }
            return
        }
        val imported = collectionsDataStore.importFromJson(json)
        if (imported.isEmpty()) {
            _uiState.update { it.copy(importError = context.getString(R.string.collections_import_invalid_or_empty)) }
            return
        }
        val loaded = loadedCollections() ?: return
        viewModelScope.launch {
            val current = loaded.toMutableList()
            val existingIds = current.map { it.id }.toSet()
            for (collection in imported) {
                if (collection.id in existingIds) {
                    val index = current.indexOfFirst { it.id == collection.id }
                    if (index >= 0) current[index] = collection
                } else {
                    current.add(collection)
                }
            }
            collectionsDataStore.setCollections(current)
            collectionSyncService.triggerPush()
            _uiState.update { it.copy(showImportDialog = false, importText = "", importError = null) }
        }
    }

    fun setImportMode(mode: ImportMode) {
        _uiState.update {
            it.copy(importMode = mode, importError = null, validationResult = null, validatedJson = null)
        }
    }

    fun updateImportUrl(url: String) {
        _uiState.update {
            it.copy(importUrl = url, importError = null, validationResult = null, validatedJson = null)
        }
    }

    fun validateJson(json: String) {
        val result = collectionsDataStore.validateCollectionsJson(json)
        _uiState.update {
            if (result.valid) {
                it.copy(validationResult = result, validatedJson = json, importError = null)
            } else {
                it.copy(validationResult = null, validatedJson = null, importError = result.error)
            }
        }
    }

    fun validateCurrentText() {
        validateJson(_uiState.value.importText.trim())
    }

    fun fetchUrl() {
        val url = _uiState.value.importUrl.trim()
        if (url.isBlank()) {
            _uiState.update { it.copy(importError = context.getString(R.string.web_import_enter_url)) }
            return
        }
        _uiState.update { it.copy(isLoadingImport = true, importError = null) }
        viewModelScope.launch {
            try {
                // Skip the shared HTTP cache so re-importing an edited file gets the new copy.
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                    .build()
                // Read the body on IO too: execute() only returns the headers.
                val (code, body) = withContext(Dispatchers.IO) {
                    okHttpClient.newCall(request).execute().use { response ->
                        response.code to if (response.isSuccessful) response.body?.string().orEmpty() else null
                    }
                }
                if (body == null) {
                    _uiState.update {
                        it.copy(
                            isLoadingImport = false,
                            importError = context.getString(
                                R.string.collections_import_failed_fetch_http,
                                code
                            )
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(importText = body, isLoadingImport = false) }
                validateJson(body)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingImport = false,
                        importError = context.getString(
                            R.string.collections_import_failed_fetch_url,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
            }
        }
    }

    fun confirmImport() {
        val json = _uiState.value.validatedJson ?: _uiState.value.importText.trim()
        if (json.isBlank()) {
            _uiState.update { it.copy(importError = context.getString(R.string.collections_import_no_data)) }
            return
        }
        val imported = collectionsDataStore.importFromJson(json)
        if (imported.isEmpty()) {
            _uiState.update { it.copy(importError = context.getString(R.string.collections_import_invalid_or_empty)) }
            return
        }
        val loaded = loadedCollections() ?: return
        viewModelScope.launch {
            val current = loaded.toMutableList()
            val existingIds = current.map { it.id }.toSet()
            for (collection in imported) {
                if (collection.id in existingIds) {
                    val index = current.indexOfFirst { it.id == collection.id }
                    if (index >= 0) current[index] = collection
                } else {
                    current.add(collection)
                }
            }
            collectionsDataStore.setCollections(current)
            collectionSyncService.triggerPush()
            _uiState.update {
                it.copy(
                    showImportDialog = false, importText = "", importError = null,
                    validationResult = null, validatedJson = null, importUrl = "",
                    importMode = ImportMode.FILE
                )
            }
        }
    }

    fun loadFromFile(context: android.content.Context) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingImport = true, importError = null) }
            try {
                val content = withContext(Dispatchers.IO) {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                        loadFromMediaStoreDownloads(context)
                    } else {
                        loadFromDownloadsDirectory()
                    }
                }
                if (content == null) {
                    _uiState.update {
                        it.copy(
                            isLoadingImport = false,
                            importError = context.getString(R.string.collections_import_file_not_found_downloads)
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(importText = content, isLoadingImport = false) }
                validateJson(content)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingImport = false,
                        importError = context.getString(
                            R.string.collections_import_failed_read_file,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
            }
        }
    }

    /** The collections as JSON, or null when they haven't been read: there is nothing to export. */
    fun getExportJson(): String? = loadedCollections()?.let(collectionsDataStore::exportToJson)

    /**
     * The collections as last read, or null before the first read. A change built on the empty
     * list from before that read would write over every collection the store has.
     */
    private fun loadedCollections(): List<Collection>? = _uiState.value.collections.contentOrNull

    /**
     * Writes the collections to fetch-collections.json in Downloads, replacing any earlier export,
     * and returns whether it was saved. MediaStore.Downloads only exists from Android 10, so older
     * versions write the file directly, the same place [loadFromFile] reads it from.
     */
    suspend fun exportToDownloads(context: android.content.Context): Boolean {
        // Without read collections an export would replace the last backup with an empty one.
        val json = getExportJson() ?: return false
        return withContext(Dispatchers.IO) {
            try {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    saveToMediaStoreDownloads(context, json)
                } else {
                    saveToDownloadsDirectory(json)
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
    private fun saveToMediaStoreDownloads(context: android.content.Context, json: String): Boolean {
        val resolver = context.contentResolver
        val uri = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        // Delete existing file first
        resolver.delete(
            uri,
            "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?",
            arrayOf("fetch-collections.json")
        )
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "fetch-collections.json")
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/json")
        }
        // Saved only once the bytes are written; a null insert or stream is a failure.
        val fileUri = resolver.insert(uri, values) ?: return false
        return resolver.openOutputStream(fileUri)?.use { os ->
            os.write(json.toByteArray())
            true
        } ?: false
    }

    private fun saveToDownloadsDirectory(json: String): Boolean {
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        if (!downloadsDir.exists() && !downloadsDir.mkdirs()) return false
        java.io.File(downloadsDir, "fetch-collections.json").writeText(json)
        return true
    }

    @androidx.annotation.RequiresApi(android.os.Build.VERSION_CODES.Q)
    private fun loadFromMediaStoreDownloads(context: android.content.Context): String? {
        val resolver = context.contentResolver
        val uri = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(android.provider.MediaStore.Downloads._ID)
        val selection = "${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf("fetch-collections.json")
        return resolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(android.provider.MediaStore.Downloads._ID))
                val fileUri = android.content.ContentUris.withAppendedId(uri, id)
                resolver.openInputStream(fileUri)?.bufferedReader()?.readText()
            } else null
        }
    }

    private fun loadFromDownloadsDirectory(): String? {
        val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
            android.os.Environment.DIRECTORY_DOWNLOADS
        )
        val file = java.io.File(downloadsDir, "fetch-collections.json")
        return if (file.exists()) file.readText() else null
    }
}
