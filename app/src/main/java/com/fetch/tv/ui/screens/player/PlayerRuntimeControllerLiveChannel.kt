package com.fetch.tv.ui.screens.player

import android.util.Log
import com.fetch.tv.core.livetv.LiveChannelStreams
import com.fetch.tv.core.livetv.LiveTvZapSession
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.PersistedTrackPreference
import java.security.MessageDigest
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether a live channel is playing, as the stream screen decides it: both use one saved stream. */
internal fun PlayerRuntimeController.isLiveChannel(): Boolean =
    LiveChannelStreams.isChannel(contentType, currentVideoId, currentSeason, currentEpisode)

private const val LIVE_TRACKS_KEY_PREFIX = "live-tv-source:"

/**
 * What this title's audio and subtitle choices are saved under: its id, or for a channel of the
 * guide its source, so a language picked on one channel holds on the next (#1688). The source is
 * hashed, as its key holds the addon's address.
 */
internal fun PlayerRuntimeController.trackPreferenceKey(): String? {
    val sourceKey = if (isLiveChannel()) LiveTvZapSession.lineupFor(currentVideoId)?.current?.sourceKey else null
    return sourceKey?.let(::liveTrackPreferenceKey) ?: contentId
}

internal fun liveTrackPreferenceKey(sourceKey: String): String =
    LIVE_TRACKS_KEY_PREFIX + MessageDigest.getInstance("SHA-256").digest(sourceKey.toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }

internal fun isLiveTrackPreferenceKey(key: String): Boolean = key.startsWith(LIVE_TRACKS_KEY_PREFIX)

/**
 * The choice without what belongs to one channel's stream: track ids, which mean another track on
 * the next channel, and a subtitle file an addon gave for this one.
 */
internal fun PersistedTrackPreference.forAnyChannel(): PersistedTrackPreference {
    val addonSubtitle = subtitleType == "ADDON"
    return copy(
        subtitleType = subtitleType.takeUnless { addonSubtitle },
        subtitleLanguage = subtitleLanguage.takeUnless { addonSubtitle },
        subtitleTrackId = null,
        addonSubtitleId = null,
        addonSubtitleUrl = null,
        addonSubtitleAddonName = null,
        audioTrackId = null
    )
}

private fun PlayerRuntimeController.liveStreamCacheKey(): String? {
    val type = contentType?.takeIf { it.isNotBlank() } ?: return null
    val videoId = currentVideoId?.takeIf { it.isNotBlank() } ?: return null
    return LiveChannelStreams.cacheKey(type, videoId)
}

/**
 * A live channel shows a picture: its stream is the one to try first next time (#1686). Only a
 * stream that played is kept. A media server's isn't, as each viewing opens a stream of its own.
 */
internal fun PlayerRuntimeController.rememberLiveStreamThatPlayed() {
    val url = currentStreamUrl
    if (url.isBlank()) return
    if (rememberedLiveUrl != null) {
        rememberedLiveUrl = null
        LiveChannelStreams.onRememberedPlayed(url)
    }
    if (!isLiveChannel() || _uiState.value.isServerStream || !LiveChannelStreams.canRemember(url)) return
    // A stand-in clip known by its address or redirect was refused before it showed a picture.
    if (url == placeholderStreamUrl || PlaceholderClipPolicy.hasPlaceholderName(url)) return
    val key = liveStreamCacheKey() ?: return
    val name = _uiState.value.currentStreamName?.takeIf { it.isNotBlank() } ?: title
    val headers = currentHeaders
    val addonName = currentAddonName
    // The stream's own delay only: the TV's and the viewer's are added when it plays.
    val audioDelayMs = audioDelayParts.streamMs.takeIf { it != 0 }
    scope.launch {
        runSuspendCatching {
            streamLinkCacheDataStore.save(
                contentKey = key, url = url, streamName = name, headers = headers,
                audioDelayMs = audioDelayMs, addonName = addonName
            )
        }
            .onFailure { Log.w(PlayerRuntimeController.TAG, "Couldn't keep the channel's stream: ${it.message}") }
    }
}

/** What played on the channel was a placeholder clip, so it isn't tried first next time. */
internal fun PlayerRuntimeController.forgetLiveStream() {
    if (!isLiveChannel()) return
    val key = liveStreamCacheKey() ?: return
    scope.launch { runSuspendCatching { streamLinkCacheDataStore.remove(key) } }
}

/** Gives the remembered stream [LiveChannelStreams.START_TIMEOUT_MS] to show a picture. */
internal fun PlayerRuntimeController.watchRememberedLiveStream() {
    if (rememberedLiveUrl == null) return
    scope.launch {
        delay(LiveChannelStreams.START_TIMEOUT_MS)
        giveUpRememberedLiveStream()
    }
}

/**
 * The stream that last played on this channel doesn't start: it is forgotten, and the screen looks
 * for one again. False when what is on screen isn't such a stream, or has played.
 */
internal fun PlayerRuntimeController.giveUpRememberedLiveStream(): Boolean {
    val url = rememberedLiveUrl ?: return false
    rememberedLiveUrl = null
    // It played, or another stream was picked by hand meanwhile.
    if (hasRenderedFirstFrame || firstFramePlayedUrl == currentStreamUrl || currentStreamPickedByUser) return false
    Log.i(PlayerRuntimeController.TAG, "The channel's last stream didn't start; looking for one again")
    LiveChannelStreams.onRememberedFailed(url)
    val key = liveStreamCacheKey()
    scope.launch {
        // The stream screen doesn't try it again this time even if it can't be forgotten.
        withContext(NonCancellable) {
            if (key != null) {
                runSuspendCatching { streamLinkCacheDataStore.remove(key) }
                    .onFailure { Log.w(PlayerRuntimeController.TAG, "Couldn't forget the channel's stream: ${it.message}") }
            }
        }
        _uiState.update { it.copy(findLiveStreamAgain = true) }
    }
    return true
}
