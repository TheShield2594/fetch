package com.fetch.tv.ui.screens.detail

import com.fetch.tv.core.tracking.TrackingExternalIds
import com.fetch.tv.domain.model.Meta

/**
 * "More like this" for a Jellyfin, Emby or Plex title (#655). A server title's id names the
 * server item, which Trakt, Simkl and TMDB know nothing about, so the row asks them with the
 * title's own IMDb, TMDB or TVDB id instead and falls back to the server's similar list.
 */
internal object ServerMoreLikeThis {
    /**
     * The id to ask the recommendation services with: TMDB first, because TMDB needs no
     * IMDb-to-TMDB lookup and Trakt and Simkl both take it, then IMDb, then TVDB (Simkl only).
     */
    fun lookupId(ids: TrackingExternalIds?): String? {
        if (ids == null) return null
        ids.tmdb?.takeIf { it > 0 }?.let { return "tmdb:$it" }
        ids.imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) }?.let { return it }
        ids.tvdb?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let { return "tvdb:$it" }
        return null
    }

    /**
     * [meta] as the recommendation services expect it: the external id in place of the server
     * id, with the IMDb id kept so Trakt can use it directly. Null when the title has no usable id.
     */
    fun lookupMeta(meta: Meta, ids: TrackingExternalIds?): Meta? {
        val id = lookupId(ids) ?: return null
        val imdb = ids?.imdb?.trim()?.takeIf { it.startsWith("tt", ignoreCase = true) } ?: meta.imdbId
        return meta.copy(id = id, imdbId = imdb)
    }
}
