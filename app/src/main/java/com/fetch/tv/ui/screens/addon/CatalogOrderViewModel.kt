package com.fetch.tv.ui.screens.addon

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.sync.HomeCatalogSettingsSyncService
import com.fetch.tv.core.sync.homeCatalogKey
import com.fetch.tv.core.sync.homeLegacyDisabledCatalogKey
import com.fetch.tv.data.local.CollectionsDataStore
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.model.withFilterRows
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.isFreeHomeRowKey
import com.fetch.tv.domain.model.withBuiltInHomeRows
import com.fetch.tv.domain.repository.AddonRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CatalogOrderViewModel @Inject constructor(
    private val addonRepository: AddonRepository,
    private val collectionsDataStore: CollectionsDataStore,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val homeCatalogSettingsSyncService: HomeCatalogSettingsSyncService,
    private val serverCatalog: ServerCatalog
) : ViewModel() {

    private val _uiState = MutableStateFlow(CatalogOrderUiState())
    val uiState: StateFlow<CatalogOrderUiState> = _uiState.asStateFlow()
    private var disabledKeysCache: Set<String> = emptySet()
    // Rows in saved order, pins ignored: moving and unpinning work on this list.
    private var baseItems: List<CatalogOrderItem> = emptyList()
    private var pinnedKeysCache: List<String> = emptyList()

    init {
        observeCatalogs()
    }

    fun moveUp(key: String) {
        if (key in pinnedKeysCache) {
            movePinned(key, -1)
        } else if (_uiState.value.followAddonsOrder) {
            moveCollectionBetweenAddons(key, -1)
        } else {
            moveCatalog(key, -1)
        }
    }

    fun moveDown(key: String) {
        if (key in pinnedKeysCache) {
            movePinned(key, 1)
        } else if (_uiState.value.followAddonsOrder) {
            moveCollectionBetweenAddons(key, 1)
        } else {
            moveCatalog(key, 1)
        }
    }

    fun toggleFollowAddonsOrder(enabled: Boolean) {
        viewModelScope.launch {
            layoutPreferenceDataStore.setFollowAddonsOrder(enabled)
        }
    }

    fun toggleCatalogEnabled(disableKey: String) {
        val updatedDisabled = disabledKeysCache.toMutableSet().apply {
            if (disableKey in this) remove(disableKey) else add(disableKey)
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.setDisabledHomeCatalogKeys(updatedDisabled.toList())
            homeCatalogSettingsSyncService.triggerPush()
        }
    }

    /** Shows a catalog row as a Top 10 chart, or back as a plain row (#815). Not synced. */
    fun toggleChart(key: String) {
        viewModelScope.launch {
            layoutPreferenceDataStore.toggleChartHomeCatalogKey(key)
        }
    }

    fun togglePinned(key: String) {
        viewModelScope.launch {
            layoutPreferenceDataStore.togglePinnedHomeCatalogKey(key)
        }
    }

    private fun movePinned(key: String, direction: Int) {
        // Swap with the next pin on screen, inside the stored list: pins whose source is
        // unavailable right now are not on screen and must survive the move.
        val visible = _uiState.value.items.filter { it.isPinned }.map { it.key }
        val neighbor = visible.getOrNull(visible.indexOf(key) + direction) ?: return
        if (key !in visible) return
        val reordered = pinnedKeysCache.toMutableList()
        val from = reordered.indexOf(key)
        val to = reordered.indexOf(neighbor)
        if (from == -1 || to == -1) return
        reordered[from] = neighbor
        reordered[to] = key
        viewModelScope.launch {
            layoutPreferenceDataStore.setPinnedHomeCatalogKeys(reordered)
        }
    }

    private fun moveCatalog(key: String, direction: Int) {
        val allKeys = baseItems.map { it.key }
        val pinned = pinnedKeysCache.toSet()
        // Pinned rows keep their saved slot, so unpinning puts them back where they were.
        val currentKeys = allKeys.filterNot { it in pinned }
        val currentIndex = currentKeys.indexOf(key)
        if (currentIndex == -1) return

        val newIndex = currentIndex + direction
        if (newIndex !in currentKeys.indices) return

        val movedKeys = currentKeys.toMutableList().apply {
            val item = removeAt(currentIndex)
            add(newIndex, item)
        }.iterator()
        val reordered = allKeys.map { if (it in pinned) it else movedKeys.next() }

        viewModelScope.launch {
            layoutPreferenceDataStore.setHomeCatalogOrderKeys(reordered)
            homeCatalogSettingsSyncService.triggerPush()
        }
    }

    /**
     * When followAddonsOrder is enabled, collections jump between addon boundaries.
     * Moving up means jumping above the previous addon block (all catalogs from one addon).
     * Moving down means jumping below the next addon block.
     */
    private fun moveCollectionBetweenAddons(key: String, direction: Int) {
        if (!isFreeHomeRowKey(key)) return

        val items = baseItems
        val currentIndex = items.indexOfFirst { it.key == key }
        if (currentIndex == -1) return

        val currentKeys = items.map { it.key }

        val newIndex: Int
        if (direction < 0) {
            // Moving up: find the start of the previous addon block
            // Skip any adjacent collections above
            var scanIdx = currentIndex - 1
            while (scanIdx >= 0 && isFreeHomeRowKey(currentKeys[scanIdx])) {
                scanIdx--
            }
            if (scanIdx < 0) return // already at top

            // scanIdx is now pointing at an addon catalog. Find the start of its addon block.
            val targetAddonName = items[scanIdx].addonName
            while (scanIdx > 0 && !isFreeHomeRowKey(currentKeys[scanIdx - 1]) &&
                items[scanIdx - 1].addonName == targetAddonName) {
                scanIdx--
            }
            newIndex = scanIdx
        } else {
            // Moving down: find the end of the next addon block
            var scanIdx = currentIndex + 1
            while (scanIdx < currentKeys.size && isFreeHomeRowKey(currentKeys[scanIdx])) {
                scanIdx++
            }
            if (scanIdx >= currentKeys.size) return // already at bottom

            // scanIdx is now pointing at an addon catalog. Find the end of its addon block.
            val targetAddonName = items[scanIdx].addonName
            while (scanIdx < currentKeys.lastIndex && !isFreeHomeRowKey(currentKeys[scanIdx + 1]) &&
                items[scanIdx + 1].addonName == targetAddonName) {
                scanIdx++
            }
            newIndex = scanIdx
        }

        if (newIndex == currentIndex) return

        val reordered = currentKeys.toMutableList().apply {
            removeAt(currentIndex)
            // After removal, if target is after current position, shift index by -1
            val insertAt = if (direction < 0) {
                newIndex
            } else {
                newIndex // currentIndex < newIndex, after removal target shifts by -1, but we want AFTER the block
            }
            add(insertAt, key)
        }

        viewModelScope.launch {
            layoutPreferenceDataStore.setHomeCatalogOrderKeys(reordered)
            homeCatalogSettingsSyncService.triggerPush()
        }
    }

    private fun observeCatalogs() {
        viewModelScope.launch {
            combine(
                combine(
                    addonRepository.getInstalledAddons(),
                    serverCatalog.addons,
                    serverCatalog.filterRows
                ) { installed, servers, filterRows ->
                    (installed.enabledAddons() + servers).withFilterRows(filterRows)
                },
                collectionsDataStore.collections,
                layoutPreferenceDataStore.homeCatalogOrderKeys,
                layoutPreferenceDataStore.disabledHomeCatalogKeys,
                layoutPreferenceDataStore.customCatalogTitles,
                layoutPreferenceDataStore.followAddonsOrder,
                layoutPreferenceDataStore.pinnedHomeCatalogKeys,
                layoutPreferenceDataStore.chartHomeCatalogKeys
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                val addons = values[0] as List<Addon>
                @Suppress("UNCHECKED_CAST")
                val collections = values[1] as List<Collection>
                @Suppress("UNCHECKED_CAST")
                val savedOrderKeys = values[2] as List<String>
                @Suppress("UNCHECKED_CAST")
                val disabledKeys = (values[3] as List<String>).toSet()
                @Suppress("UNCHECKED_CAST")
                val customTitles = values[4] as Map<String, String>
                val followAddons = values[5] as Boolean
                @Suppress("UNCHECKED_CAST")
                val pinnedKeys = values[6] as List<String>
                @Suppress("UNCHECKED_CAST")
                val chartKeys = values[7] as Set<String>

                val items = buildOrderedCatalogItems(
                    addons = addons,
                    collections = collections,
                    savedOrderKeys = savedOrderKeys,
                    disabledKeys = disabledKeys,
                    customTitles = customTitles,
                    followAddonsOrder = followAddons
                ).map { item -> if (item.canChart && item.key in chartKeys) item.copy(isChart = true) else item }
                Triple(items, followAddons, pinnedKeys)
            }.collectLatest { (orderedItems, followAddons, pinnedKeys) ->
                disabledKeysCache = orderedItems.filter { it.isDisabled }.map { it.disableKey }.toSet()
                baseItems = orderedItems
                pinnedKeysCache = pinnedKeys
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        items = withPinnedFirst(orderedItems, pinnedKeys, followAddons),
                        followAddonsOrder = followAddons
                    )
                }
            }
        }
    }

    private fun withPinnedFirst(
        items: List<CatalogOrderItem>,
        pinnedKeys: List<String>,
        followAddonsOrder: Boolean
    ): List<CatalogOrderItem> {
        val byKey = items.associateBy { it.key }
        val pinned = pinnedKeys.mapNotNull(byKey::get)
        if (pinned.isEmpty()) return items
        val pinnedSet = pinned.map { it.key }.toSet()
        val rest = items.filterNot { it.key in pinnedSet }
        return pinned.mapIndexed { index, item ->
            item.copy(isPinned = true, canMoveUp = index > 0, canMoveDown = index < pinned.lastIndex)
        } + if (followAddonsOrder) {
            rest
        } else {
            rest.mapIndexed { index, item ->
                item.copy(canMoveUp = index > 0, canMoveDown = index < rest.lastIndex)
            }
        }
    }

    private fun buildOrderedCatalogItems(
        addons: List<Addon>,
        collections: List<Collection> = emptyList(),
        savedOrderKeys: List<String>,
        disabledKeys: Set<String>,
        customTitles: Map<String, String> = emptyMap(),
        followAddonsOrder: Boolean = false
    ): List<CatalogOrderItem> {
        val defaultEntries = buildDefaultCatalogEntries(addons)
        val collectionEntries = collections.map { collection ->
            CatalogOrderEntry(
                key = "collection_${collection.id}",
                disableKey = "collection_${collection.id}",
                catalogName = collection.title,
                addonName = "${collection.folders.size} folder${if (collection.folders.size != 1) "s" else ""}",
                typeLabel = "collection"
            )
        }
        // Watchlist and New episodes (#815): moved, pinned and turned off like any row.
        val builtInEntries = HomeBuiltInRow.entries.map { row ->
            CatalogOrderEntry(
                key = row.key,
                disableKey = row.key,
                catalogName = "",
                addonName = "",
                typeLabel = "",
                builtInRow = row
            )
        }
        val allEntries = defaultEntries + collectionEntries + builtInEntries
        val availableMap = allEntries.associateBy { it.key }
        val defaultOrderKeys = (defaultEntries + collectionEntries).map { it.key }

        val effectiveOrder: List<String>
        if (followAddonsOrder) {
            // In follow mode, addon catalogs stay in manifest order.
            // Collections are positioned based on their relative position in savedOrderKeys.
            val addonKeys = defaultEntries.map { it.key }
            val collectionKeys = collectionEntries.map { it.key }.toSet()
            val freeKeys = collectionKeys + builtInEntries.map { it.key }

            val savedValid = savedOrderKeys.filter { it in availableMap }.distinct()

            if (savedValid.isNotEmpty()) {
                // Rebuild order: take saved order but replace addon sequence with manifest order.
                // Strategy: walk through savedValid, output addon keys in manifest order,
                // insert collections at their saved positions relative to addon boundaries.
                val result = mutableListOf<String>()
                var addonPointer = 0 // pointer into addonKeys (manifest order)

                for (savedKey in savedValid) {
                    if (savedKey in freeKeys) {
                        // Place collection here - but first flush any addon keys up to this point
                        // that haven't been placed yet
                        result.add(savedKey)
                    } else {
                        // It's an addon catalog key in saved order - advance manifest pointer
                        // to include all addon keys up to and including this one
                        val targetManifestIdx = addonKeys.indexOf(savedKey)
                        if (targetManifestIdx >= 0) {
                            while (addonPointer <= targetManifestIdx) {
                                val ak = addonKeys[addonPointer]
                                if (ak !in result) {
                                    result.add(ak)
                                }
                                addonPointer++
                            }
                        }
                    }
                }
                // Append any remaining addon keys not yet placed
                while (addonPointer < addonKeys.size) {
                    val ak = addonKeys[addonPointer]
                    if (ak !in result) {
                        result.add(ak)
                    }
                    addonPointer++
                }
                // Append any collections not in savedValid
                for (ck in collectionKeys) {
                    if (ck !in result) {
                        result.add(ck)
                    }
                }
                // Normalize: ensure collections sit at addon block boundaries, not mid-block.
                // If a collection is between two catalogs of the same addon, push it after that block.
                effectiveOrder = withBuiltInHomeRows(normalizeCollectionPositions(result, availableMap))
            } else {
                // No saved order - addon manifest order + collections at end
                effectiveOrder = withBuiltInHomeRows(addonKeys + collectionKeys.toList())
            }
        } else {
            val savedValid = savedOrderKeys
                .asSequence()
                .filter { it in availableMap }
                .distinct()
                .toList()

            val savedKeySet = savedValid.toSet()
            val missing = defaultOrderKeys.filterNot { it in savedKeySet }
            effectiveOrder = withBuiltInHomeRows(savedValid + missing)
        }

        return effectiveOrder.mapIndexedNotNull { index, key ->
            val entry = availableMap[key] ?: return@mapIndexedNotNull null
            val displayName = customTitles[key]?.takeIf { it.isNotBlank() } ?: entry.catalogName
            val isCollection = isFreeHomeRowKey(key)

            val canMoveUp: Boolean
            val canMoveDown: Boolean
            if (followAddonsOrder) {
                if (isCollection) {
                    canMoveUp = index > 0
                    canMoveDown = index < effectiveOrder.lastIndex
                } else {
                    canMoveUp = false
                    canMoveDown = false
                }
            } else {
                canMoveUp = index > 0
                canMoveDown = index < effectiveOrder.lastIndex
            }

            CatalogOrderItem(
                key = entry.key,
                disableKey = entry.disableKey,
                catalogName = displayName,
                addonName = entry.addonName,
                typeLabel = entry.typeLabel,
                isDisabled = entry.disableKey in disabledKeys ||
                    (entry.legacyDisableKey != null && entry.legacyDisableKey in disabledKeys),
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                builtInRow = entry.builtInRow,
                canChart = entry.builtInRow == null && !key.startsWith("collection_")
            )
        }
    }

    /**
     * Ensures collections are positioned at addon block boundaries.
     * If a collection ended up between two catalogs of the same addon,
     * push it to the end of that addon's block.
     */
    private fun normalizeCollectionPositions(
        order: List<String>,
        availableMap: Map<String, CatalogOrderEntry>
    ): List<String> {
        val result = order.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            var i = 0
            while (i < result.size) {
                val key = result[i]
                if (!isFreeHomeRowKey(key)) {
                    i++
                    continue
                }
                val prevAddon = findAddonNameBefore(result, i, availableMap)
                val nextAddon = findAddonNameAfter(result, i, availableMap)
                if (prevAddon != null && nextAddon != null && prevAddon == nextAddon) {
                    result.removeAt(i)
                    var insertPos = i
                    while (insertPos < result.size &&
                        !isFreeHomeRowKey(result[insertPos]) &&
                        availableMap[result[insertPos]]?.addonName == prevAddon
                    ) {
                        insertPos++
                    }
                    result.add(insertPos, key)
                    if (insertPos != i) changed = true
                    i++
                } else {
                    i++
                }
            }
        }
        return result
    }

    private fun findAddonNameBefore(
        order: List<String>,
        index: Int,
        availableMap: Map<String, CatalogOrderEntry>
    ): String? {
        for (j in index - 1 downTo 0) {
            if (!isFreeHomeRowKey(order[j])) {
                return availableMap[order[j]]?.addonName
            }
        }
        return null
    }

    private fun findAddonNameAfter(
        order: List<String>,
        index: Int,
        availableMap: Map<String, CatalogOrderEntry>
    ): String? {
        for (j in index + 1 until order.size) {
            if (!isFreeHomeRowKey(order[j])) {
                return availableMap[order[j]]?.addonName
            }
        }
        return null
    }

    private fun buildDefaultCatalogEntries(addons: List<Addon>): List<CatalogOrderEntry> {
        val entries = mutableListOf<CatalogOrderEntry>()
        val seenKeys = mutableSetOf<String>()

        addons.forEach { addon ->
            addon.catalogs
                .filterNot { it.isSearchOnlyCatalog() }
                .forEach { catalog ->
                    val key = catalogKey(
                        addonId = addon.id,
                        type = catalog.apiType,
                        catalogId = catalog.id
                    )
                    if (seenKeys.add(key)) {
                        entries.add(
                            CatalogOrderEntry(
                                key = key,
                                disableKey = homeCatalogKey(
                                    addonId = addon.id,
                                    type = catalog.apiType,
                                    catalogId = catalog.id
                                ),
                                legacyDisableKey = homeLegacyDisabledCatalogKey(
                                    addonBaseUrl = addon.baseUrl,
                                    type = catalog.apiType,
                                    catalogId = catalog.id,
                                    catalogName = catalog.name
                                ),
                                catalogName = catalog.name,
                                addonName = addon.displayName,
                                typeLabel = catalog.apiType
                            )
                        )
                    }
                }
        }

        return entries
    }

    private fun catalogKey(addonId: String, type: String, catalogId: String): String {
        return homeCatalogKey(addonId, type, catalogId)
    }
}

data class CatalogOrderUiState(
    val isLoading: Boolean = true,
    val items: List<CatalogOrderItem> = emptyList(),
    val followAddonsOrder: Boolean = false
)

data class CatalogOrderItem(
    val key: String,
    val disableKey: String,
    val catalogName: String,
    val addonName: String,
    val typeLabel: String,
    val isDisabled: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
    val isPinned: Boolean = false,
    /** Set for a built-in row (#815); the screen names it. */
    val builtInRow: HomeBuiltInRow? = null,
    /** Whether the row can be shown as a Top 10 chart: addon catalogs only. */
    val canChart: Boolean = false,
    val isChart: Boolean = false
)

private data class CatalogOrderEntry(
    val key: String,
    val disableKey: String,
    val legacyDisableKey: String? = null,
    val catalogName: String,
    val addonName: String,
    val typeLabel: String,
    val builtInRow: HomeBuiltInRow? = null
)
