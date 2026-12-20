package com.fetch.tv.core.addon

/**
 * Which addons a title page asks for details, in turn, as the Android TV's detail page decides
 * with `prefer_external_meta_addon_detail`: with it on (the default), every addon in its own
 * order, so a dedicated meta addon answers before the catalog's addon; off, the addon whose
 * catalog listed the title ([originId]) first, then the rest. Without an [originId] (a title
 * opened from search history, a list or another page), the addons' order either way.
 */
object MetaAddonOrder {
    fun <T> order(addons: List<T>, id: (T) -> String, originId: String?, preferExternal: Boolean): List<T> {
        if (preferExternal || originId == null) return addons
        val (origin, rest) = addons.partition { id(it) == originId }
        return origin + rest
    }
}
