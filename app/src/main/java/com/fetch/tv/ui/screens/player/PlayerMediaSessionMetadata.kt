package com.fetch.tv.ui.screens.player

import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.MediaMetadata
import com.fetch.tv.R
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Builds a [MediaMetadata] from the current playback information so that
 * external controllers (Google Home, Wear OS, system media controls) can
 * display rich "Now Playing" information such as title, subtitle and artwork.
 */
internal fun PlayerRuntimeController.buildMediaSessionMetadata(): MediaMetadata {
    val state = _uiState.value
    val isSeries = contentType?.lowercase() in listOf("series", "tv")

    // Title: for series use the show name, for movies use the main title.
    val displayTitle = state.contentName?.takeIf { it.isNotBlank() } ?: state.title

    // Subtitle / artist: for series show "S1 E2 · Episode Title", for movies show the year.
    val displaySubtitle = if (isSeries) {
        val s = state.currentSeason
        val e = state.currentEpisode
        context.joinPlayerMeta(
            listOf(
                if (s != null && e != null) context.getString(R.string.season_episode_format, s, e) else null,
                state.currentEpisodeTitle
            )
        ).takeIf { it.isNotBlank() }
    } else {
        state.releaseYear
    }

    // Artwork: prefer poster, fall back to backdrop.
    val artworkUri = (poster?.takeIf { it.isNotBlank() }
        ?: backdrop?.takeIf { it.isNotBlank() })
        ?.let { runCatching { it.toUri() }.getOrNull() }

    // Season and episode numbers (#768): Media3 has a field for the episode (its track number)
    // but none for the season, so both also go in the extras under the platform's keys.
    val season = state.currentSeason?.takeIf { isSeries }
    val episode = state.currentEpisode?.takeIf { isSeries }
    val extras = if (season != null || episode != null) {
        android.os.Bundle().apply {
            season?.let { putInt(MEDIA_SESSION_EXTRA_SEASON, it) }
            episode?.let { putInt(MEDIA_SESSION_EXTRA_EPISODE, it) }
        }
    } else {
        null
    }

    // The session's bitmap loader fetches the artwork from its URI for the notification and
    // the system's Now Playing, so no bitmap is decoded here.
    return MediaMetadata.Builder()
        .setTitle(displayTitle)
        .setDisplayTitle(displayTitle)
        .setArtist(displaySubtitle)
        .setSubtitle(displaySubtitle)
        .setTrackNumber(episode)
        .setExtras(extras)
        .setArtworkUri(artworkUri)
        .setMediaType(
            if (isSeries) MediaMetadata.MEDIA_TYPE_TV_SHOW
            else MediaMetadata.MEDIA_TYPE_MOVIE
        )
        .build()
}

internal const val MEDIA_SESSION_EXTRA_SEASON = "com.fetch.tv.extra.SEASON_NUMBER"
internal const val MEDIA_SESSION_EXTRA_EPISODE = "com.fetch.tv.extra.EPISODE_NUMBER"

/**
 * Keeps the session's "next" command in step with the next episode (#768): advertised once one
 * has aired, withdrawn when there is none.
 */
internal fun PlayerRuntimeController.observeSessionNextEpisode() {
    scope.launch {
        _uiState
            .map { it.nextEpisode?.hasAired == true }
            .distinctUntilChanged()
            .collect { sessionPlayer?.refreshAvailableCommands() }
    }
}

/**
 * Pushes the current media metadata into the active [MediaSession] so that
 * Google Home and other system surfaces display up-to-date information.
 *
 * This should be called:
 * - Right after the MediaSession is created
 * - When switching episodes
 * - When TMDB enrichment updates the title / artwork
 */
internal fun PlayerRuntimeController.updateMediaSessionMetadata() {
    val session = currentMediaSession ?: return
    val metadata = buildMediaSessionMetadata()
    val mediaId = currentFilename?.takeIf { it.isNotBlank() }
    try {
        // Media3 MediaSession reads metadata from the player's current MediaItem.
        // Setting mediaMetadata on the player propagates to the session automatically.
        val player = _exoPlayer
        if (player != null) {
            val current = player.currentMediaItem
            if (current != null) {
                val updated = current.buildUpon()
                    .apply {
                        mediaId?.let(::setMediaId)
                    }
                    .setMediaMetadata(metadata)
                    .build()
                // Updated in place, without rebuilding the source: buildUpon() keeps the
                // localConfiguration (uri, customCacheKey) that canUpdateMediaItem compares, and
                // the wrappers delegate it (WrappingMediaSource → AudioDelayMediaSource,
                // MergingMediaSource → its first source for sidecar subtitles). If any source in
                // the chain could not, Media3 would rebuild it with the default factory and drop
                // the stream's headers, so a new wrapper must keep delegating these two methods.
                player.replaceMediaItem(player.currentMediaItemIndex, updated)
            }
            // No current MediaItem yet (e.g. player just built, source not set) means there is
            // nothing to attach metadata to. Setting a placeholder item was tried here and can
            // never work: a MediaItem carrying only metadata has no localConfiguration, and
            // DefaultMediaSourceFactory.createMediaSource requires one, so setMediaItem threw
            // every time. The metadata is applied on the next call, once the real item exists.
        }
        Log.d(
            PlayerRuntimeController.TAG,
            "MediaSession metadata updated: title=${metadata.title}, " +
                "artist=${metadata.artist}, mediaId=$mediaId, artworkUri=${metadata.artworkUri}"
        )
    } catch (e: Exception) {
        Log.w(PlayerRuntimeController.TAG, "Failed to update MediaSession metadata", e)
    }
}
