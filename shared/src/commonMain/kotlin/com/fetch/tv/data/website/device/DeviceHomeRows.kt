package com.fetch.tv.data.website.device

import com.fetch.tv.data.website.api.WebsiteHomeRow

/**
 * Home's addon rows in the order and with the names a profile's website layout gives them, as
 * the TV applies it. Keys are the website's: `addon:<addonId>:<type>:<catalogId>`, each part
 * encoded like JavaScript's `encodeURIComponent`.
 */
object DeviceHomeRows {
    private const val ADDON_PREFIX = "addon:"
    private const val COLLECTION_PREFIX = "collection:"

    /** The apps' own rows, as the website's layout names them (#1683). */
    const val LIVE_NOW = "builtin:live_now"
    const val WATCHLIST = "builtin:watchlist"
    const val NEW_EPISODES = "builtin:new_episodes"

    fun addonRowKey(addonId: String, type: String, catalogId: String): String =
        ADDON_PREFIX + listOf(addonId, type, catalogId).joinToString(":") { encodeUriComponent(it) }

    /** A collection's row (a Home folder row), as the website and the Android TV key it. */
    fun collectionRowKey(collectionId: String): String = COLLECTION_PREFIX + encodeUriComponent(collectionId)

    /** Whether [layout] hides the row [key]. */
    fun isHidden(layout: DeviceHomeLayout, key: String): Boolean = layout.rows.any { it.key == key && it.hidden }

    /** One of Home's rows as the layout places it: the name it gives the row, and whether it hides it. */
    data class Placed<T>(val row: T, val title: String?, val hidden: Boolean)

    /**
     * [rows] arranged by [layout]: the rows it names in its order, without the ones it hides,
     * then the rows it doesn't know (a catalog added since) in their own order. Each comes with
     * the name the layout gives it, if any. Without a layout, [rows] as they are. With
     * [followAddonsOrder] (the profile's `follow_addons_order`), the rows keep their own order,
     * the addons', as the Android TV's; the layout still hides and names them.
     */
    fun <T> arrange(rows: List<T>, key: (T) -> String, layout: DeviceHomeLayout, followAddonsOrder: Boolean = false): List<Pair<T, String?>> =
        placed(rows, key, layout, followAddonsOrder).filter { !it.hidden }.map { it.row to it.title }

    /**
     * Every one of [rows] where [arrange] puts it, the hidden ones too, each in the place its
     * layout entry has: what a list of Home's rows to show or hide offers.
     */
    fun <T> placed(rows: List<T>, key: (T) -> String, layout: DeviceHomeLayout, followAddonsOrder: Boolean = false): List<Placed<T>> {
        if (layout.rows.isEmpty()) return rows.map { Placed(it, null, false) }
        val placed = layout.rows.withIndex().associate { (index, row) -> row.key to (index to row) }
        fun entryOf(row: T, entry: WebsiteHomeRow?) = Placed(row, entry?.title?.takeIf(String::isNotBlank), entry?.hidden == true)
        if (followAddonsOrder) return rows.map { row -> entryOf(row, placed[key(row)]?.second) }
        val known = rows.mapNotNull { row -> placed[key(row)]?.let { (index, entry) -> Triple(index, row, entry) } }
            .sortedBy { it.first }
            .map { (_, row, entry) -> entryOf(row, entry) }
        val unknown = rows.filter { key(it) !in placed }.map { Placed(it, null, false) }
        return known + unknown
    }

    /**
     * The layout to save with row [key] shown or hidden ([shown]), over the website's [layout] as
     * it is now: every other row, its place, name and hiding as they are, the rows only the
     * website places (its lists, Continue Watching) included. [shownHere] are the keys of the
     * rows this device puts on Home, in its order: those the layout doesn't name yet are added
     * after its rows in that order, where they show now, so naming them moves nothing. Rows are
     * sent as the Android TV sends them: a name that is only the row's own is no name.
     */
    fun withShown(layout: List<WebsiteHomeRow>, key: String, shown: Boolean, shownHere: List<String>): List<WebsiteHomeRow> {
        val rows = layout.map { row ->
            val title = row.title?.trim()?.takeIf { it.isNotEmpty() && it != row.defaultTitle }
            row.copy(title = title, source = null, defaultTitle = null)
        }
        val named = rows.mapTo(HashSet()) { it.key }
        val added = (shownHere + key).distinct().filter { it !in named }.map { WebsiteHomeRow(it) }
        return (rows + added).map { if (it.key == key) it.copy(hidden = !shown) else it }
    }

    /**
     * The layout to save with row [key] moved one place up ([by] -1) or down (+1) among
     * [movable], over the website's [layout] as it is now, as the Android TV's catalog order
     * moves a catalog: it swaps with the nearest row of [movable] that way, and every other row
     * (the website's own lists, Continue Watching, folders) keeps its place. [shownHere] names
     * the rows the layout doesn't yet, as [withShown] does. Unchanged at either end.
     */
    fun withMoved(layout: List<WebsiteHomeRow>, key: String, by: Int, shownHere: List<String>, movable: Set<String>): List<WebsiteHomeRow> {
        val rows = withShown(layout, key, shown = !layout.any { it.key == key && it.hidden }, shownHere = shownHere).toMutableList()
        val from = rows.indexOfFirst { it.key == key }
        if (from < 0 || by == 0) return rows
        val step = if (by < 0) -1 else 1
        var to = from + step
        while (to in rows.indices && rows[to].key !in movable) to += step
        if (to !in rows.indices) return rows
        val moved = rows[from]
        rows[from] = rows[to]
        rows[to] = moved
        return rows
    }

    /** `encodeURIComponent`, so a key built here is the same string the website builds. */
    fun encodeUriComponent(value: String): String {
        val out = StringBuilder()
        for (byte in value.encodeToByteArray()) {
            val c = byte.toInt() and 0xff
            val ch = c.toChar()
            if (c < 0x80 && (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in "-_.!~*'()")) {
                out.append(ch)
            } else {
                out.append('%').append(HEX[c shr 4]).append(HEX[c and 0xf])
            }
        }
        return out.toString()
    }

    private const val HEX = "0123456789ABCDEF"
}
