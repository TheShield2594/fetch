@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.fetch.tv.core.network.NetworkReach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Network drops mid-stream (#934). While the default network is down, playback shows
 * "Waiting for network" over the buffering state, the stall watchdogs stand down, and an error
 * the drop causes is held instead of retried, moved to the next source or shown. Once the network
 * is back, the stream is reopened at once at its position instead of waiting out a read timeout.
 *
 * Only a network Android reports as gone counts ([NetworkReach.OFFLINE]). A network that stays
 * up but stops serving still runs into the usual timeouts and recovery, which stay the backstop.
 */
internal object PlayerNetworkWaitPolicy {
    /** ExoPlayer's IO error range: what a dropped network turns into. Parsing or decoding is not. */
    fun isNetworkError(errorCode: Int): Boolean =
        errorCode in PlaybackException.ERROR_CODE_IO_UNSPECIFIED until PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED

    fun isLost(reach: NetworkReach): Boolean = reach == NetworkReach.OFFLINE
}

/** Starts watching the network for this player, once; [stopNetworkWatch] ends it. */
internal fun PlayerRuntimeController.startNetworkWatch() {
    if (networkWatchJob?.isActive == true) return
    networkWatchJob = scope.launch {
        connectivityMonitor.reach
            .map(PlayerNetworkWaitPolicy::isLost)
            .distinctUntilChanged()
            .collect { lost -> if (lost) onNetworkLost() else onNetworkRegained() }
    }
}

internal fun PlayerRuntimeController.stopNetworkWatch() {
    networkWatchJob?.cancel()
    networkWatchJob = null
    networkRecheckJob?.cancel()
    networkRecheckJob = null
    waitingForNetwork = false
    networkHeldErrorPositionMs = null
    _uiState.update { it.copy(waitingForNetwork = false) }
}

private fun PlayerRuntimeController.onNetworkLost() {
    if (waitingForNetwork) return
    Log.i(PlayerRuntimeController.TAG, "NETWORK_WAIT: network lost; holding stalls and errors")
    playbackAnalyticsDiagnostics.recordRawEventLine("NETWORK_WAIT: lost")
    waitingForNetwork = true
    // The Exo stall watchdog would seek past a stall the network causes; it restarts on regain.
    cancelStallWatchdog()
    _uiState.update { it.copy(waitingForNetwork = true) }
    // A loss seen only by [ConnectivityMonitor.reachNow] (a quick handover between networks) may
    // never reach the callback, so the network is also read again while waiting.
    networkRecheckJob?.cancel()
    networkRecheckJob = scope.launch {
        while (waitingForNetwork) {
            delay(NETWORK_RECHECK_INTERVAL_MS)
            if (!PlayerNetworkWaitPolicy.isLost(connectivityMonitor.reachNow())) {
                onNetworkRegained()
                break
            }
        }
    }
}

private const val NETWORK_RECHECK_INTERVAL_MS = 5_000L

private fun PlayerRuntimeController.onNetworkRegained() {
    if (!waitingForNetwork) return
    waitingForNetwork = false
    networkRecheckJob?.cancel()
    networkRecheckJob = null
    _uiState.update { it.copy(waitingForNetwork = false) }
    if (isReleasingPlayer || currentStreamUrl.isBlank()) {
        networkHeldErrorPositionMs = null
        return
    }
    val heldPosition = networkHeldErrorPositionMs
    networkHeldErrorPositionMs = null
    Log.i(
        PlayerRuntimeController.TAG,
        "NETWORK_WAIT: network back; reopening at once (heldError=${heldPosition != null} position=$heldPosition)"
    )
    playbackAnalyticsDiagnostics.recordRawEventLine("NETWORK_WAIT: regained heldError=${heldPosition != null}")
    if (heldPosition != null) {
        reopenAfterNetworkError(heldPosition)
    } else {
        restartStalledRead()
    }
}

/**
 * Holds a playback error that a dropped network caused, instead of retrying or failing over.
 * Returns true when held: the caller stops handling it. Checks the network now as well, since the
 * error can arrive before the connectivity callback does.
 */
internal fun PlayerRuntimeController.holdPlaybackErrorForNetwork(isNetworkError: Boolean, positionMs: Long): Boolean {
    if (!isNetworkError || isReleasingPlayer || networkWatchJob?.isActive != true) return false
    if (!waitingForNetwork && !PlayerNetworkWaitPolicy.isLost(connectivityMonitor.reachNow())) return false
    if (!waitingForNetwork) onNetworkLost()
    // Keep the first held position: a later error from the same drop must not move it.
    if (networkHeldErrorPositionMs == null) networkHeldErrorPositionMs = positionMs.coerceAtLeast(0L)
    errorRetryJob?.cancel()
    errorRetryJob = null
    Log.w(PlayerRuntimeController.TAG, "NETWORK_WAIT: holding a playback error until the network is back")
    _uiState.update { it.copy(error = null, isBuffering = true, showPauseOverlay = false) }
    // A connectivity callback that came in between the check and here already cleared the wait.
    if (!waitingForNetwork) {
        val heldPosition = networkHeldErrorPositionMs ?: 0L
        networkHeldErrorPositionMs = null
        _uiState.update { it.copy(waitingForNetwork = false) }
        reopenAfterNetworkError(heldPosition)
    }
    return true
}

/** Reopens the stream after an error held for the network: re-prepare on ExoPlayer, rebuild on mpv. */
private fun PlayerRuntimeController.reopenAfterNetworkError(positionMs: Long) {
    val paused = userPausedManually
    errorRetryJob?.cancel()
    errorRetryJob = scope.launch {
        val player = _exoPlayer
        if (!isUsingMpvEngine() && player != null) {
            if (positionMs > 0L) player.seekTo(positionMs)
            player.prepare()
            player.playWhenReady = !paused
        } else {
            releasePlayer(flushPlaybackState = false)
            if (positionMs > 0L) pendingSeekPosition = positionMs
            initializePlayer(currentStreamUrl, currentHeaders, startPaused = paused)
        }
    }
}

/**
 * The network is back with no error held: a read that stalled while it was down may still be
 * waiting out its timeout. Seeking to where playback is drops that read and opens a new one.
 */
private fun PlayerRuntimeController.restartStalledRead() {
    if (isUsingMpvEngine()) {
        val view = mpvView ?: return
        if (runCatching { view.isPausedForCacheNow() }.getOrDefault(false)) {
            view.seekToMs(view.currentPositionMs())
        }
        return
    }
    val player = _exoPlayer ?: return
    when {
        player.playerError != null -> {
            player.seekTo(player.currentPosition.coerceAtLeast(0L))
            player.prepare()
        }
        player.playbackState == Player.STATE_BUFFERING -> player.seekTo(player.currentPosition.coerceAtLeast(0L))
    }
    // The seek keeps the player buffering, so no state change re-arms the watchdog it stood down.
    maybeScheduleStallWatchdog()
}
