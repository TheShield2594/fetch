@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Play-from-search on the player's MediaSession (#768). Media3 turns a controller's
 * `playFromSearch` (the Assistant, Google Home, a phone remote) into a media item carrying only a
 * search query. The player can't play a query, so the words go to Fetch's search instead, the
 * same place "Search for … in Fetch" lands; the playing title is left alone.
 */
internal class PlayFromSearchSessionCallback(
    private val onSearch: (query: String) -> Unit
) : MediaSession.Callback {

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>
    ): ListenableFuture<MutableList<MediaItem>> {
        routeSearch(mediaItems)
        return Futures.immediateFailedFuture(UnsupportedOperationException("Fetch plays from its own pages"))
    }

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        routeSearch(mediaItems)
        return Futures.immediateFailedFuture(UnsupportedOperationException("Fetch plays from its own pages"))
    }

    private fun routeSearch(mediaItems: List<MediaItem>) {
        sessionSearchQuery(mediaItems)?.let(onSearch)
    }
}

/** The words of a play-from-search request, or null when the items aren't one. */
internal fun sessionSearchQuery(mediaItems: List<MediaItem>): String? =
    mediaItems.firstNotNullOfOrNull { it.requestMetadata.searchQuery?.trim()?.takeIf(String::isNotEmpty) }

/** Opens Fetch's search for [query], as the system search and the Assistant do. */
internal fun openSearchFromSession(context: Context, query: String) {
    val intent = Intent(Intent.ACTION_SEARCH)
        .setClassName(context, "com.fetch.tv.MainActivity")
        .putExtra(SearchManager.QUERY, query)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    runCatching { context.startActivity(intent) }
}
