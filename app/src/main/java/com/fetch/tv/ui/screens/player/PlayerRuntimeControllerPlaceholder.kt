package com.fetch.tv.ui.screens.player

import android.util.Log
import com.fetch.tv.R
import com.fetch.tv.core.util.runSuspendCatching
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Judges the stream on screen once: a debrid stand-in clip ("downloading", "not cached") is
 * treated as a failed source rather than played as the title (#969). Called when a redirect is
 * seen, at the first frame and when the duration first becomes known; the first conclusive
 * answer for a stream url is final.
 */
internal fun PlayerRuntimeController.checkForPlaceholderClip(durationMs: Long) {
    val url = currentStreamUrl
    if (url.isBlank() || placeholderCheckedUrl == url) return
    if (_uiState.value.isLive || _playbackTimeline.value.isLive) {
        placeholderCheckedUrl = url
        return
    }
    val redirectedTo = lastStreamRedirect?.takeIf { it.first == url }?.second
    val runtimeMs = currentTitleRuntimeMs()
    val verdict = if (PlaceholderClipPolicy.hasPlaceholderName(redirectedTo)) {
        PlaceholderClipPolicy.Verdict.PLACEHOLDER
    } else {
        PlaceholderClipPolicy.classify(url, durationMs, runtimeMs)
    }
    when (verdict) {
        PlaceholderClipPolicy.Verdict.UNKNOWN -> return
        PlaceholderClipPolicy.Verdict.REAL -> {
            // A short clip whose title's runtime isn't known yet is asked again once it is.
            val waitingOnRuntime = runtimeMs == null && durationMs in 1..PlaceholderClipPolicy.MAX_PLACEHOLDER_DURATION_MS
            if (!waitingOnRuntime) placeholderCheckedUrl = url
            return
        }
        PlaceholderClipPolicy.Verdict.PLACEHOLDER -> {
            placeholderCheckedUrl = url
            placeholderStreamUrl = url
            forgetLiveStream()
            Log.i(PlayerRuntimeController.TAG, "Stream is a placeholder clip (duration=${durationMs}ms runtime=${runtimeMs}ms)")
            onPlaceholderClip()
        }
    }
}

/**
 * The title's runtime: an episode's own when it is an episode (a series' runtime would make a
 * short special look like a stand-in), else the film's from its meta. Null when unknown.
 */
private fun PlayerRuntimeController.currentTitleRuntimeMs(): Long? {
    val season = currentSeason
    val episode = currentEpisode
    val minutes = if (season != null && episode != null) {
        metaVideos.firstOrNull { it.season == season && it.episode == episode }?.runtime
    } else {
        metaRuntimeMinutes
    }
    return minutes?.takeIf { it > 0 }?.let { it * 60_000L }
}

private fun PlayerRuntimeController.onPlaceholderClip() {
    // "Reuse last link" saved it when it was picked; it would be replayed on every open.
    forgetReusedStreamLink()
    if (currentStreamPickedByUser || !failOverFromPlaceholderClip()) {
        showPlaceholderNotice(context.getString(R.string.player_placeholder_clip_manual))
    }
}

/** Drops this title's reused link, so the next open asks the addons again. */
internal fun PlayerRuntimeController.forgetReusedStreamLink() {
    val key = streamCacheKey ?: return
    scope.launch {
        runSuspendCatching { streamLinkCacheDataStore.remove(key) }
            .onFailure { Log.w(PlayerRuntimeController.TAG, "Couldn't forget the reused link: ${it.message}") }
    }
}

internal fun PlayerRuntimeController.showPlaceholderNotice(text: String) {
    hidePlayerEngineSwitchInfoJob?.cancel()
    _uiState.update { it.copy(showPlayerEngineSwitchInfo = true, playerEngineSwitchInfoIsNote = false, playerEngineSwitchInfoText = text) }
    hidePlayerEngineSwitchInfoJob = scope.launch {
        delay(4000)
        _uiState.update { state -> state.copy(showPlayerEngineSwitchInfo = false) }
    }
}
