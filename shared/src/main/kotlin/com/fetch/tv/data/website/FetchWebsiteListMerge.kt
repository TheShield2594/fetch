package com.fetch.tv.data.website

/**
 * A three-way merge of an ordered list of keyed entries (addons, Home rows): this device's copy
 * ([local]) and the website's ([remote]) against the copy both last agreed on ([base]), so a
 * change on either side survives the other's (#1522). Shared by the TV and desktop apps.
 *
 * - An entry this device removed since [base] goes, unless [keepUnsent] says it only isn't sent
 *   (a Home row of an addon that is turned off here, say).
 * - An entry the website has and [base] doesn't (added elsewhere) stays.
 * - An entry this device added goes in after the entry before it here, or first.
 * - An entry both sides have is [mergeEntry]'d: field by field, this device's value where it changed
 *   since [base], the website's otherwise.
 * - The order is the website's, unless this device reordered its entries since [base]; then the
 *   device's entries take its order, in the places they hold in the website's list.
 */
object FetchWebsiteListMerge {

    fun <T> merge(
        base: List<T>,
        local: List<T>,
        remote: List<T>,
        key: (T) -> String,
        mergeEntry: (base: T?, local: T, remote: T) -> T,
        keepUnsent: (T) -> Boolean = { false }
    ): List<T> {
        val baseByKey = base.associateBy(key)
        val localByKey = local.associateBy(key)
        val remoteKeys = remote.mapTo(HashSet(), key)

        val result = remote.filter { entry ->
            val k = key(entry)
            k in localByKey || k !in baseByKey || keepUnsent(entry)
        }.map { entry ->
            val k = key(entry)
            localByKey[k]?.let { mergeEntry(baseByKey[k], it, entry) } ?: entry
        }.toMutableList()

        // Added here (neither side had it before, and the website doesn't have it now).
        local.forEachIndexed { index, entry ->
            val k = key(entry)
            if (k in baseByKey || k in remoteKeys) return@forEachIndexed
            val before = local.subList(0, index).lastOrNull { previous -> result.any { key(it) == key(previous) } }
            val at = before?.let { previous -> result.indexOfFirst { key(it) == key(previous) } + 1 } ?: 0
            result.add(at, entry)
        }

        // Reordered here: the order of the entries both this device and the base have changed.
        val baseOrder = base.map(key).filter { it in localByKey }
        val localOrder = local.map(key).filter { it in baseByKey }
        if (baseOrder != localOrder) {
            val localIndex = local.withIndex().associate { (index, entry) -> key(entry) to index }
            val slots = result.indices.filter { key(result[it]) in localIndex }
            val ordered = slots.map { result[it] }.sortedBy { localIndex.getValue(key(it)) }
            slots.forEachIndexed { i, slot -> result[slot] = ordered[i] }
        }
        return result
    }

    /** [ours] where it changed since [base], [theirs] otherwise; ours when there is no base. */
    fun <V> pick(base: V?, ours: V, theirs: V, hasBase: Boolean): V = if (!hasBase || ours != base) ours else theirs
}
