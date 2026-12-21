package com.fetch.tv.core.sync

import com.fetch.tv.data.mediaserver.ServerCatalog
import com.fetch.tv.domain.model.catalogTypeKey
import com.fetch.tv.domain.model.catalogRowLegacyKey
import com.fetch.tv.domain.model.Addon
import com.fetch.tv.domain.model.CatalogDescriptor
import com.fetch.tv.domain.model.Collection
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.model.HomeBuiltInRow
import com.fetch.tv.domain.model.isBuiltInHomeRowKey
import com.fetch.tv.domain.model.withBuiltInHomeRows

internal data class LocalHomeCatalogSettingsState(
    val orderKeys: List<String> = emptyList(),
    val disabledKeys: Set<String> = emptySet(),
    val customTitles: Map<String, String> = emptyMap(),
    val hideUnreleasedContent: Boolean = false
)

private data class HomeCatalogSyncEntry(
    val key: String,
    val addonId: String = "",
    val addonBaseUrl: String = "",
    val type: String = "",
    val catalogId: String = "",
    val catalogName: String = "",
    val isCollection: Boolean = false,
    val collectionId: String = "",
    val builtIn: String = ""
)

internal fun homeCatalogKey(addonId: String, type: String, catalogId: String): String {
    return catalogRowLegacyKey(addonId, type, catalogId)
}

internal fun homeCollectionKey(collectionId: String): String {
    return "collection_${collectionId}"
}

/**
 * Home row keys a pulled layout ([remote]) leaves to this device: media-server rows, which the
 * sync never carries, and any of Fetch's built-in rows (#815) the layout doesn't place, because
 * the website is older than them or nobody has arranged them there yet (#1683).
 */
internal fun isLocalOnlyHomeKey(key: String, remote: Set<String>): Boolean =
    ServerCatalog.isServerKey(key) || (isBuiltInHomeRowKey(key) && key !in remote)

/** This remote order with [local]'s local-only keys put back at their local places. */
internal fun List<String>.withLocalOnlyKeys(local: List<String>): List<String> {
    val remote = toSet()
    return local.withIndex()
        .filter { isLocalOnlyHomeKey(it.value, remote) }
        .fold(filterNot(ServerCatalog::isServerKey).toMutableList()) { keys, (index, key) ->
            keys.apply { add(index.coerceAtMost(size), key) }
        }
}

internal fun homeLegacyDisabledCatalogKey(
    addonBaseUrl: String,
    type: String,
    catalogId: String,
    catalogName: String
): String {
    return "${addonBaseUrl}_${catalogTypeKey(type)}_${catalogId}_${catalogName}"
}

internal fun hasLegacyHomeCatalogDisabledKeyFormat(key: String): Boolean {
    return key.contains("://")
}

internal fun isHomeCatalogDisabled(
    disabledKeys: Set<String>,
    addonId: String,
    addonBaseUrl: String,
    type: String,
    catalogId: String,
    catalogName: String
): Boolean {
    return homeCatalogKey(addonId, type, catalogId) in disabledKeys ||
        homeLegacyDisabledCatalogKey(addonBaseUrl, type, catalogId, catalogName) in disabledKeys
}

internal fun buildHomeCatalogSyncPayload(
    addons: List<Addon>,
    collections: List<Collection>,
    localState: LocalHomeCatalogSettingsState
): SyncHomeCatalogPayload {
    val catalogEntries = buildCatalogEntries(addons)
    val collectionEntries = collections.map { collection ->
        HomeCatalogSyncEntry(
            key = homeCollectionKey(collection.id),
            isCollection = true,
            collectionId = collection.id
        )
    }
    val builtInEntries = HomeBuiltInRow.keys.map { HomeCatalogSyncEntry(key = it, builtIn = it) }
    val entryByKey = (builtInEntries + catalogEntries + collectionEntries).associateBy { it.key }
    val catalogKeys = catalogEntries.map { it.key }
    val collectionKeys = collectionEntries.map { it.key }

    val savedValid = localState.orderKeys
        .asSequence()
        .filter { it in entryByKey }
        .distinct()
        .toList()
    val savedSet = savedValid.toSet()
    val mergedOrder = withBuiltInHomeRows(
        savedValid +
            catalogKeys.filterNot { it in savedSet } +
            collectionKeys.filterNot { it in savedSet }
    )

    val items = mergedOrder.mapIndexedNotNull { index, key ->
        val entry = entryByKey[key] ?: return@mapIndexedNotNull null
        if (entry.builtIn.isNotEmpty()) {
            SyncCatalogItem(
                addonId = "",
                type = "",
                catalogId = "",
                enabled = key !in localState.disabledKeys,
                order = index,
                builtIn = entry.builtIn
            )
        } else if (entry.isCollection) {
            SyncCatalogItem(
                addonId = "",
                type = "",
                catalogId = "",
                enabled = key !in localState.disabledKeys,
                order = index,
                customTitle = localState.customTitles[key].orEmpty(),
                isCollection = true,
                collectionId = entry.collectionId
            )
        } else {
            SyncCatalogItem(
                addonId = entry.addonId,
                type = entry.type,
                catalogId = entry.catalogId,
                enabled = !isHomeCatalogDisabled(
                    disabledKeys = localState.disabledKeys,
                    addonId = entry.addonId,
                    addonBaseUrl = entry.addonBaseUrl,
                    type = entry.type,
                    catalogId = entry.catalogId,
                    catalogName = entry.catalogName
                ),
                order = index,
                customTitle = localState.customTitles[key].orEmpty(),
                isCollection = false,
                collectionId = ""
            )
        }
    }

    return SyncHomeCatalogPayload(
        hideUnreleasedContent = localState.hideUnreleasedContent,
        items = items
    )
}

private fun buildCatalogEntries(addons: List<Addon>): List<HomeCatalogSyncEntry> {
    val entries = mutableListOf<HomeCatalogSyncEntry>()
    val seenKeys = mutableSetOf<String>()

    addons.enabledAddons().forEach { addon ->
        addon.catalogs
            .filter { it.shouldShowOnHomeForSync() }
            .forEach { catalog ->
                val key = homeCatalogKey(addon.id, catalog.apiType, catalog.id)
                if (seenKeys.add(key)) {
                    entries.add(
                        HomeCatalogSyncEntry(
                            key = key,
                            addonId = addon.id,
                            addonBaseUrl = addon.baseUrl,
                            type = catalog.apiType,
                            catalogId = catalog.id,
                            catalogName = catalog.name
                        )
                    )
                }
            }
    }

    return entries
}

private fun CatalogDescriptor.shouldShowOnHomeForSync(): Boolean {
    if (isSearchOnlyCatalog()) {
        return false
    }
    return !hasExplicitShowInHome || showInHome
}
