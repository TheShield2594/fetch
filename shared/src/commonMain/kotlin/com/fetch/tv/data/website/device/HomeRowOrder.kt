package com.fetch.tv.data.website.device

import com.fetch.tv.core.addon.followAddonOrder
import com.fetch.tv.data.website.api.WebsiteHomeRow
import com.fetch.tv.domain.model.catalogRowLegacyKey
import com.fetch.tv.domain.model.pinnedFirst

/**
 * The order of all of Home's rows (catalogs, folders and the built-in rows together), as the
 * Android TV's `rebuildCatalogOrder` and Customise Home arrange them, over the website's Home
 * layout: rows go by the layout; a built-in row nobody has placed goes first, and a catalog, then a
 * folder, added since goes last. With "Follow addons order" the catalogs keep the addons' order and
 * the others keep their places between addons. Pinned rows come first, in pin order.
 */
object HomeRowOrder {
    /** Built-in rows in the order a new profile has them. */
    val BUILT_IN = listOf(DeviceHomeRows.LIVE_NOW, DeviceHomeRows.WATCHLIST, DeviceHomeRows.NEW_EPISODES)

    private const val CONTINUE_WATCHING = "builtin:continue_watching"

    /**
     * One row: [key] is the website layout's, [pinKey] the one a pin is stored under (the Android
     * TV's own row key). [addonId] is set for a catalog only.
     */
    data class Row(val key: String, val pinKey: String, val addonId: String? = null) {
        companion object {
            fun catalog(addonId: String, type: String, catalogId: String) =
                Row(DeviceHomeRows.addonRowKey(addonId, type, catalogId), catalogRowLegacyKey(addonId, type, catalogId), addonId)

            fun collection(id: String) = Row(DeviceHomeRows.collectionRowKey(id), "collection_$id")

            fun builtIn(key: String) = Row(key, key.replaceFirst(':', '_'))
        }
    }

    /** [catalogs] in the addons' order, [collections] and the built-in rows, as [layout] arranges them; pins aside. */
    fun arranged(catalogs: List<Row>, collections: List<Row>, layout: List<WebsiteHomeRow>, followAddonsOrder: Boolean): List<Row> {
        val byKey = (catalogs + collections + BUILT_IN.map(Row::builtIn)).associateBy { it.key }
        val saved = layout.filter { it.key in byKey && !undecided(it) }.map { it.key }.distinct()
        val catalogKeys = catalogs.map { it.key }.distinct()
        val collectionKeys = collections.map { it.key }
        val order = when {
            followAddonsOrder && saved.isNotEmpty() -> atAddonBoundaries(
                followAddonOrder(saved, catalogKeys, (collectionKeys + BUILT_IN).toSet(), collectionKeys),
            ) { byKey[it]?.addonId }
            followAddonsOrder -> catalogKeys + collectionKeys
            else -> saved + (catalogKeys + collectionKeys).filterNot(saved.toSet()::contains)
        }
        return (BUILT_IN.filterNot(order.toSet()::contains) + order).distinct().mapNotNull(byKey::get)
    }

    /** [arranged] rows with the [pins] first. */
    fun withPins(rows: List<Row>, pins: List<String>): List<Row> {
        val byPin = rows.associateBy { it.pinKey }
        return pinnedFirst(rows.map { it.pinKey }, pins).mapNotNull(byPin::get)
    }

    /**
     * [rows] ([arranged], without pins) with [key] one step up ([by] -1) or down (+1), or null when
     * it can't move that way. Rows in [fixed] (pinned) keep their slots. With [followAddonsOrder],
     * catalogs don't move, and the others pass a whole addon's catalogs at once.
     */
    fun moved(rows: List<Row>, key: String, by: Int, fixed: Set<String>, followAddonsOrder: Boolean): List<Row>? {
        val index = rows.indexOfFirst { it.key == key }
        if (index < 0 || by == 0 || key in fixed) return null
        val step = if (by < 0) -1 else 1
        if (followAddonsOrder) {
            if (rows[index].addonId != null) return null
            val target = freeRowTarget(rows, index, step) ?: return null
            return rows.toMutableList().apply { add(target, removeAt(index)) }
        }
        val free = rows.filterNot { it.key in fixed }.toMutableList()
        val from = free.indexOfFirst { it.key == key }
        val to = from + step
        if (to !in free.indices) return null
        free.add(to, free.removeAt(from))
        val next = free.iterator()
        return rows.map { if (it.key in fixed) it else next.next() }
    }

    /** Where a folder or built-in row at [index] lands: past the row beside it, or past all of an addon's catalogs. */
    private fun freeRowTarget(rows: List<Row>, index: Int, step: Int): Int? {
        var scan = index + step
        val addon = (rows.getOrNull(scan) ?: return null).addonId ?: return scan
        while (rows.getOrNull(scan + step)?.addonId == addon) scan += step
        return scan
    }

    /** A folder or built-in row that ended up among one addon's catalogs goes after them. */
    private fun atAddonBoundaries(order: List<String>, addonOf: (String) -> String?): List<String> {
        val result = ArrayList<String>(order.size)
        val held = ArrayList<String>()
        var block: String? = null
        for (key in order) {
            val addon = addonOf(key)
            when {
                addon == null -> held += key
                addon == block -> result += key
                else -> {
                    result += held
                    held.clear()
                    block = addon
                    result += key
                }
            }
        }
        return result + held
    }

    /**
     * The layout to save so [rows] ([moved]'s answer) keep that order: they take the places they
     * have between them in [layout], the website's as it is now, and every other row (its own
     * lists, Continue Watching) keeps its place.
     */
    fun withOrder(layout: List<WebsiteHomeRow>, rows: List<Row>): List<WebsiteHomeRow> {
        val named = named(layout, rows.map { it.key })
        val byKey = named.associateBy { it.key }
        val keys = rows.mapTo(HashSet()) { it.key }
        val next = rows.iterator()
        return named.map { if (it.key in keys) byKey.getValue(next.next().key) else it }
    }

    /**
     * [layout] as it is sent back, naming every row of [shownHere] it doesn't decide yet: a
     * built-in row under Continue Watching at the top, the others after its rows, where they show.
     */
    internal fun named(layout: List<WebsiteHomeRow>, shownHere: List<String>): List<WebsiteHomeRow> {
        val rows = layout.filterNot(::undecided).distinctBy { it.key }.map { row ->
            val title = row.title?.trim()?.takeIf { it.isNotEmpty() && it != row.defaultTitle }
            row.copy(title = title, source = null, defaultTitle = null, placed = true)
        }
        val have = rows.mapTo(HashSet()) { it.key }
        val (builtIn, others) = (shownHere + layout.filter(::undecided).map { it.key }).distinct().filter { it !in have }
            .partition { it in BUILT_IN }
        val top = if (rows.firstOrNull()?.key == CONTINUE_WATCHING) 1 else 0
        return rows.take(top) + BUILT_IN.filter { it in builtIn }.map { WebsiteHomeRow(it) } + rows.drop(top) + others.map { WebsiteHomeRow(it) }
    }

    /** A built-in row the website lists but nobody has placed. */
    private fun undecided(row: WebsiteHomeRow): Boolean = !row.placed && row.key in BUILT_IN
}
