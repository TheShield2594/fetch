package com.fetch.tv.core.addon

/**
 * "Follow addon order" with a saved order: addon catalogs come out in manifest order, and each free
 * row (a collection, or a built-in row #815) keeps its place relative to the catalogs saved around it.
 *
 * Walking [savedOrder], a free row is placed where it stands, and an addon catalog brings in every
 * manifest key up to and including it. Manifest keys never reached follow, then whichever
 * [trailingKeys] are still missing. Keys already placed are never added twice.
 */
fun followAddonOrder(
    savedOrder: List<String>,
    manifestOrder: List<String>,
    freeKeys: Set<String>,
    trailingKeys: Iterable<String>,
): List<String> {
    val result = mutableListOf<String>()
    var next = 0
    fun placeManifestKeysUntil(end: Int) {
        while (next < end) {
            val key = manifestOrder[next++]
            if (key !in result) result.add(key)
        }
    }

    for (key in savedOrder) {
        if (key in freeKeys) {
            result.add(key)
            continue
        }
        val manifestIndex = manifestOrder.indexOf(key)
        if (manifestIndex >= 0) placeManifestKeysUntil(manifestIndex + 1)
    }
    placeManifestKeysUntil(manifestOrder.size)
    for (key in trailingKeys) {
        if (key !in result) result.add(key)
    }
    return result
}
