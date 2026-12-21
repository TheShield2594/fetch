package com.fetch.tv.domain.model

/**
 * Rows Home builds from the profile's own data rather than from an addon catalog (#815). Each one
 * sits in Home's row order under its [key], next to catalog and collection keys, so it can be
 * moved, pinned and turned off in Customise Home like any other row.
 *
 * The Home layout sync carries them as the website's `builtin:` rows (#1683), so the website can
 * move and hide them. A website that doesn't list one (an older version), or lists it as not
 * arranged yet, leaves it where this device has it (see `withLocalOnlyKeys`). Other apps leave
 * the rows alone, and an order holding a key this version doesn't know simply skips it.
 */
enum class HomeBuiltInRow(val key: String) {
    /**
     * Sports being played now on the profile's Live TV channels, found from their guides. Shown
     * only while a game is on; first among the built-in rows, so it sits under Continue Watching.
     */
    LIVE_NOW("builtin_live_now"),

    /** The watch-progress source's watchlist (or the local library), most recently added first. */
    WATCHLIST("builtin_watchlist"),

    /** Followed shows with an episode out in the last few days that hasn't been watched. */
    NEW_EPISODES("builtin_new_episodes");

    companion object {
        private val byKey = entries.associateBy { it.key }

        fun fromKey(key: String): HomeBuiltInRow? = byKey[key]

        val keys: List<String> = entries.map { it.key }
    }
}

fun isBuiltInHomeRowKey(key: String): Boolean = HomeBuiltInRow.fromKey(key) != null

/**
 * Rows not tied to an addon's catalog list: collections and built-in rows. With "Follow addon
 * order" these are the ones that move freely between addon blocks.
 */
fun isFreeHomeRowKey(key: String): Boolean = key.startsWith("collection_") || isBuiltInHomeRowKey(key)

/**
 * [order] with every built-in row in it: those it already holds stay where they are, and the
 * rest go first, ahead of the catalogs, as a new profile's Home has them.
 */
fun withBuiltInHomeRows(order: List<String>): List<String> {
    val present = order.toSet()
    val missing = HomeBuiltInRow.keys.filterNot { it in present }
    return if (missing.isEmpty()) order else missing + order
}
