package com.fetch.desktop.addons

import com.fetch.desktop.data.DesktopSettings
import com.fetch.desktop.home.HomeLayout
import com.fetch.tv.domain.model.catalogRowLegacyKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** A Home catalog row as the order needs it: its desktop key and the TV's (`addonId_type_catalogId`). */
data class OrderedCatalog(val key: String, val tvKey: String)

fun tvCatalogKey(addonId: String, type: String, catalogId: String): String = catalogRowLegacyKey(addonId, type, catalogId)

/**
 * The order of Home's catalog rows, as the TV's Catalog order screen keeps it
 * ([DesktopSettings.catalogOrder], in the TV's keys so it syncs), then rows it doesn't know yet, in
 * addon order. Pins aside: they lead on Home whatever the order ([HomeLayout.middle]).
 */
object HomeCatalogOrder {
    fun <T> ordered(rows: List<T>, settings: DesktopSettings, tvKey: (T) -> String?): List<T> {
        val index = settings.catalogOrder.withIndex().associate { it.value to it.index }
        return rows.withIndex().sortedWith(compareBy({ tvKey(it.value)?.let(index::get) ?: Int.MAX_VALUE }, { it.index })).map { it.value }
    }

    /** [settings] with the pins from before they synced ([DesktopSettings.pinnedCatalogs], by desktop key) as synced ones. */
    fun withSyncedPins(settings: DesktopSettings, rows: List<OrderedCatalog>): DesktopSettings {
        val old = settings.pinnedCatalogs.mapNotNull { key -> rows.firstOrNull { it.key == key }?.tvKey }
        if (old.isEmpty()) return settings
        return settings.copy(
            pinnedCatalogs = settings.pinnedCatalogs.filter { key -> rows.none { it.key == key } },
            layout = settings.layout.copy(pinnedHomeRows = (settings.layout.pinnedHomeRows + old).distinct())
        )
    }

    /** [settings] with the row [tvKey] pinned below the rows already pinned, or no longer pinned. */
    fun setPinned(settings: DesktopSettings, tvKey: String, pinned: Boolean): DesktopSettings {
        val without = settings.layout.pinnedHomeRows - tvKey
        return settings.copy(layout = settings.layout.copy(pinnedHomeRows = if (pinned) without + tvKey else without))
    }

    /** [settings] with the pin [tvKey] moved past the next pin of [visible], the pins whose rows are here now. */
    fun movePin(settings: DesktopSettings, visible: List<String>, tvKey: String, delta: Int): DesktopSettings {
        val neighbour = visible.indexOf(tvKey).takeIf { it >= 0 }?.let { visible.getOrNull(it + delta) } ?: return settings
        val pins = settings.layout.pinnedHomeRows.map { if (it == tvKey) neighbour else if (it == neighbour) tvKey else it }
        return settings.copy(layout = settings.layout.copy(pinnedHomeRows = pins))
    }

    /** Whether [row] is hidden from Home: by its desktop key, or by the TV's (from a sync). */
    fun isDisabled(settings: DesktopSettings, row: OrderedCatalog): Boolean =
        row.key in settings.disabledCatalogs || row.tvKey in settings.disabledCatalogs

    /**
     * [settings] after moving [row] by [delta] places among [rows] (Home's catalogs, hidden and
     * pinned ones left out). The order then holds every row; the ones left out keep their place in it.
     */
    fun move(settings: DesktopSettings, rows: List<OrderedCatalog>, row: OrderedCatalog, delta: Int): DesktopSettings {
        val current = ordered(rows, settings) { it.tvKey }.map { it.tvKey }.distinct().toMutableList()
        val from = current.indexOf(row.tvKey)
        val to = (from + delta).coerceIn(0, current.lastIndex)
        if (from < 0 || from == to) return settings
        current.add(to, current.removeAt(from))
        val next = current.iterator()
        val kept = settings.catalogOrder.map { if (it in current && next.hasNext()) next.next() else it }
        return settings.copy(catalogOrder = kept + next.asSequence())
    }

    fun setEnabled(settings: DesktopSettings, row: OrderedCatalog, enabled: Boolean): DesktopSettings {
        val without = settings.disabledCatalogs - row.key - row.tvKey
        return settings.copy(disabledCatalogs = if (enabled) without else without + row.key)
    }

    fun reset(settings: DesktopSettings): DesktopSettings = settings.copy(
        catalogOrder = emptyList(), pinnedCatalogs = emptyList(), layout = settings.layout.copy(pinnedHomeRows = emptyList())
    )
}

// --- Sync, as the TV's HomeCatalogSettingsSyncService ---

@Serializable
data class SyncCatalogItem(
    @SerialName("addon_id") val addonId: String,
    val type: String,
    @SerialName("catalog_id") val catalogId: String,
    val enabled: Boolean = true,
    val order: Int = 0,
    @SerialName("custom_title") val customTitle: String = "",
    @SerialName("is_collection") val isCollection: Boolean = false,
    @SerialName("collection_id") val collectionId: String = "",
    /** One of [HomeLayout.BUILT_INS], for a built-in row. */
    @SerialName("built_in") val builtIn: String = ""
)

@Serializable
data class SyncHomeCatalogPayload(
    @SerialName("hide_unreleased_content") val hideUnreleasedContent: Boolean = false,
    val items: List<SyncCatalogItem> = emptyList()
)

/** A catalog row as the payload names it. */
data class SyncableCatalog(val key: String, val addonId: String, val type: String, val catalogId: String) {
    val tvKey: String get() = tvCatalogKey(addonId, type, catalogId)
    val ordered: OrderedCatalog get() = OrderedCatalog(key, tvKey)
}

/** Home's catalog order as the TV syncs it, which the Fetch website's Home layout carries. */
object HomeCatalogSync {
    private const val HIDE_UNRELEASED = "hide_unreleased_content"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Home's catalogs and collections in their order with whether each shows, as the TV pushes
     * them. [collectionIds] are this profile's collections; each goes where Home shows it (after
     * the catalog it follows in the Home catalogs order, `layout.homeOrder`), as on TV, and so do
     * the built-in rows. Pins aren't in it: they sync on their own.
     * Collections only the account knows keep their place from [remote], and custom titles the
     * TV set are kept too.
     */
    fun payload(
        catalogs: List<SyncableCatalog>,
        settings: DesktopSettings,
        remote: SyncHomeCatalogPayload?,
        collectionIds: List<String> = emptyList()
    ): SyncHomeCatalogPayload {
        val distinct = catalogs.distinctBy { it.tvKey }
        val ordered = HomeCatalogOrder.ordered(distinct, settings) { it.tvKey }
        val byTvKey = ordered.associateBy { it.tvKey }
        val remoteItems = remote?.items.orEmpty().sortedBy { it.order }
        val titles = remoteItems.associate { itemKey(it) to it.customTitle }
        val remoteCollections = remoteItems.filter { it.isCollection && it.collectionId.isNotBlank() }.associateBy { it.collectionId }
        // Where collections go: the local Home order (desktop or TV keys), else the account's.
        val toTvKey = distinct.associate { it.key to it.tvKey }
        val placement = settings.layout.homeOrder.map { toTvKey[it] ?: it }.ifEmpty { remoteItems.map(::itemKey) }
        // Catalogs of an addon that didn't load here (unreachable for now) keep their entry and
        // place from the account, so a push doesn't drop their order, hidden state or title.
        val localAddons = distinct.map { it.addonId }.toSet()
        val kept = remoteItems.filter { !it.isCollection && it.addonId !in localAddons }.associateBy(::itemKey)
        val catalogKeys = ordered.map { it.tvKey }.toMutableList()
        var previous: String? = null
        for (item in remoteItems) {
            val key = itemKey(item)
            if (key in kept && key !in catalogKeys) catalogKeys.add(previous?.let { catalogKeys.indexOf(it) + 1 } ?: 0, key)
            if (key in catalogKeys) previous = key
        }
        val keys = HomeLayout.middle(
            catalogs = catalogKeys,
            collections = (collectionIds + remoteCollections.keys).distinct(),
            order = placement,
            followAddonsOrder = true,
            builtIns = HomeLayout.BUILT_INS
        )
        val hidden = settings.disabledCatalogs.toSet()
        val items = keys.mapIndexedNotNull { index, key ->
            val catalog = byTvKey[key]
            kept[key]?.let { return@mapIndexedNotNull it.copy(order = index) }
            if (catalog != null) {
                SyncCatalogItem(
                    addonId = catalog.addonId, type = catalog.type, catalogId = catalog.catalogId,
                    enabled = !HomeCatalogOrder.isDisabled(settings, catalog.ordered),
                    order = index,
                    customTitle = titles[key].orEmpty()
                )
            } else if (key in HomeLayout.BUILT_INS) {
                SyncCatalogItem(addonId = "", type = "", catalogId = "", enabled = key !in hidden, order = index, builtIn = key)
            } else {
                val id = key.removePrefix(COLLECTION_PREFIX)
                val local = id in collectionIds
                SyncCatalogItem(
                    addonId = "", type = "", catalogId = "",
                    enabled = if (local) key !in hidden else remoteCollections[id]?.enabled ?: true,
                    order = index,
                    customTitle = titles[key].orEmpty(),
                    isCollection = true,
                    collectionId = id
                )
            }
        }
        return SyncHomeCatalogPayload(settings.hideUnreleased, items)
    }

    private const val COLLECTION_PREFIX = "collection_"

    /** The TV's order key for [item]: `addonId_type_catalogId`, or `collection_<id>`. */
    private fun itemKey(item: SyncCatalogItem): String =
        if (item.builtIn.isNotEmpty()) item.builtIn else if (item.isCollection) HomeLayout.collectionKey(item.collectionId) else tvCatalogKey(item.addonId, item.type, item.catalogId)

    /**
     * [settings] with the account's order, hidden catalogs and collections and "Hide unreleased"
     * (when the payload has it). The payload's collection places become Home's order
     * (`layout.homeOrder`, in the TV's keys). Hidden filter rows, which only this app has, stay
     * hidden, as do hidden collections and built-in rows the payload doesn't name; a built-in row
     * it doesn't name also keeps its place here (an older website, or nobody arranged it there yet).
     */
    fun apply(settings: DesktopSettings, remote: SyncHomeCatalogPayload, hasHideUnreleased: Boolean): DesktopSettings {
        val sorted = remote.items.sortedBy { it.order }
        val builtIns = sorted.filter { it.builtIn in HomeLayout.BUILT_INS }
        val catalogs = sorted.filter { !it.isCollection && it.builtIn.isEmpty() }
        val collections = sorted.filter { it.isCollection && it.collectionId.isNotBlank() }
        if (catalogs.isEmpty() && collections.isEmpty() && builtIns.isEmpty()) return settings
        val named = (collections + builtIns).map(::itemKey).toSet()
        // Without catalogs in the payload, the catalog order and hidden catalogs stay as they are.
        val hasCatalogs = catalogs.isNotEmpty()
        val disabled = sorted.filter { !it.enabled && (if (it.builtIn.isNotEmpty()) it in builtIns else if (it.isCollection) it.collectionId.isNotBlank() else hasCatalogs) }.map(::itemKey)
        val localOnly = settings.disabledCatalogs.filter {
            if (it.startsWith(COLLECTION_PREFIX) || it in HomeLayout.BUILT_INS) it !in named else it.startsWith("filter|") || !hasCatalogs
        }
        return settings.copy(
            catalogOrder = if (hasCatalogs) catalogs.map(::itemKey) else settings.catalogOrder,
            disabledCatalogs = localOnly + disabled,
            hideUnreleased = if (hasHideUnreleased) remote.hideUnreleasedContent else settings.hideUnreleased,
            layout = if (collections.isEmpty() && builtIns.isEmpty()) settings.layout
            else settings.layout.copy(homeOrder = withLocalBuiltIns(sorted.map(::itemKey).distinct(), settings.layout.homeOrder))
        )
    }

    /** [order] with the built-in rows only [local] places put back at their places there, as the TV does. */
    private fun withLocalBuiltIns(order: List<String>, local: List<String>): List<String> =
        local.withIndex().filter { it.value in HomeLayout.BUILT_INS && it.value !in order }
            .fold(order.toMutableList()) { keys, (index, key) -> keys.apply { add(index.coerceAtMost(size), key) } }

    fun decode(settingsJson: JsonObject): Pair<SyncHomeCatalogPayload, Boolean>? = runCatching {
        json.decodeFromJsonElement(SyncHomeCatalogPayload.serializer(), settingsJson) to settingsJson.containsKey(HIDE_UNRELEASED)
    }.getOrNull()
}
