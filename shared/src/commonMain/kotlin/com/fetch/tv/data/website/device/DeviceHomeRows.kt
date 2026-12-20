package com.fetch.tv.data.website.device

/**
 * Home's addon rows in the order and with the names a profile's website layout gives them, as
 * the TV applies it. Keys are the website's: `addon:<addonId>:<type>:<catalogId>`, each part
 * encoded like JavaScript's `encodeURIComponent`.
 */
object DeviceHomeRows {
    private const val ADDON_PREFIX = "addon:"

    fun addonRowKey(addonId: String, type: String, catalogId: String): String =
        ADDON_PREFIX + listOf(addonId, type, catalogId).joinToString(":") { encodeUriComponent(it) }

    /**
     * [rows] arranged by [layout]: the rows it names in its order, without the ones it hides,
     * then the rows it doesn't know (a catalog added since) in their own order. Each comes with
     * the name the layout gives it, if any. Without a layout, [rows] as they are. With
     * [followAddonsOrder] (the profile's `follow_addons_order`), the rows keep their own order,
     * the addons', as the Android TV's; the layout still hides and names them.
     */
    fun <T> arrange(rows: List<T>, key: (T) -> String, layout: DeviceHomeLayout, followAddonsOrder: Boolean = false): List<Pair<T, String?>> {
        if (layout.rows.isEmpty()) return rows.map { it to null }
        val placed = layout.rows.withIndex().associate { (index, row) -> row.key to (index to row) }
        if (followAddonsOrder) {
            return rows.mapNotNull { row ->
                val entry = placed[key(row)]?.second
                if (entry?.hidden == true) null else row to entry?.title?.takeIf(String::isNotBlank)
            }
        }
        val known = rows.mapNotNull { row -> placed[key(row)]?.let { (index, entry) -> Triple(index, row, entry) } }
            .filter { !it.third.hidden }
            .sortedBy { it.first }
            .map { (_, row, entry) -> row to entry.title?.takeIf(String::isNotBlank) }
        val unknown = rows.filter { key(it) !in placed }.map { it to null }
        return known + unknown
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
