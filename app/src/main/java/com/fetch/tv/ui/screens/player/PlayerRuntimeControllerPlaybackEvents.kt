@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.SeekParameters
import com.fetch.tv.R
import com.fetch.tv.core.tracking.TRACKING_SCROBBLE_DIAGNOSTIC_TAG
import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.core.tracking.TrackingMediaReference
import com.fetch.tv.core.tracking.TrackingScrobbleAction
import com.fetch.tv.core.tracking.TrackingScrobbleEvent
import com.fetch.tv.core.tracking.buildTrackingMediaReference
import com.fetch.tv.core.tracking.scrobbleDiagnosticIdentity
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.mediaserver.ServerItemRef
import com.fetch.tv.data.repository.SkipInterval
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

internal const val AUDIO_AMPLIFICATION_MIN_DB = 0
internal const val AUDIO_AMPLIFICATION_MAX_DB = 10
internal const val CENTER_MIX_LEVEL_MIN_DB = -10
internal const val CENTER_MIX_LEVEL_MAX_DB = 30
internal const val AUDIO_DELAY_MIN_MS = com.fetch.tv.domain.model.AUDIO_DELAY_MIN_MS
internal const val AUDIO_DELAY_MAX_MS = com.fetch.tv.domain.model.AUDIO_DELAY_MAX_MS
internal const val AUDIO_DELAY_STEP_MS = 25
internal const val AUDIO_DELAY_HOLD_STEP_MS = 50
internal const val AUDIO_DELAY_HOLD_FAST_STEP_MS = 100
internal const val AUDIO_DELAY_HOLD_THRESHOLD_MS = 1000L
internal const val AUDIO_DELAY_HOLD_FAST_THRESHOLD_MS = 2000L
internal const val AUDIO_DELAY_HOLD_REPEAT_INTERVAL_MS = 100L
// Local-only writes to the small "recent" store, so a forced stop loses at most this much.
internal const val WATCH_PROGRESS_SAVE_INTERVAL_MS = 30_000L

/**
 * Audio delay split into its sources, so the stream hint and the user's tweak on that stream
 * never end up in the per-device delay. The player always gets [totalMs].
 */
internal data class AudioDelayParts(
    /** Per-device delay (stored per route when "remember per device" is on). */
    val deviceMs: Int = 0,
    /** `behaviorHints.audioDelayMs` of the current stream. */
    val streamMs: Int = 0,
    /** User adjustment made while a stream delay is active; never persisted, dropped on stream change. */
    val sessionAdjustMs: Int = 0
) {
    val totalMs: Int
        get() = (deviceMs.toLong() + streamMs + sessionAdjustMs)
            .coerceIn(AUDIO_DELAY_MIN_MS.toLong(), AUDIO_DELAY_MAX_MS.toLong())
            .toInt()

    /** Value to save for the current route, or null while a stream delay is active. */
    val persistableDeviceMs: Int?
        get() = deviceMs.takeIf { streamMs == 0 }

    /** The user picked [totalMs] in the Audio panel. */
    fun withManualTotal(totalMs: Int): AudioDelayParts {
        val clampedTotalMs = totalMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)
        return if (streamMs == 0) {
            copy(deviceMs = clampedTotalMs, sessionAdjustMs = 0)
        } else {
            copy(sessionAdjustMs = clampedTotalMs - deviceMs - streamMs)
        }
    }

    fun withStream(streamMs: Int): AudioDelayParts =
        copy(streamMs = streamMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS), sessionAdjustMs = 0)

    fun withDevice(deviceMs: Int): AudioDelayParts =
        copy(deviceMs = deviceMs.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS))
}

/** Audio panel change: [delayMs] is the new total delay shown to the user. */
internal fun PlayerRuntimeController.applyAudioDelay(delayMs: Int) {
    audioDelayParts = audioDelayParts.withManualTotal(delayMs)
    applyEffectiveAudioDelay()
    audioDelayParts.persistableDeviceMs?.let { persistAudioDelayForCurrentRoute(it) }
}

/** Pushes the current total delay to the UI state and the active engine. */
internal fun PlayerRuntimeController.applyEffectiveAudioDelay() {
    val totalMs = audioDelayParts.totalMs
    audioDelayUs.set(totalMs.toLong() * 1000L)
    _uiState.update { it.copy(audioDelayMs = totalMs) }
    if (isUsingMpvEngine()) {
        mpvView?.setAudioDelayMs(totalMs)
    }
}

/** A new stream was selected: swap in its delay hint and drop the tweak made on the previous one. */
internal fun PlayerRuntimeController.applyStreamAudioDelay(streamDelayMs: Int?) {
    audioDelayParts = audioDelayParts.withStream(streamDelayMs ?: 0)
    applyEffectiveAudioDelay()
}

internal fun PlayerRuntimeController.skipActiveInterval(): Boolean {
    return skipInterval(_uiState.value.activeSkipInterval ?: return false)
}

internal fun PlayerRuntimeController.skipInterval(interval: SkipInterval): Boolean {
    if (interval.type == "post-credits") return false
    val duration = currentPlaybackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
    val postCredits = interval.followingPostCreditsScene(skipIntervals, currentPlaybackDurationMs())
    val targetTime = postCredits?.startTime ?: interval.endTime
    val seekMs = if (targetTime == Double.MAX_VALUE) {
        duration
    } else {
        (targetTime * 1000).toLong()
    }
    // Exact. A skip jumps out of the buffer to a marker's end; it used
    // NEXT_SYNC (the next keyframe, possibly seconds on) for intros, the only far seek that did,
    // and audio was reported out of step after skipping an IntroDB intro but not after other seeks.
    val requested = seekMs.coerceAtMost(duration)
    val target = requested
    seekPlaybackTo(target, SeekParameters.EXACT)
    updatePlaybackTimeline(currentPosition = target)
    scheduleProgressSyncAfterSeek()
    skippedIntervalKey = interval.autoSkipKey()
    _uiState.update { it.copy(activeSkipInterval = null, skipIntervalDismissed = true) }
    return true
}

internal fun PlayerRuntimeController.applyAudioAmplification(db: Int) {
    val clampedDb = db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    val isAudioAmplificationAvailable = isUsingMpvEngine() || _exoPlayer != null
    updateGainAudioProcessor {
        setGainDb(if (isAudioAmplificationAvailable) clampedDb else AUDIO_AMPLIFICATION_MIN_DB)
    }

    if (isUsingMpvEngine()) {
        mpvView?.applyAudioDynamics(clampedDb, _uiState.value.nightModeEnabled)
    }
    _uiState.update {
        it.copy(
            audioAmplificationDb = clampedDb,
            isAudioAmplificationAvailable = isAudioAmplificationAvailable
        )
    }
}

/** Night mode (#633): the compressor and limiter, live on whichever engine is playing. */
internal fun PlayerRuntimeController.applyNightMode(enabled: Boolean) {
    updateGainAudioProcessor { setNightModeEnabled(enabled) }
    if (isUsingMpvEngine()) {
        mpvView?.applyAudioDynamics(_uiState.value.audioAmplificationDb, enabled)
    }
    _uiState.update { it.copy(nightModeEnabled = enabled) }
}

/**
 * Changes the ExoPlayer gain processor, and when that turns it on or off, has Media3 rebuild the
 * audio pipeline so the processor joins or leaves it.
 */
private inline fun PlayerRuntimeController.updateGainAudioProcessor(change: GainAudioProcessor.() -> Unit) {
    val wasActive = gainAudioProcessor.isProcessingEnabled()
    gainAudioProcessor.change()
    val isActiveNow = gainAudioProcessor.isProcessingEnabled()

    if (wasActive != isActiveNow && !isUsingMpvEngine()) {
        playbackSpeedAwareAudioSink?.notifyAudioProcessingRequirementChanged()
        _exoPlayer?.let { player ->
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().build()
        }
    }
}

internal fun PlayerRuntimeController.applyCenterMixLevel(db: Int) {
    val clampedDb = db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
    ffmpegAudioRenderer?.setCenterMixLevelDb(clampedDb)
    _uiState.update { state ->
        state.copy(centerMixLevelDb = clampedDb)
    }
}

internal fun PlayerRuntimeController.updateAudioControlAvailability(
    audioTracks: List<TrackInfo> = _uiState.value.audioTracks,
    selectedAudioIndex: Int = _uiState.value.selectedAudioTrackIndex
) {
    val selectedTrack = audioTracks.getOrNull(selectedAudioIndex)
    val isAudioAmplificationAvailable = isUsingMpvEngine() || _exoPlayer != null
    val isCenterMixAvailable =
        ffmpegAudioRenderer?.isCenterMixActive() == true && (selectedTrack?.channelCount ?: 0) > 2
    val clampedDb = _uiState.value.audioAmplificationDb
        .coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
    gainAudioProcessor.setGainDb(
        if (isAudioAmplificationAvailable) clampedDb else AUDIO_AMPLIFICATION_MIN_DB
    )
    _uiState.update { state ->
        state.copy(
            isAudioAmplificationAvailable = isAudioAmplificationAvailable,
            isCenterMixAvailable = isCenterMixAvailable
        )
    }
}

internal fun PlayerRuntimeController.resetPostPlayStateAfterPlaybackEnded() {
    if (!shouldResetPostPlayStateAfterPlaybackEnded(
            state = _uiState.value,
            hasInFlightNextEpisodeAutoPlay = nextEpisodeAutoPlayJob?.isActive == true
        )
    ) {
        return
    }

    // If auto-play is enabled and the user dismissed the card earlier,
    // still auto-play the next episode when playback ends naturally.
    val state = _uiState.value
    val autoPlayEligible = streamAutoPlayNextEpisodeEnabledSetting &&
        state.nextEpisode?.hasAired == true &&
        nextEpisodeVideo != null
    if (autoPlayEligible && !isScreenTimeBlocked() && !sleepTimer.stopsAtEndOfTitle &&
        (state.postPlayDismissedForCurrentEpisode || state.postPlayMode == null)
    ) {
        // Past the still-watching threshold (or a kids profile's autoplay cap), ask first.
        if (shouldPromptStillWatching(nextEpisodeHasAired = true)) {
            enterStillWatchingPromptMode()
        } else {
            playNextEpisode()
        }
        return
    }

    resetPostPlayOverlayState(clearEpisode = false)
}

internal fun shouldResetPostPlayStateAfterPlaybackEnded(
    state: PlayerUiState,
    hasInFlightNextEpisodeAutoPlay: Boolean
): Boolean {
    if (state.postPlayMode?.blocksNaturalCompletion() == true) return false
    if (hasInFlightNextEpisodeAutoPlay) return false
    return true
}

/**
 * Whether an ENDED / near-end event should count as a real episode finish.
 *
 * Debrid cache-sync placeholders and unplayable source responses (e.g. RAR-only
 * torrents, "service unavailable" error clips) often report a short duration and
 * reach STATE_ENDED. Treating those as natural completion marks the episode watched
 * and chains auto-play next through an entire season. Mirror the external-player
 * guard in [com.fetch.tv.core.player.ExternalPlaybackTracker].
 *
 * A stream that ends well short of its duration (a dropped or truncated debrid
 * connection hitting EOF) is not a finish either. Counting it sent a 99.5% stop
 * scrobble, so Trakt marked a partly watched episode watched (NuvioTV#4108).
 */
internal fun shouldTreatAsNaturalPlaybackCompletion(
    hasRenderedFirstFrame: Boolean,
    hasFatalError: Boolean,
    durationMs: Long,
    positionMs: Long
): Boolean {
    if (hasFatalError) return false
    if (!hasRenderedFirstFrame) return false
    if (isShortPlaceholderDuration(durationMs)) return false
    if (durationMs > 0L && positionMs < durationMs * NATURAL_COMPLETION_MIN_FRACTION) return false
    return true
}

/** Matches Trakt's own watched threshold, so an end below it never reports more than Trakt would. */
private const val NATURAL_COMPLETION_MIN_FRACTION = 0.8

/** Streams shorter than ~2:01 are treated as error/placeholder clips, not real episodes. */
internal fun isShortPlaceholderDuration(duration: Long): Boolean = duration in 1..120_999L

internal fun PlayerRuntimeController.startProgressUpdates() {
    progressJob?.cancel()
    progressJob = scope.launch {
        while (isActive) {
            if (isUsingMpvEngine()) {
                val view = mpvView
                if (view != null) {
                    val pos = view.currentPositionMs().coerceAtLeast(0L)
                    val playerDuration = view.durationMs().coerceAtLeast(0L)
                    applyPendingMpvSeekIfNeeded(
                        view = view,
                        currentPositionMs = pos,
                        durationMs = playerDuration
                    )
                    val playingNow = view.isPlayingNow()
                    val eofNow = view.isEofReached()
                    val pausedForCacheNow = view.isPausedForCacheNow()
                    val cacheBuffering = isMpvBuffering(
                        pausedForCache = pausedForCacheNow,
                        coreIdle = view.isCoreIdleNow(),
                        paused = !playingNow,
                        eofReached = eofNow
                    )
                    var firstFrameReady = hasRenderedFirstFrame
                    if (!firstFrameReady) {
                        // A player started paused (#706) never plays or moves; at 0:00 a loaded
                        // file (known duration, not waiting on the cache) is ready all the same.
                        val readyWhilePaused = userPausedManually && !view.isPausedForCacheNow()
                        firstFrameReady = view.isPositionFromRequestedMedia() && isMpvFirstFrameReady(
                            playbackRestarted = mpvPlaybackRestartSeen,
                            playingUnbuffered = playingNow && !cacheBuffering,
                            readyWhilePaused = readyWhilePaused,
                            durationMs = playerDuration
                        )
                        if (firstFrameReady) {
                            hasRenderedFirstFrame = true
                            onCurrentStreamFirstFrame()
                            resetMpvStartupWatchdog()
                            scheduleMpvStableProgressReset()
                            val clickToFirstFrameMs = launchStartedAtElapsedMs
                                ?.let { (android.os.SystemClock.elapsedRealtime() - it).coerceAtLeast(0L) }
                                ?: -1L
                            val initToFirstFrameMs = (System.currentTimeMillis() - playerInitializationStartedAtMs)
                                .coerceAtLeast(0L)
                            playbackAnalyticsDiagnostics.recordRawEventLine(
                                "PLAYBACK_STARTUP: clickToFirstFrameMs=$clickToFirstFrameMs " +
                                    "initToFirstFrameMs=$initToFirstFrameMs playbackSpeed=${_uiState.value.playbackSpeed} " +
                                    "currentPositionMs=$pos durationMs=$playerDuration engine=MPV " +
                                    "host=${currentStreamUrl.safeLogHost()}"
                            )
                            finishLoadingDiagnostics("mpv_first_frame_ready")
                            if (_uiState.value.postPlayDismissedForCurrentEpisode) {
                                _uiState.update { it.copy(postPlayDismissedForCurrentEpisode = false) }
                            }
                        }
                    }
                    maybeRunMpvStartupWatchdog(view)
                    if (playerDuration > lastKnownDuration) {
                        lastKnownDuration = playerDuration
                    }
                    val displayPosition = pendingPreviewSeekPosition ?: pos
                    val playingForWatchClock = playingNow && !cacheBuffering
                    publishPlaybackTimeline(
                        currentPosition = displayPosition,
                        duration = playerDuration,
                        bufferedPosition = (pos + (view.demuxerCacheDurationSec() * 1000.0).toLong())
                            .coerceAtLeast(displayPosition),
                        playerReportsLive = view.isLiveStreamNow(),
                        isPlaying = playingForWatchClock
                    )
                    // Prefer the largest known duration; MPV can report a shorter one transiently.
                    // The playerDuration check stays: lastKnownDuration can still hold the previous
                    // stream's value until it resets.
                    val effectiveDuration = maxOf(playerDuration, lastKnownDuration)
                    maybeRunMpvMidPlaybackStallWatchdog(
                        view = view,
                        positionMs = pos,
                        durationMs = effectiveDuration,
                        eofReached = eofNow,
                        pausedForCache = pausedForCacheNow
                    )
                    // Only while playing: the tick also runs while paused (#732), and a paused seek
                    // to the last moments must not end the title. mpv's own end of file still does.
                    val nearEnd = endDetectionArmed && playingNow && playerDuration > 0L &&
                        pos >= (effectiveDuration - PlayerNextEpisodeRules.NEAR_END_MS)
                    if (!eofNow) mpvEofSeenClear = true
                    val mpvEofReached = mpvEofSeenClear && eofNow
                    val naturalEnded = !view.isLiveStreamNow() && !isLiveForWatchProgress() && (nearEnd || mpvEofReached) && shouldTreatAsNaturalPlaybackCompletion(
                        hasRenderedFirstFrame = firstFrameReady,
                        hasFatalError = !_uiState.value.error.isNullOrBlank(),
                        durationMs = effectiveDuration,
                        positionMs = pos
                    )
                    val wasEnded = _uiState.value.playbackEnded
                    _uiState.update { state ->
                        state.copy(
                            isPlaying = playingNow,
                            isBuffering = if (naturalEnded) false else (!firstFrameReady || cacheBuffering),
                            showLoadingOverlay = if (state.loadingOverlayEnabled) !firstFrameReady else false,
                            // Snap the loading-logo fill to 100% once playback is
                            // ready so the logo finishes filling on dismissal.
                            loadingProgress = if (firstFrameReady && state.loadingProgress != null) 1f else state.loadingProgress,
                            playbackEnded = naturalEnded
                        )
                    }
                    updateMpvTracksOnTick()
                    updateActiveSkipInterval(pos)
                    maybeRestartScrobbleAfterSeekBack(isPlayingNow = playingNow && !cacheBuffering)
                    if (!_playbackTimeline.value.isLive) {
                        evaluatePostPlayOverlayVisibility(
                            positionMs = pos,
                            durationMs = playerDuration
                        )
                    }
                    if (naturalEnded && !wasEnded) {
                        // Short placeholders never set naturalEnded, so they cannot mark
                        // watched or auto-advance (see #2819).
                        handleNaturalPlaybackEnded()
                    }
                }
                reportServerPlayback()
                refreshChaptersOnTick()
                delay(500)
                continue
            }

            val exo = _exoPlayer
            val exoIdle = exo != null && !exo.isPlaying &&
                exo.playbackState != androidx.media3.common.Player.STATE_BUFFERING
            if (exoIdle && isInBackground) {
                // Paused behind another app: nothing on screen to update, so tick rarely.
                reportServerPlayback()
                delay(EXO_BACKGROUND_IDLE_TICK_MS)
                continue
            }
            exo?.let { player ->
                val pos = player.currentPosition.coerceAtLeast(0L)
                val playerDuration = player.duration
                if (playerDuration > lastKnownDuration) {
                    lastKnownDuration = playerDuration
                }
                val displayPosition = pendingPreviewSeekPosition ?: pos
                publishPlaybackTimeline(
                    currentPosition = displayPosition,
                    duration = playerDuration.coerceAtLeast(0L),
                    bufferedPosition = player.bufferedPosition.coerceAtLeast(displayPosition),
                    playerReportsLive = player.isCurrentMediaItemLive,
                    isPlaying = player.isPlaying
                )
                playbackAnalyticsDiagnostics.recordProgressSnapshot(
                    player = player,
                    hasRenderedFirstFrame = hasRenderedFirstFrame,
                    rebufferCount = rebufferCount,
                    rebufferTotalMs = rebufferTotalMs
                )
                updateActiveSkipInterval(pos)
                maybeRestartScrobbleAfterSeekBack(isPlayingNow = player.isPlaying)
                if (!_playbackTimeline.value.isLive) {
                    evaluatePostPlayOverlayVisibility(
                        positionMs = pos,
                        durationMs = playerDuration.coerceAtLeast(0L)
                    )
                }

                if (player.isPlaying) {
                    val now = System.currentTimeMillis()
                    if (now - lastBufferLogTimeMs >= 10_000) {
                        lastBufferLogTimeMs = now
                        val bufAhead = (player.bufferedPosition - player.currentPosition) / 1000
                        val loading = player.isLoading
                        val runtime = Runtime.getRuntime()
                        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                        val maxMb = runtime.maxMemory() / (1024 * 1024)
                        Log.d(PlayerRuntimeController.TAG, "BUFFER: ahead=${bufAhead}s, loading=$loading, heap=$usedMb/${maxMb}MB, pos=${pos / 1000}s")

                        if (FetchExoPlayerPerformanceHelper.shouldLogMemoryFootprint()) {
                            val defaultAllocator = _loadControl?.allocator as? androidx.media3.exoplayer.upstream.DefaultAllocator
                            val totalActiveBytes = defaultAllocator?.totalBytesAllocated?.toLong() ?: 0L
                            val activeMb = totalActiveBytes / (1024 * 1024)
                            Log.d("ExoMemory", "Allocator active: $activeMb MB")
                        }
                    }
                }
            }
            reportServerPlayback()
            refreshChaptersOnTick()
            // Paused with no scrub in progress: the position isn't moving, so a slower tick will do.
            delay(if (exoIdle && pendingPreviewSeekPosition == null) EXO_PAUSED_TICK_MS else 500L)
        }
    }
}

private const val EXO_PAUSED_TICK_MS = 1_000L
private const val EXO_BACKGROUND_IDLE_TICK_MS = 2_000L

/**
 * Whether mpv is waiting for data. `core-idle` is also true for a plain pause and for the
 * keep-open pause at the end of the file, so on its own it is not buffering
 * (TheShield2594/fetch#732): only an unpaused core that is idle before the end is.
 */
/**
 * Whether mpv shows the current file's first frame. Not `time-pos > 0`: with `start=+X` mpv reports
 * the resume point as soon as the file opens, before anything decodes (#730). playback-restart comes
 * once the first frame is up; a playing core that is not idle (or a paused, loaded one) is there too.
 */
internal fun isMpvFirstFrameReady(
    playbackRestarted: Boolean,
    playingUnbuffered: Boolean,
    readyWhilePaused: Boolean,
    durationMs: Long
): Boolean = playbackRestarted || ((playingUnbuffered || readyWhilePaused) && durationMs > 0L)

internal fun isMpvBuffering(
    pausedForCache: Boolean,
    coreIdle: Boolean,
    paused: Boolean,
    eofReached: Boolean
): Boolean = pausedForCache || (coreIdle && !paused && !eofReached)

internal fun PlayerRuntimeController.stopProgressUpdates() {
    progressJob?.cancel()
    progressJob = null
}

internal fun PlayerRuntimeController.startWatchProgressSaving() {
    watchProgressSaveJob?.cancel()
    watchProgressSaveJob = scope.launch {
        while (isActive) {
            delay(WATCH_PROGRESS_SAVE_INTERVAL_MS)
            saveWatchProgressIfNeeded()
        }
    }
}

internal fun PlayerRuntimeController.stopWatchProgressSaving() {
    watchProgressSaveJob?.cancel()
    watchProgressSaveJob = null
}

internal fun PlayerRuntimeController.saveWatchProgressIfNeeded() {
    if (!hasRenderedFirstFrame) return
    if (isLiveForWatchProgress()) return
    val currentPosition = currentPlaybackPositionMs() ?: return
    val duration = getEffectiveDuration(currentPosition)
    // Don't save progress for very short streams (< 2:01) — these are
    // typically error/warning messages or "stream not ready" placeholders that
    // would incorrectly mark content as watched when the user exits.
    if (isShortPlaceholderDuration(duration)) return

    if (kotlin.math.abs(currentPosition - lastSavedPosition) >= saveThresholdMs) {
        lastSavedPosition = currentPosition
        saveWatchProgressInternal(currentPosition, duration, WatchProgressSaveReason.PLAYBACK, syncRemote = false)
    }
}

internal fun PlayerRuntimeController.saveWatchProgress(reason: WatchProgressSaveReason) {
    if (!hasRenderedFirstFrame) return
    if (isLiveForWatchProgress()) return
    val currentPosition = currentPlaybackPositionMs() ?: return
    val duration = getEffectiveDuration(currentPosition)
    if (isShortPlaceholderDuration(duration)) return
    saveWatchProgressInternal(currentPosition, duration, reason)
}

internal fun PlayerRuntimeController.getEffectiveDuration(position: Long): Long {
    val playerDuration = currentPlaybackDurationMs()
    val effectiveDuration = maxOf(playerDuration, lastKnownDuration)
    if (effectiveDuration <= 0L) return 0L

    val isEnded = if (isUsingMpvEngine()) {
        position >= (effectiveDuration - 500L)
    } else {
        _exoPlayer?.playbackState == Player.STATE_ENDED
    }
    if (!isEnded && effectiveDuration < position) return 0L

    return effectiveDuration
}

private fun PlayerRuntimeController.isShortPlaceholderStream(): Boolean {
    // Judged a stand-in clip by name or by length against the runtime (#969).
    if (currentStreamUrl == placeholderStreamUrl) return true
    val position = currentPlaybackPositionMs() ?: return false
    return isShortPlaceholderDuration(getEffectiveDuration(position))
}

/**
 * Handles a natural end-of-playback event for ExoPlayer / MPV.
 *
 * Short debrid placeholders and fatal-error states must not mark the episode
 * watched or trigger auto-play next.
 */
internal fun PlayerRuntimeController.handleNaturalPlaybackEnded() {
    // A live channel never finishes: an end there is a dropped stream (see reconnectEndedLiveStream).
    if (isLiveForWatchProgress()) return
    val position = currentPlaybackPositionMs() ?: 0L
    val duration = getEffectiveDuration(position)
    val hasFatalError = !_uiState.value.error.isNullOrBlank()
    if (!shouldTreatAsNaturalPlaybackCompletion(
            hasRenderedFirstFrame = hasRenderedFirstFrame,
            hasFatalError = hasFatalError,
            durationMs = duration,
            positionMs = position
        )
    ) {
        Log.i(
            PlayerRuntimeController.TAG,
            "Ignoring non-natural ENDED: firstFrame=$hasRenderedFirstFrame " +
                "error=$hasFatalError durationMs=$duration positionMs=$position"
        )
        // Prevent PlayerScreen from dispatching onPlaybackEnded / next-episode navigation.
        _uiState.update { it.copy(playbackEnded = false) }
        nextEpisodeAutoPlayJob?.cancel()
        nextEpisodeAutoPlayJob = null
        return
    }

    emitCompletionScrobbleStop(progressPercent = 99.5f)
    saveWatchProgress(WatchProgressSaveReason.NATURAL_END)
    // "End of this title": nothing follows it, the player closes. Set before the screen sees
    // playbackEnded, so it takes this exit rather than the next episode.
    if (stopForSleepTimerAtEnd()) return
    resetPostPlayStateAfterPlaybackEnded()
}

/**
 * Cancels any in-flight next-episode auto-play / still-watching prompt when a
 * fatal player error is shown. Callers should also clear [PlayerUiState.playbackEnded]
 * and [PlayerUiState.postPlayMode] in the same state update as the error message.
 */
internal fun PlayerRuntimeController.cancelNextEpisodeAutoPlayOnFatalError() {
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null
}

internal fun PlayerRuntimeController.currentWatchProgress(
    parentContentId: String,
    parentContentType: String,
    position: Long,
    duration: Long,
    lastWatched: Long
) = WatchProgress(
    contentId = parentContentId,
    contentType = parentContentType,
    name = contentName ?: title,
    poster = poster,
    backdrop = backdrop,
    logo = logo,
    videoId = currentVideoId ?: parentContentId,
    season = currentSeason,
    episode = currentEpisode,
    episodeTitle = currentEpisodeTitle,
    position = position,
    duration = duration,
    lastWatched = lastWatched
)

/**
 * A live stream has no position to come back to: saving one fills Continue Watching with
 * channels and reopens them behind the live edge (TheShield2594/fetch#632). The player's live
 * signal covers live-TV addons whatever type they declare.
 */
internal fun PlayerRuntimeController.isLiveForWatchProgress(): Boolean =
    _playbackTimeline.value.isLive || LivePlaybackUiPolicy.isLiveContent(contentType, contentId)

internal fun PlayerRuntimeController.saveWatchProgressInternal(
    position: Long,
    duration: Long,
    reason: WatchProgressSaveReason,
    syncRemote: Boolean = true
) {
    if (isLiveForWatchProgress()) return
    // A stand-in clip's position is not the title's progress, even one long enough to pass the
    // short-duration test; the flush before a failover switch comes through here too (#969).
    if (currentStreamUrl == placeholderStreamUrl) return
    val parentContentId = contentId?.takeIf { it.isNotEmpty() } ?: return
    val parentContentType = contentType?.takeIf { it.isNotEmpty() } ?: return

    if (position < 1000) return

    val fallbackPercent = if (duration <= 0L) 5f else null

    val progress = currentWatchProgress(parentContentId, parentContentType, position, duration, System.currentTimeMillis())
        .copy(progressPercent = fallbackPercent)
    // Reaching the credits marker finishes the title even before the length-based threshold.
    val finishedByCredits = duration > 0L && isPlaybackFinishedAt(position, duration)
    // With no known length the stored percent is a placeholder, so only the natural end can finish it.
    val finishedWithUnknownDuration = duration <= 0L && reason == WatchProgressSaveReason.NATURAL_END

    // The flags belong to the item playing now. Capture which one that is before suspending; if the
    // stream changes while this save waits, it still saves the old item but leaves the flags alone.
    val flagsGeneration = watchProgressFlagsGeneration
    val markedAtRequest = hasMarkedCurrentEpisodeCompleted
    val finalAtRequest = currentEpisodeCompletionIsFinal

    // Saves run one at a time, in the order they were requested: a below-threshold save decided
    // just before the natural end must not land after the completion and replace it.
    scope.launch(kotlinx.coroutines.NonCancellable) { watchProgressSaveMutex.withLock {
        val effectiveContentId = watchProgressRepository.normalizeParentContentId(
            parentContentId = progress.contentId,
            videoId = progress.videoId,
            profileId = profileId
        )
        val normalizedProgress = progress.copy(contentId = effectiveContentId)
        val ownsFlags = flagsGeneration == watchProgressFlagsGeneration
        val alreadyMarked = if (ownsFlags) hasMarkedCurrentEpisodeCompleted else markedAtRequest
        val action = watchProgressSaveAction(
            reachedEnd = normalizedProgress.isCompleted() || finishedByCredits || finishedWithUnknownDuration,
            reason = reason,
            alreadyMarkedCompleted = alreadyMarked,
            completionMarkIsFinal = if (ownsFlags) currentEpisodeCompletionIsFinal else finalAtRequest
        )
        when (action) {
            WatchProgressSaveAction.MARK_COMPLETED -> {
                if (!alreadyMarked) {
                    if (ownsFlags) {
                        hasMarkedCurrentEpisodeCompleted = true
                        currentEpisodeCompletionIsFinal = reason == WatchProgressSaveReason.NATURAL_END
                    }
                    watchProgressRepository.markAsCompleted(
                        normalizedProgress,
                        profileId = profileId,
                        broadcastTrackingHistory = false
                    )
                } else if (ownsFlags && reason == WatchProgressSaveReason.NATURAL_END) {
                    currentEpisodeCompletionIsFinal = true
                }
                runSuspendCatching { tvRecommendationManager.onProgressRemoved(normalizedProgress.contentId) }
            }
            WatchProgressSaveAction.SAVE_IN_PROGRESS -> {
                // A completion marked when the app went to the background is withdrawn once
                // playback carries on below the threshold, so the title keeps a resume point.
                if (ownsFlags) {
                    hasMarkedCurrentEpisodeCompleted = false
                    currentEpisodeCompletionIsFinal = false
                }
                watchProgressRepository.saveProgress(
                    normalizedProgress,
                    profileId = profileId,
                    syncRemote = syncRemote
                )
                runSuspendCatching { tvRecommendationManager.updateSingleWatchNextProgram(normalizedProgress) }
            }
            WatchProgressSaveAction.SKIP -> Unit
        }
    } }
}

/** What a progress save is for; only the end of playback or leaving the player may mark watched. */
internal enum class WatchProgressSaveReason {
    /** Periodic, pause and seek saves: they move the resume point and never mark watched. */
    PLAYBACK,

    /** Playback reached the end by itself. */
    NATURAL_END,

    /** The player is closing, switching source, or going to the background. */
    LEAVING
}

internal enum class WatchProgressSaveAction { MARK_COMPLETED, SAVE_IN_PROGRESS, SKIP }

/**
 * Decides what a progress save does (TheShield2594/fetch#690).
 *
 * - Past the watched threshold, only [WatchProgressSaveReason.NATURAL_END] and
 *   [WatchProgressSaveReason.LEAVING] mark the title watched. A playback save there is skipped,
 *   so the last resume point below the threshold stays and a seek back can still be saved.
 * - Below the threshold, progress is saved unless the title was marked at its natural end in
 *   this session: the player can then report stale position/duration values (e.g. duration=0 →
 *   fallbackPercent=5) that would overwrite the completed entry and push a low value to remote.
 *   A mark made when leaving (the app went to the background) is not final: playback that
 *   carries on below the threshold saves its position again.
 */
internal fun watchProgressSaveAction(
    reachedEnd: Boolean,
    reason: WatchProgressSaveReason,
    alreadyMarkedCompleted: Boolean,
    completionMarkIsFinal: Boolean
): WatchProgressSaveAction = when {
    reachedEnd && reason == WatchProgressSaveReason.PLAYBACK -> WatchProgressSaveAction.SKIP
    reachedEnd -> WatchProgressSaveAction.MARK_COMPLETED
    !alreadyMarkedCompleted -> WatchProgressSaveAction.SAVE_IN_PROGRESS
    completionMarkIsFinal -> WatchProgressSaveAction.SKIP
    reason == WatchProgressSaveReason.NATURAL_END -> WatchProgressSaveAction.SKIP
    else -> WatchProgressSaveAction.SAVE_IN_PROGRESS
}

internal fun PlayerRuntimeController.currentPlaybackProgressPercent(): Float {
    if (!hasRenderedFirstFrame) return 0f
    val position = currentPlaybackPositionMs() ?: return 0f
    // Same duration the saved progress uses: a duration shorter than the position
    // is unknown, not 100%, or a stop scrobble marks the episode watched on Trakt.
    val duration = getEffectiveDuration(position)
    if (duration <= 0L) return 0f
    return ((position.toFloat() / duration.toFloat()) * 100f).coerceIn(0f, 100f)
}

internal fun PlayerRuntimeController.refreshScrobbleItem() {
    currentScrobbleItem = buildScrobbleItem()
    hasSentScrobbleStartForCurrentItem = false
    hasRequestedScrobbleStartForCurrentItem = false
    scrobbleStartRequestGeneration++
    hasSentCompletionScrobbleForCurrentItem = false
    logScrobbleDiagnostic("item_refreshed")
}

internal fun PlayerRuntimeController.buildScrobbleItem(): TrackingMediaReference? {
    val rawContentId = contentId ?: return null
    val isServerItem = ServerItemRef.isServerId(rawContentId)
    val parentMetaId = if (isServerItem) serverImdbId(rawContentId) ?: return null else rawContentId
    val reference = buildTrackingMediaReference(
        contentType = contentType ?: "movie",
        parentMetaId = parentMetaId,
        videoId = currentVideoId.takeUnless { isServerItem },
        title = contentName ?: title,
        releaseInfo = year,
        seasonNumber = currentSeason,
        episodeNumber = currentEpisode,
        episodeTitle = currentEpisodeTitle
    )
    return reference.takeIf { media ->
        media.hasResolvableIdentity &&
            (media.kind == TrackingMediaKind.MOVIE ||
                media.kind == TrackingMediaKind.ANIME ||
                media.episode != null)
    }
}

/**
 * A start skipped because playback resumed at or past 80% is sent once the user seeks back below it
 * and plays on, as [emitScrobbleStart] promises. Not after a completion scrobble: that one already
 * recorded the watch.
 */
internal fun PlayerRuntimeController.maybeRestartScrobbleAfterSeekBack(isPlayingNow: Boolean) {
    if (!isPlayingNow || userPausedManually || !hasRenderedFirstFrame) return
    if (hasRequestedScrobbleStartForCurrentItem || hasSentCompletionScrobbleForCurrentItem) return
    if (currentPlaybackProgressPercent() >= 80f) return
    emitScrobbleStart()
}

internal fun PlayerRuntimeController.emitScrobbleStart() {
    logScrobbleDiagnostic("start_evaluated")
    // A live channel is never scrobbled (docs/architecture/watch-sync.md), whatever type its addon
    // gave it: today a channel is only left out because it has no episode to report.
    if (isLiveForWatchProgress()) {
        logScrobbleDiagnostic("start_skipped", "reason=live")
        return
    }
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("start_skipped", "reason=short_placeholder")
        return
    }
    if (hasRequestedScrobbleStartForCurrentItem) {
        logScrobbleDiagnostic("start_skipped", "reason=already_requested")
        return
    }

    // Don't start a new Trakt scrobble session if playback resumes at ≥80%.
    // This avoids creating a duplicate history entry when the user continues
    // watching something already marked as watched. If the user seeks back
    // below 80%, the next progress update will re-trigger scrobble start.
    val currentProgress = currentPlaybackProgressPercent()
    if (currentProgress >= 80f) {
        logScrobbleDiagnostic("start_skipped", "reason=completion_threshold progress=$currentProgress")
        return
    }

    hasRequestedScrobbleStartForCurrentItem = true
    val requestGeneration = ++scrobbleStartRequestGeneration
    logScrobbleDiagnostic("start_queued", "requestGeneration=$requestGeneration")
    scope.launch {
        // Wait for the episode mapping to finish (with its own timeout) so that
        // the scrobble start is sent with the correct season/episode number.
        traktMappingJob?.join()
        currentScrobbleItem = buildScrobbleItem()
        val item = currentScrobbleItem
        if (item == null) {
            logScrobbleDiagnostic("start_cancelled", "reason=no_scrobble_item requestGeneration=$requestGeneration")
            return@launch
        }
        if (requestGeneration != scrobbleStartRequestGeneration || !hasRequestedScrobbleStartForCurrentItem) {
            logScrobbleDiagnostic("start_cancelled", "reason=stale_before_dispatch requestGeneration=$requestGeneration")
            return@launch
        }
        val progressPercent = currentPlaybackProgressPercent()
        logScrobbleDiagnostic("start_dispatching", "requestGeneration=$requestGeneration progress=$progressPercent")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.START,
            event = TrackingScrobbleEvent(item, progressPercent.toDouble(), profileId)
        )
        logScrobbleDiagnostic(
            "start_dispatched",
            "requestGeneration=$requestGeneration failures=${failures.map { it.providerId.storageId }}"
        )
        if (requestGeneration != scrobbleStartRequestGeneration || !hasRequestedScrobbleStartForCurrentItem) {
            logScrobbleDiagnostic("start_not_recorded", "reason=stale_after_dispatch requestGeneration=$requestGeneration")
            return@launch
        }
        hasSentScrobbleStartForCurrentItem = true
        logScrobbleDiagnostic("start_recorded", "requestGeneration=$requestGeneration")
    }
}

internal fun PlayerRuntimeController.emitScrobbleStop(progressPercent: Float? = null) {
    logScrobbleDiagnostic("stop_evaluated", "providedProgress=${progressPercent ?: "none"}")
    // A live channel is never scrobbled (docs/architecture/watch-sync.md), whatever type its addon
    // gave it: today a channel is only left out because it has no episode to report.
    if (isLiveForWatchProgress()) {
        logScrobbleDiagnostic("stop_skipped", "reason=live")
        return
    }
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("stop_skipped", "reason=short_placeholder")
        return
    }
    val item = currentScrobbleItem
    if (item == null) {
        logScrobbleDiagnostic("stop_skipped", "reason=no_scrobble_item")
        return
    }

    val provided = progressPercent
    if (!hasRequestedScrobbleStartForCurrentItem && (provided ?: 0f) < 80f) {
        logScrobbleDiagnostic("stop_skipped", "reason=no_active_scrobble providedProgress=${provided ?: "none"}")
        return
    }

    val percent = provided ?: currentPlaybackProgressPercent()
    logScrobbleDiagnostic("stop_queued", "progress=$percent")
    scope.launch(kotlinx.coroutines.NonCancellable) {
        logScrobbleDiagnostic("stop_dispatching", "progress=$percent")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.STOP,
            event = TrackingScrobbleEvent(item, percent.toDouble(), profileId)
        )
        logScrobbleDiagnostic("stop_dispatched", "progress=$percent failures=${failures.map { it.providerId.storageId }}")
    }
    scrobbleStartRequestGeneration++
    hasRequestedScrobbleStartForCurrentItem = false
    hasSentScrobbleStartForCurrentItem = false
    logScrobbleDiagnostic("stop_state_reset", "progress=$percent")
}

internal fun PlayerRuntimeController.emitScrobblePause(progressPercent: Float? = null) {
    logScrobbleDiagnostic("pause_evaluated", "providedProgress=${progressPercent ?: "none"}")
    // A live channel is never scrobbled (docs/architecture/watch-sync.md), whatever type its addon
    // gave it: today a channel is only left out because it has no episode to report.
    if (isLiveForWatchProgress()) {
        logScrobbleDiagnostic("pause_skipped", "reason=live")
        return
    }
    if (isShortPlaceholderStream()) {
        logScrobbleDiagnostic("pause_skipped", "reason=short_placeholder")
        return
    }
    val item = currentScrobbleItem
    if (item == null) {
        logScrobbleDiagnostic("pause_skipped", "reason=no_scrobble_item")
        return
    }

    val percent = progressPercent ?: currentPlaybackProgressPercent()
    if (!shouldSendPauseScrobble(hasRequestedScrobbleStartForCurrentItem, percent)) {
        logScrobbleDiagnostic(
            "pause_skipped",
            "reason=policy active=$hasRequestedScrobbleStartForCurrentItem progress=$percent"
        )
        return
    }
    logScrobbleDiagnostic("pause_queued", "progress=$percent")
    scope.launch(kotlinx.coroutines.NonCancellable) {
        logScrobbleDiagnostic("pause_dispatching", "progress=$percent")
        val failures = trackingScrobbleCoordinator.scrobble(
            action = TrackingScrobbleAction.PAUSE,
            event = TrackingScrobbleEvent(item, percent.toDouble(), profileId)
        )
        logScrobbleDiagnostic("pause_dispatched", "progress=$percent failures=${failures.map { it.providerId.storageId }}")
    }
    scrobbleStartRequestGeneration++
    hasRequestedScrobbleStartForCurrentItem = false
    hasSentScrobbleStartForCurrentItem = false
    logScrobbleDiagnostic("pause_state_reset", "progress=$percent")
}

internal fun PlayerRuntimeController.emitCompletionScrobbleStop(progressPercent: Float) {
    if (progressPercent < 80f || hasSentCompletionScrobbleForCurrentItem) return
    hasSentCompletionScrobbleForCurrentItem = true
    emitScrobbleStop(progressPercent = progressPercent)
}

internal fun PlayerRuntimeController.emitStopScrobbleForCurrentProgress() {
    val progressPercent = currentPlaybackProgressPercent()
    val position = if (hasRenderedFirstFrame) currentPlaybackPositionMs() else null
    val finishedLocally = position != null && isPlaybackFinishedAt(position, getEffectiveDuration(position))
    when (val exit = exitScrobbleFor(hasRequestedScrobbleStartForCurrentItem, progressPercent, finishedLocally)) {
        ExitScrobble.None -> logScrobbleDiagnostic(
            "stop_current_skipped",
            "reason=policy active=$hasRequestedScrobbleStartForCurrentItem progress=$progressPercent"
        )
        is ExitScrobble.StopInProgress -> emitScrobbleStop(progressPercent = exit.percent)
        is ExitScrobble.PauseInProgress -> emitScrobblePause(progressPercent = exit.percent)
        is ExitScrobble.StopWatched -> emitCompletionScrobbleStop(progressPercent = exit.percent)
    }
}

internal fun PlayerRuntimeController.emitPauseScrobbleForCurrentProgress() {
    emitScrobblePause(progressPercent = currentPlaybackProgressPercent())
}

internal fun PlayerRuntimeController.emitSeekScrobbleRestart(progressPercent: Float) {
    if (progressPercent < 1f || progressPercent >= 80f) return
    if (isShortPlaceholderStream()) return
    val item = currentScrobbleItem ?: return
    if (!hasRequestedScrobbleStartForCurrentItem) return
    scope.launch {
        trackingScrobbleCoordinator.scrobbleSeek(
            action = TrackingScrobbleAction.STOP,
            event = TrackingScrobbleEvent(item, progressPercent.toDouble(), profileId)
        )
        if (isPlaybackCurrentlyPlaying()) {
            trackingScrobbleCoordinator.scrobbleSeek(
                action = TrackingScrobbleAction.START,
                event = TrackingScrobbleEvent(item, currentPlaybackProgressPercent().toDouble(), profileId)
            )
        }
    }
}

/**
 * The position to carry into a source the user picks mid-playback, or null before anything has
 * played. Zero is kept: a user back at the start should not be sent to older saved progress.
 */
internal fun PlayerRuntimeController.livePositionForSourceSwitch(): Long? {
    if (!hasRenderedFirstFrame) return null
    return currentPlaybackPositionMs()?.coerceAtLeast(0L)
}

internal fun PlayerRuntimeController.flushPlaybackSnapshotForSwitchOrExit() {
    logScrobbleDiagnostic("flush_switch_or_exit")
    emitStopScrobbleForCurrentProgress()
    saveWatchProgress(WatchProgressSaveReason.LEAVING)
}

internal fun PlayerRuntimeController.logScrobbleDiagnostic(
    stage: String,
    detail: String = ""
) {
    val item = currentScrobbleItem?.scrobbleDiagnosticIdentity() ?: "media=none"
    Log.d(
        TRACKING_SCROBBLE_DIAGNOSTIC_TAG,
        "player stage=$stage engine=$currentInternalPlayerEngine uiPlaying=${_uiState.value.isPlaying} " +
            "requested=$hasRequestedScrobbleStartForCurrentItem sent=$hasSentScrobbleStartForCurrentItem " +
            "generation=$scrobbleStartRequestGeneration $item $detail".trim()
    )
}

internal fun PlayerRuntimeController.scheduleProgressSyncAfterSeek() {
    seekProgressSyncJob?.cancel()
    seekProgressSyncJob = scope.launch {
        delay(seekProgressSyncDebounceMs)
        // A seek only moves the resume point. Landing in the credits must not mark the title
        // watched: an overshot fast-forward is followed by a seek back (TheShield2594/fetch#690).
        saveWatchProgress(WatchProgressSaveReason.PLAYBACK)

        val progressPercent = currentPlaybackProgressPercent()
        emitSeekScrobbleRestart(progressPercent = progressPercent)
    }
}

/**
 * How long the controls stay up after the last key press while playing. 3s was too short to read
 * the spec line from across the room; the design's 4s keeps them out of the picture sooner while
 * still leaving time to read it.
 */
internal val PLAYER_CONTROLS_AUTO_HIDE_MS = com.fetch.tv.ui.theme.FetchMotion.tokens.durations.playerControlsAutoHide.toLong()

/** Applies [newMode] as the picture's aspect, shows its name briefly, and saves it for this device. */
private fun PlayerRuntimeController.applyAspectMode(newMode: AspectMode) {
    val previous = _uiState.value.aspectMode
    val label = aspectModeLabel(newMode, context::getString)
    Log.d(PlayerRuntimeController.TAG, "Aspect mode set by user: $previous -> $newMode ($label)")
    _uiState.update {
        it.copy(
            aspectMode = newMode,
            showAspectRatioIndicator = true,
            aspectRatioIndicatorText = label
        )
    }
    scope.launch {
        Log.d(PlayerRuntimeController.TAG, "Persisting aspect mode: $newMode")
        deviceLocalPlayerPreferences.setAspectMode(newMode)
    }
    hideAspectRatioIndicatorJob?.cancel()
    hideAspectRatioIndicatorJob = scope.launch {
        delay(1500)
        _uiState.update { it.copy(showAspectRatioIndicator = false) }
    }
}

fun PlayerRuntimeController.scheduleHideControls() {
    hideControlsJob?.cancel()
    hideControlsJob = scope.launch {
        // A screen reader needs longer to read a control out than a glance takes.
        delay(com.fetch.tv.ui.theme.controlsAutoHideDelayMs(controlsAutoHideMsSetting, com.fetch.tv.ui.theme.isScreenReaderOn(context)))
        if (_uiState.value.isPlaying && !_uiState.value.hasOpenOverlay) {
            _uiState.update { it.copy(showControls = false) }
        }
    }
}

internal fun PlayerRuntimeController.showSubtitleDelayOverlay() {
    hideControlsJob?.cancel()
    _uiState.update {
        it.copy(
            activeOverlay = PlayerOverlay.SUBTITLE_DELAY,
            showControls = false,
            choiceDialog = null
        )
    }
    scheduleHideSubtitleDelayOverlay()
}

internal fun PlayerRuntimeController.hideSubtitleDelayOverlay() {
    hideSubtitleDelayOverlayJob?.cancel()
    hideSubtitleDelayOverlayJob = null
    _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.SUBTITLE_DELAY)) }
}

internal fun PlayerRuntimeController.adjustSubtitleDelay(deltaMs: Int) {
    adjustSubtitleDelay(deltaMs = deltaMs, showOverlay = true)
}

internal fun PlayerRuntimeController.adjustSubtitleDelay(deltaMs: Int, showOverlay: Boolean) {
    setSubtitleDelayMs(targetMs = _uiState.value.subtitleDelayMs + deltaMs, showOverlay = showOverlay)
}

internal fun PlayerRuntimeController.resetSubtitleDelay(showOverlay: Boolean = true) {
    setSubtitleDelayMs(targetMs = 0, showOverlay = showOverlay)
}

internal fun PlayerRuntimeController.setSubtitleDelayMs(targetMs: Int, showOverlay: Boolean = true) {
    val newDelayMs = targetMs.coerceIn(
        minimumValue = SUBTITLE_DELAY_MIN_MS,
        maximumValue = SUBTITLE_DELAY_MAX_MS
    )
    val currentState = _uiState.value
    val keepInlineInSubtitleOverlay = showOverlay && currentState.showSubtitleOverlay

    subtitleDelayUs.set(newDelayMs.toLong() * 1000L)
    if (isUsingMpvEngine()) {
        mpvView?.setSubtitleDelayMs(newDelayMs)
    }
    if (showOverlay) {
        _uiState.update {
            it.copy(
                subtitleDelayMs = newDelayMs,
                showControls = if (keepInlineInSubtitleOverlay) it.showControls else false,
                // Inline in the subtitle overlay the delay shows there; otherwise on its own.
                activeOverlay = if (keepInlineInSubtitleOverlay) it.activeOverlay else PlayerOverlay.SUBTITLE_DELAY
            )
        }
    } else {
        hideSubtitleDelayOverlayJob?.cancel()
        _uiState.update {
            it.copy(
                activeOverlay = it.activeOverlay.closing(PlayerOverlay.SUBTITLE_DELAY),
                subtitleDelayMs = newDelayMs,
            )
        }
    }

    refreshActiveSubtitleTrackAfterTimingChange()
    // Remember the delay so it survives to the next session (issue #1063). Only the delay: the
    // track choice is not this path's to rewrite (#691).
    persistSubtitleDelay()

    if (!showOverlay || keepInlineInSubtitleOverlay) {
        hideSubtitleDelayOverlayJob?.cancel()
        hideSubtitleDelayOverlayJob = null
    } else {
        scheduleHideSubtitleDelayOverlay()
    }
}

internal fun PlayerRuntimeController.scheduleHideSubtitleDelayOverlay() {
    hideSubtitleDelayOverlayJob?.cancel()
    hideSubtitleDelayOverlayJob = scope.launch {
        // Longer with a screen reader, as for the controls: hearing the value takes longer.
        delay(com.fetch.tv.ui.theme.controlsAutoHideDelayMs(SUBTITLE_DELAY_OVERLAY_TIMEOUT_MS, com.fetch.tv.ui.theme.isScreenReaderOn(context)))
        _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.SUBTITLE_DELAY)) }
    }
}

internal fun PlayerRuntimeController.schedulePauseOverlay() {
    pauseOverlayJob?.cancel()

    if (!_uiState.value.pauseOverlayEnabled || !hasRenderedFirstFrame || !userPausedManually) {
        _uiState.update { it.copy(showPauseOverlay = false) }
        return
    }

    _uiState.update { it.copy(showPauseOverlay = false) }
    pauseOverlayJob = scope.launch {
        delay(pauseOverlayDelayMs)
        val s = _uiState.value
        if (!s.isPlaying && s.pauseOverlayEnabled && s.error == null && !s.hasOpenOverlay) {
            _uiState.update { it.copy(showPauseOverlay = true, showControls = false) }
        }
    }
}

internal fun PlayerRuntimeController.cancelPauseOverlay() {
    pauseOverlayJob?.cancel()
    pauseOverlayJob = null
    _uiState.update { it.copy(showPauseOverlay = false) }
}

/**
 * Whether [this] comes from someone using the remote. Events that overlays and effects send on
 * their own (a timer hiding the parental guide or display-mode card, the screen acknowledging a
 * queued item) must not reset the pause-overlay timer or the unattended auto-play count.
 */
internal fun PlayerEvent.isUserInteraction(): Boolean = when (this) {
    PlayerEvent.OnParentalGuideHide,
    PlayerEvent.OnHideDisplayModeInfo,
    PlayerEvent.OnQueuePlaybackHandled -> false
    else -> true
}

fun PlayerRuntimeController.onUserInteraction() {
    // Someone is holding the remote, so the run of unattended auto-plays starts over.
    if (_uiState.value.postPlayMode !is PostPlayMode.StillWatching) consecutiveAutoPlayCount = 0
    if (_uiState.value.showPauseOverlay) {
        cancelPauseOverlay()
        showControlsTemporarily()
    } else if (pauseOverlayJob != null && !_uiState.value.isPlaying && userPausedManually) {
        schedulePauseOverlay()
    }
}

// The expanded "more actions" row holds the controls open, so resuming has to fold it
// or the controls never auto-hide (NuvioTV#3706).
private fun PlayerRuntimeController.collapseMoreActionsOnResume() {
    if (_uiState.value.showMoreDialog) {
        _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.MORE)) }
    }
}

fun PlayerRuntimeController.hideControls() {
    hideControlsJob?.cancel()
    _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.MORE), showControls = false, showSeekOverlay = false) }
}

fun PlayerRuntimeController.onEvent(event: PlayerEvent) {
    if (event.isUserInteraction()) {
        onUserInteraction()
    }
    when (event) {
        PlayerEvent.OnPlayPause -> {
            if (isUsingMpvEngine()) {
                val playing = isPlaybackCurrentlyPlaying()
                if (playing) {
                    userPausedManually = true
                    setPlaybackPaused(true)
                    // The tick keeps running while paused, as it does for ExoPlayer: it updates the
                    // buffered bar, skip markers after a seek, tracks and HDR state, the loading
                    // overlay, and reports the pause to media servers (TheShield2594/fetch#732).
                    stopWatchProgressSaving()
                    // Match ExoPlayer's onIsPlayingChanged: a paused app can be killed in the background.
                    saveWatchProgress(WatchProgressSaveReason.PLAYBACK)
                    emitPauseScrobbleForCurrentProgress()
                    schedulePauseOverlay()
                } else {
                    userPausedManually = false
                    cancelPauseOverlay()
                    collapseMoreActionsOnResume()
                    setPlaybackPaused(false)
                    startProgressUpdates()
                    startWatchProgressSaving()
                    scheduleHideControls()
                    emitScrobbleStart()
                }
            } else {
                _exoPlayer?.let { player ->
                    // isPlaying is false while buffering; playWhenReady is the user's intent.
                    if (player.playWhenReady) {
                        userPausedManually = true
                        player.pause()
                        schedulePauseOverlay()
                    } else {
                        userPausedManually = false
                        cancelPauseOverlay()
                        collapseMoreActionsOnResume()
                        player.play()
                    }
                }
            }
            showControlsTemporarily()
        }
        PlayerEvent.OnPlay -> {
            // Behind "That's all for today" only a parent's added time resumes: a play from the
            // MediaSession or a media key used to start playback under the modal (#768).
            if (_uiState.value.screenTimeBlock != null) return
            if (!hasActivePlayIntent()) onEvent(PlayerEvent.OnPlayPause)
        }
        PlayerEvent.OnPause -> {
            // An explicit pause (remote, media keys, MediaSession) also cancels mpv's resume after
            // a transient audio focus loss, even when focus already paused it (#766).
            mpvAudioFocus?.cancelPendingResume()
            if (hasActivePlayIntent()) onEvent(PlayerEvent.OnPlayPause)
        }
        PlayerEvent.OnSeekForward -> {
            if (isLiveSeekBlocked()) return
            onEvent(PlayerEvent.OnSeekBy(deltaMs = seekStepsSetting.deltaMs(forward = true)))
        }
        PlayerEvent.OnSeekBackward -> {
            if (isLiveSeekBlocked()) return
            onEvent(PlayerEvent.OnSeekBy(deltaMs = seekStepsSetting.deltaMs(forward = false)))
        }
        is PlayerEvent.OnSeekBy -> {
            if (isLiveSeekBlocked()) return
            pendingPreviewSeekPosition = null
            val current = currentPlaybackPositionMs() ?: 0L
            // mpv reports 0 until the duration is known; treat that as unknown, not as a 0 ms cap.
            val maxDuration = currentPlaybackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = seekTargetWithEndGuard(current, current + event.deltaMs, maxDuration)
            // A step from the buttons or the FF/Rewind keys lands where it says: snapping to a
            // keyframe could move a 10 s step by several seconds either way.
            seekPlaybackTo(target, SeekParameters.EXACT)
            updatePlaybackTimeline(currentPosition = target)
            updateSeekFeedback(originMs = current, targetMs = target, committed = true)
            scheduleProgressSyncAfterSeek()
            if (_uiState.value.showControls) {
                showControlsTemporarily()
            } else {
                showSeekOverlayTemporarily()
            }
        }
        is PlayerEvent.OnPreviewSeekBy -> {
            if (isLiveSeekBlocked()) return
            // mpv reports 0 until the duration is known; treat that as unknown, not as a 0 ms cap.
            val maxDuration = currentPlaybackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
            val playingPosition = currentPlaybackPositionMs()?.coerceAtLeast(0L) ?: 0L
            val basePosition = pendingPreviewSeekPosition ?: playingPosition
            val target = seekTargetWithEndGuard(basePosition, basePosition + event.deltaMs, maxDuration)
            pendingPreviewSeekPosition = target
            updatePlaybackTimeline(currentPosition = target)
            // A held seek that has sped up past the configured step says how far each repeat goes.
            val step = kotlin.math.abs(event.deltaMs)
            val rampedStep = step.takeIf { it > seekStepsSetting.stepMs(forward = event.deltaMs > 0) }
            updateSeekFeedback(originMs = playingPosition, targetMs = target, committed = false, stepMs = rampedStep)
            if (_uiState.value.showControls) {
                showControlsTemporarily()
                dropPreviewSeekIfNeverCommitted()
            } else {
                showSeekOverlayUntilCommit()
            }
        }
        PlayerEvent.OnCommitPreviewSeek,
        PlayerEvent.OnCommitKeySeek -> {
            if (isLiveSeekBlocked()) return
            val requested = pendingPreviewSeekPosition
            if (requested != null) {
                val target = requested
                // Exact for the D-pad too, as for the buttons and FF/Rewind keys: a keyframe snap
                // could land seconds away from the time the bubble showed (#776).
                seekPlaybackTo(target, SeekParameters.EXACT)
                updatePlaybackTimeline(currentPosition = target)
                updateSeekFeedback(originMs = target, targetMs = target, committed = true)
                pendingPreviewSeekPosition = null
                scheduleProgressSyncAfterSeek()
                if (_uiState.value.showControls) {
                    showControlsTemporarily()
                } else {
                    showSeekOverlayTemporarily()
                }
            }
        }
        PlayerEvent.OnGoLive -> {
            pendingPreviewSeekPosition = null
            seekToLiveEdge()
            // The engine's own distance from the edge is measured again once it lands (#714).
            liveEdgeTracker.reset()
            if (_uiState.value.isPlaying.not()) onEvent(PlayerEvent.OnPlay)
            showControlsTemporarily()
        }
        is PlayerEvent.OnSeekTo -> {
            if (isLiveSeekBlocked()) return
            pendingPreviewSeekPosition = null
            val origin = currentPlaybackPositionMs()?.coerceAtLeast(0L) ?: 0L
            // Same bounds as OnSeekBy; mpv reports 0 until the duration is known, so 0 is unknown.
            val maxDuration = currentPlaybackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE
            val target = seekTargetWithEndGuard(origin, event.position, maxDuration)
            seekPlaybackTo(target, SeekParameters.CLOSEST_SYNC)
            updatePlaybackTimeline(currentPosition = target)
            updateSeekFeedback(originMs = origin, targetMs = target, committed = true)
            scheduleProgressSyncAfterSeek()
            if (_uiState.value.showControls) {
                showControlsTemporarily()
            } else {
                showSeekOverlayTemporarily()
            }
        }
        is PlayerEvent.OnSelectAudioTrack -> {
            if (_uiState.value.serverAudioTracks.isNotEmpty()) {
                selectServerAudio(event.index)
            } else {
                rememberAudioSelection(event.index)
                selectAudioTrack(event.index)
                // Whether subtitles are needed depends on the audio language, so a subtitle the
                // player picked by itself is picked again for the new audio (#771). A subtitle
                // the user chose stays.
                if (!isUserExplicitSubtitleSelection) {
                    autoSubtitleSelected = false
                    _uiState.update { it.copy(selectedAudioTrackIndex = event.index) }
                    tryAutoSelectPreferredSubtitleFromAvailableTracks()
                } else if (subtitleDisabledByPersistedPreference) {
                    _uiState.update { it.copy(selectedAudioTrackIndex = event.index) }
                    showForcedNarrativeSubtitleWhileOff()
                }
            }
            // The Audio panel stays open after a pick, as the Subtitles panel does (#772): one
            // behaviour for both, and another track can be tried straight away. Back closes it.
            _uiState.update {
                it.copy(
                    activeOverlay = it.activeOverlay.closing(PlayerOverlay.SUBTITLE_DELAY, PlayerOverlay.SUBTITLE_TIMING)
                )
            }
        }
        is PlayerEvent.OnSetAudioDelayMs -> {
            applyAudioDelay(event.delayMs)
        }
        is PlayerEvent.OnSetAudioAmplificationDb -> {
            val clampedDb = event.db.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
            applyAudioAmplification(clampedDb)
            if (_uiState.value.persistAudioAmplification) {
                scope.launch {
                    playerSettingsDataStore.setAudioAmplificationDb(clampedDb)
                }
            }
        }
        is PlayerEvent.OnSetPersistAudioAmplification -> {
            val currentDb = _uiState.value.audioAmplificationDb
            val currentCenterMixDb = _uiState.value.centerMixLevelDb
            _uiState.update { it.copy(persistAudioAmplification = event.enabled) }
            scope.launch {
                playerSettingsDataStore.setPersistAudioAmplification(
                    enabled = event.enabled,
                    dbToPersist = if (event.enabled) currentDb else null,
                    centerMixDbToPersist = if (event.enabled) currentCenterMixDb else null
                )
            }
        }
        is PlayerEvent.OnSetCenterMixLevelDb -> {
            val clampedDb = event.db.coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
            applyCenterMixLevel(clampedDb)
            if (_uiState.value.persistAudioAmplification) {
                scope.launch {
                    playerSettingsDataStore.setCenterMixLevelDb(clampedDb)
                }
            }
        }
        is PlayerEvent.OnSetNightMode -> {
            applyNightMode(event.enabled)
            // A setting like any other (it is on Settings > Audio too), so always saved.
            scope.launch {
                playerSettingsDataStore.setNightModeEnabled(event.enabled)
            }
        }
        is PlayerEvent.OnSelectSubtitleTrack -> {
            autoSubtitleSelected = true
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            resetSubtitleAutoSyncState()
            cancelAutomaticSubtitleSync() // AutoSync hook
            if (_uiState.value.serverSubtitleTracks.isNotEmpty()) {
                selectServerSubtitle(event.index)
            } else {
                rememberInternalSubtitleSelection(event.index)
                selectSubtitleTrack(event.index)
            }
            _uiState.update {
                // A pick from the quick sheet stays in the quick sheet (#772).
                val fromQuickSheet = it.activeOverlay == PlayerOverlay.QUICK_TRACKS
                it.copy(
                    activeOverlay = if (fromQuickSheet) PlayerOverlay.QUICK_TRACKS else PlayerOverlay.SUBTITLES,
                    showControls = if (fromQuickSheet) it.showControls else true,
                    selectedAddonSubtitle = null
                )
            }
        }
        PlayerEvent.OnDisableSubtitles -> {
            autoSubtitleSelected = true
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            resetSubtitleAutoSyncState()
            cancelAutomaticSubtitleSync() // AutoSync hook
            rememberSubtitleDisabled()
            disableSubtitles()
            if (hasBurnedInServerSubtitle) clearServerSubtitle()
            _uiState.update {
                val fromQuickSheet = it.activeOverlay == PlayerOverlay.QUICK_TRACKS
                it.copy(
                    activeOverlay = if (fromQuickSheet) PlayerOverlay.QUICK_TRACKS else PlayerOverlay.SUBTITLES,
                    showControls = if (fromQuickSheet) it.showControls else true,
                    selectedAddonSubtitle = null,
                    selectedSubtitleTrackIndex = -1
                )
            }
        }
        PlayerEvent.OnToggleTimeRemaining -> {
            val show = !_uiState.value.showTimeRemaining
            _uiState.update { it.copy(showTimeRemaining = show) }
            showControlsTemporarily()
            scope.launch { playerSettingsDataStore.setShowTimeRemaining(show) }
        }
        PlayerEvent.OnStartFromBeginning -> {
            if (isLiveSeekBlocked()) return
            pendingPreviewSeekPosition = null
            pendingSeekPosition = null
            pendingResumeProgress = null
            // Starting over is watching it again: a completion mark from this session must not
            // stop the new position from being saved.
            // A new pass: a save still running for the last one no longer owns these flags.
            playbackItem.passGeneration++
            hasMarkedCurrentEpisodeCompleted = false
            currentEpisodeCompletionIsFinal = false
            val origin = currentPlaybackPositionMs()?.coerceAtLeast(0L) ?: 0L
            seekPlaybackTo(0L, SeekParameters.EXACT)
            updatePlaybackTimeline(currentPosition = 0L)
            updateSeekFeedback(originMs = origin, targetMs = 0L, committed = true)
            scheduleProgressSyncAfterSeek()
            _uiState.update { it.copy(resumedFromPosition = false, activeOverlay = it.activeOverlay.closing(PlayerOverlay.MORE)) }
            showControlsTemporarily()
        }
        is PlayerEvent.OnResumeChoice -> {
            chooseResumePosition(event.useThisDevice)
            if (event.useThisDevice == true) showControlsTemporarily()
        }
        is PlayerEvent.OnSetSubtitleMode -> {
            val mode = event.mode
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            resetSubtitleAutoSyncState()
            cancelAutomaticSubtitleSync() // AutoSync hook
            forgetRememberedSubtitleSelection()
            isUserExplicitSubtitleSelection = false
            subtitleDisabledByPersistedPreference = false
            subtitleAddonRestoredByPersistedPreference = false
            autoSubtitleSelected = false
            lastSubtitleMode = mode
            if (hasBurnedInServerSubtitle && mode == com.fetch.tv.data.local.SubtitleMode.OFF) clearServerSubtitle()
            _uiState.update {
                it.copy(
                    subtitleStyle = it.subtitleStyle.copy(mode = mode),
                    activeOverlay = PlayerOverlay.SUBTITLES,
                    showControls = true
                )
            }
            if (mode == com.fetch.tv.data.local.SubtitleMode.OFF) {
                // Full subtitles go now; auto-select then brings back a forced track if there is one.
                disableSubtitles()
                _uiState.update { it.copy(selectedSubtitleTrackIndex = -1, selectedAddonSubtitle = null) }
            }
            tryAutoSelectPreferredSubtitleFromAvailableTracks()
            scope.launch { playerSettingsDataStore.setSubtitleMode(mode) }
        }
        is PlayerEvent.OnSelectAddonSubtitle -> {
            autoSubtitleSelected = true
            rememberAddonSubtitleSelection(event.subtitle)
            selectAddonSubtitle(event.subtitle)
            if (hasBurnedInServerSubtitle) clearServerSubtitle()
            runSelectedAutomaticSubtitleSync(event.subtitle) // AutoSync hook
            _uiState.update {
                it.copy(
                    activeOverlay = PlayerOverlay.SUBTITLES,
                    showControls = true
                )
            }
        }
        is PlayerEvent.OnSetPlaybackSpeed -> {
            if (isUsingMpvEngine()) {
                setPlaybackSpeedInternal(event.speed)
            } else {
                _exoPlayer?.let { player ->
                    val sink = playbackSpeedAwareAudioSink
                    val restartAudioPath = sink != null && PlaybackSpeedAudioPathPolicy.needsRestart(
                        oldSpeed = player.playbackParameters.speed,
                        newSpeed = event.speed,
                        encodedOutputActive = sink.isEncodedOutputActive(),
                        canRestorePassthrough = sink.canRestorePassthroughAtNormalSpeed(player.audioFormat)
                    )
                    player.setPlaybackSpeed(event.speed)
                    if (restartAudioPath && player.playbackState != Player.STATE_IDLE) {
                        // Re-enable the renderers so the audio path is picked again for the new
                        // speed: decode to PCM away from 1x, passthrough again at 1x.
                        holdExoTracksAcrossStop = true
                        player.stop()
                        player.prepare()
                    }
                }
            }
            _uiState.update {
                it.copy(
                    activeOverlay = it.activeOverlay.closing(PlayerOverlay.SPEED, PlayerOverlay.SUBTITLE_TIMING, PlayerOverlay.SUBTITLE_DELAY),
                    playbackSpeed = event.speed,
                    choiceDialog = null,
                )
            }
            contentId?.takeIf { it.isNotBlank() }?.let { id ->
                scope.launch { trackPreferenceDataStore.savePlaybackSpeed(id, event.speed) }
            }
        }
        PlayerEvent.OnToggleControls -> {
            if (_uiState.value.showSubtitleTimingDialog) {
                dismissSubtitleTimingDialog()
            }
            if (_uiState.value.showSubtitleDelayOverlay) {
                hideSubtitleDelayOverlay()
            }
            val shouldShowControls = !_uiState.value.showControls
            _uiState.update {
                it.copy(
                    showControls = shouldShowControls,
                    showSeekOverlay = false,
                    activeOverlay = if (shouldShowControls) it.activeOverlay else it.activeOverlay.closing(PlayerOverlay.MORE)
                )
            }
            if (shouldShowControls) {
                scheduleHideControls()
            }
        }
        PlayerEvent.OnShowAudioOverlay -> {
            _uiState.update {
                it.copy(
                    activeOverlay = PlayerOverlay.AUDIO,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnShowQuickTracks -> {
            // Over the picture: the controls stay hidden behind the sheet (#772).
            _uiState.update { it.copy(activeOverlay = PlayerOverlay.QUICK_TRACKS) }
        }
        PlayerEvent.OnShowSubtitleOverlay -> {
            _uiState.update {
                it.copy(
                    activeOverlay = PlayerOverlay.SUBTITLES,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnShowSubtitleTimingDialog -> {
            showSubtitleTimingDialog()
        }
        PlayerEvent.OnDismissSubtitleTimingDialog -> {
            dismissSubtitleTimingDialog()
        }
        PlayerEvent.OnCaptureSubtitleAutoSyncTime -> {
            captureSubtitleAutoSyncTime()
        }
        is PlayerEvent.OnApplySubtitleAutoSyncCue -> {
            applySubtitleAutoSyncCue(event.cueStartTimeMs)
        }
        PlayerEvent.OnShowSubtitleDelayOverlay -> {
            showSubtitleDelayOverlay()
        }
        PlayerEvent.OnRetryAddonSubtitles -> {
            fetchAddonSubtitles()
        }
        PlayerEvent.OnHideSubtitleDelayOverlay -> {
            hideSubtitleDelayOverlay()
        }
        is PlayerEvent.OnAdjustSubtitleDelay -> {
            adjustSubtitleDelay(event.deltaMs, event.showOverlay)
        }
        is PlayerEvent.OnResetSubtitleDelay -> {
            resetSubtitleDelay(event.showOverlay)
        }
        PlayerEvent.OnShowSpeedDialog -> {
            val state = _uiState.value
            if (state.tunnelingEnabled) {
                _uiState.update {
                    it.copy(
                        showAspectRatioIndicator = true,
                        aspectRatioIndicatorText = context.getString(R.string.player_aspect_tunneling_unavailable)
                    )
                }
                hideAspectRatioIndicatorJob?.cancel()
                hideAspectRatioIndicatorJob = scope.launch {
                    delay(1500)
                    _uiState.update { it.copy(showAspectRatioIndicator = false) }
                }
                return
            }
            _uiState.update {
                it.copy(
                    activeOverlay = PlayerOverlay.SPEED,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnShowMoreDialog -> {
            _uiState.update {
                it.copy(
                    activeOverlay = PlayerOverlay.MORE,
                    choiceDialog = null,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnDismissMoreDialog -> {
            _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.MORE)) }
            scheduleHideControls()
        }
        PlayerEvent.OnShowEpisodesPanel -> {
            showEpisodesPanel()
        }
        PlayerEvent.OnDismissEpisodesPanel -> {
            dismissEpisodesPanel()
        }
        PlayerEvent.OnBackFromEpisodeStreams -> {
            _uiState.update {
                it.copy(
                    showEpisodeStreams = false,
                    isLoadingEpisodeStreams = false
                )
            }
        }
        is PlayerEvent.OnEpisodeSeasonSelected -> {
            selectEpisodesSeason(event.season)
        }
        is PlayerEvent.OnEpisodeSelected -> {
            loadStreamsForEpisode(event.video)
        }
        PlayerEvent.OnReloadEpisodeStreams -> {
            reloadEpisodeStreams()
        }
        is PlayerEvent.OnEpisodeAddonFilterSelected -> {
            filterEpisodeStreamsByAddon(event.addonName)
        }
        is PlayerEvent.OnEpisodeStreamSelected -> {
            currentStreamPickedByUser = true
            resetFailedSourceHosts()
            switchToEpisodeStream(event.stream)
        }
        PlayerEvent.OnShowSourcesPanel -> {
            showSourcesPanel()
        }
        PlayerEvent.OnDismissSourcesPanel -> {
            dismissSourcesPanel()
        }
        PlayerEvent.OnShowChannelsPanel -> {
            hideControlsJob?.cancel()
            _uiState.update { it.copy(activeOverlay = PlayerOverlay.CHANNELS, showControls = true) }
        }
        PlayerEvent.OnDismissChannelsPanel -> {
            _uiState.update { it.copy(activeOverlay = it.activeOverlay.closing(PlayerOverlay.CHANNELS)) }
            scheduleHideControls()
        }
        PlayerEvent.OnShowQueuePanel -> {
            showQueuePanel()
        }
        PlayerEvent.OnDismissQueuePanel -> {
            dismissQueuePanel()
        }
        is PlayerEvent.OnPlayQueueItem -> {
            playQueueItem(event.item)
        }
        is PlayerEvent.OnRemoveQueueItem -> {
            removeQueueItem(event.videoId)
        }
        is PlayerEvent.OnRestoreQueueItem -> {
            restoreQueueItem(event.item, event.index)
        }
        is PlayerEvent.OnMoveQueueItem -> {
            moveQueueItem(event.videoId, event.up)
        }
        PlayerEvent.OnQueuePlaybackHandled -> {
            _uiState.update { it.copy(pendingQueuePlayback = null) }
        }
        PlayerEvent.OnReloadSourceStreams -> {
            loadSourceStreams(forceRefresh = true)
        }
        is PlayerEvent.OnSourceAddonFilterSelected -> {
            filterSourceStreamsByAddon(event.addonName)
        }
        is PlayerEvent.OnSourceStreamSelected -> {
            if (streamAutoPlayModeSetting == com.fetch.tv.data.local.StreamAutoPlayMode.BEST_MATCH) {
                com.fetch.tv.core.streams.ranking.PreferNextTime.recordManualPick(
                    picked = event.stream,
                    streams = _uiState.value.sourceAllStreams,
                    rules = streamRankingRulesSetting,
                    device = com.fetch.tv.core.streams.ranking.DeviceDecodeCapabilities.current
                )
            }
            // A placeholder clip from a source picked by hand plays on, with a notice (#969).
            currentStreamPickedByUser = true
            resetFailedSourceHosts()
            // Start the new source where this one is now. Reloading the saved progress races the
            // save that the switch itself fires, and can land on the last 30 s save point.
            switchToSourceStream(
                event.stream,
                resumePositionMs = livePositionForSourceSwitch(),
                userPicked = true
            )
        }
        PlayerEvent.OnDismissTransientOverlay -> {
            _uiState.update {
                it.copy(
                    activeOverlay = it.activeOverlay.closing(PlayerOverlay.AUDIO, PlayerOverlay.SUBTITLES, PlayerOverlay.QUICK_TRACKS, PlayerOverlay.SUBTITLE_TIMING, PlayerOverlay.SPEED, PlayerOverlay.SUBTITLE_DELAY, PlayerOverlay.MORE),
                    choiceDialog = null,
                )
            }
            scheduleHideControls()
        }
        PlayerEvent.OnErrorTryNextSource -> {
            tryNextSourceFromError()
        }
        PlayerEvent.OnErrorShowAllSources -> {
            showSourcesPanelFromError()
        }
        PlayerEvent.OnRetry -> {
            // A stream that failed mid-playback picks up where it stopped, but only if that
            // recovery is for the item on screen now (TheShield2594/fetch#704).
            val retryRequestKey = currentSourceStreamsRequest()?.let { request ->
                buildSourceRequestKey(request.type, request.videoId, request.season, request.episode)
            }
            val resumeAt = midPlaybackRecovery
                ?.takeIf { retryRequestKey != null && it.requestKey == retryRequestKey }
                ?.positionMs?.takeIf { it > 0L }
                ?: _playbackTimeline.value.currentPosition.takeIf { hasRenderedFirstFrame && it > 0L }
            hasRenderedFirstFrame = false
            endDetectionArmed = false
            mpvEofSeenClear = false
            // An explicit Retry gets the stream's full automatic-retry budget back (#777).
            playbackItem.resetAttempt()
            hasRetriedCurrentStreamAfter416 = false
            resetErrorRetryState()
            clearPendingEngineSwitchTrackPreference()
            resetPostPlayOverlayState(clearEpisode = false)
            pendingSeekPosition = resumeAt ?: pendingSeekPosition
            _uiState.update { state ->
                state.copy(
                    activeOverlay = state.activeOverlay.closing(PlayerOverlay.SUBTITLE_TIMING, PlayerOverlay.SUBTITLE_DELAY),
                    error = null,
                    showErrorRecoveryActions = false,
                    showLoadingOverlay = state.loadingOverlayEnabled,
                )
            }
            releasePlayer()
            initializePlayer(currentStreamUrl, currentHeaders)
        }
        PlayerEvent.OnParentalGuideHide -> {
            _uiState.update { it.copy(showParentalGuide = false) }
        }
        PlayerEvent.OnHideDisplayModeInfo -> {
            _uiState.update { it.copy(showDisplayModeInfo = false) }
        }
        PlayerEvent.OnDismissPauseOverlay -> {
            cancelPauseOverlay()
        }
        PlayerEvent.OnSkipIntro -> {
            skipActiveInterval()
        }
        PlayerEvent.OnDismissSkipIntro -> {
            _uiState.update { it.copy(skipIntervalDismissed = true) }
        }
        PlayerEvent.OnReportSkipMarker -> {
            reportActiveSkipMarker()
        }
        PlayerEvent.OnMarkSkipSegment -> {
            markSkipSegmentBoundary()
        }
        is PlayerEvent.OnPreviousChapter -> {
            if (!seekToAdjacentChapter(next = false) && event.orRestart) onEvent(PlayerEvent.OnSeekTo(0L))
        }
        is PlayerEvent.OnNextChapter -> {
            if (!seekToAdjacentChapter(next = true) && event.orNextEpisode && _uiState.value.nextEpisode?.hasAired == true) {
                playNextEpisode(userInitiated = true)
            }
        }
        PlayerEvent.OnPlayNextEpisode -> {
            playNextEpisode(userInitiated = true)
        }
        PlayerEvent.OnDismissNextEpisodeCard -> {
            nextEpisodeAutoPlayJob?.cancel()
            nextEpisodeAutoPlayJob = null
            _uiState.update {
                it.copy(
                    postPlayMode = null,
                    postPlayDismissedForCurrentEpisode = true,
                )
            }
        }
        PlayerEvent.OnStillWatchingContinue -> onStillWatchingContinue()
        PlayerEvent.OnDismissStillWatchingPrompt -> onDismissStillWatchingPrompt()
        is PlayerEvent.OnSetSubtitleSize -> {
            scope.launch { playerSettingsDataStore.setSubtitleSize(event.size) }
        }
        is PlayerEvent.OnSetSubtitleHdrBrightness -> {
            scope.launch { playerSettingsDataStore.setSubtitleHdrBrightness(event.brightness) }
        }
        is PlayerEvent.OnSetSubtitleTextColor -> {
            val editingHdr = _uiState.value.isEditingHdrSubtitleStyle
            scope.launch {
                if (editingHdr) {
                    playerSettingsDataStore.setSubtitleHdrTextColor(event.color)
                } else {
                    playerSettingsDataStore.setSubtitleTextColor(event.color)
                }
            }
        }
        is PlayerEvent.OnSetSubtitleBold -> {
            scope.launch { playerSettingsDataStore.setSubtitleBold(event.bold) }
        }
        is PlayerEvent.OnSetSubtitleOutlineEnabled -> {
            scope.launch { playerSettingsDataStore.setSubtitleOutlineEnabled(event.enabled) }
        }
        is PlayerEvent.OnSetSubtitleOutlineColor -> {
            scope.launch { playerSettingsDataStore.setSubtitleOutlineColor(event.color) }
        }
        is PlayerEvent.OnSetSubtitleVerticalOffset -> {
            scope.launch { playerSettingsDataStore.setSubtitleVerticalOffset(event.offset) }
        }
        PlayerEvent.OnResetSubtitleDefaults -> {
            val editingHdr = _uiState.value.isEditingHdrSubtitleStyle
            scope.launch {
                val defaults = SubtitleStyleSettings()
                playerSettingsDataStore.setSubtitleSize(defaults.size)
                if (editingHdr) {
                    playerSettingsDataStore.setSubtitleHdrTextColor(defaults.hdrTextColor)
                    playerSettingsDataStore.setSubtitleHdrBrightness(defaults.hdrBrightness)
                } else {
                    playerSettingsDataStore.setSubtitleTextColor(defaults.textColor)
                }
                playerSettingsDataStore.setSubtitleBold(defaults.bold)
                playerSettingsDataStore.setSubtitleOutlineEnabled(defaults.outlineEnabled)
                playerSettingsDataStore.setSubtitleOutlineColor(defaults.outlineColor)
                playerSettingsDataStore.setSubtitleVerticalOffset(defaults.verticalOffset)
                playerSettingsDataStore.setSubtitleBackgroundColor(defaults.backgroundColor)
            }
        }
        PlayerEvent.OnToggleAspectRatio -> {
            // Sent only by OnShowAspectDialog for tunneled playback, which has just Fit and Fill.
            val state = _uiState.value
            if (state.tunnelingEnabled) {
                val fill = !state.tunneledSurfaceFill
                val label = PlayerDisplayModeUtils.resizeModeLabel(
                    PlayerDisplayModeUtils.exoSurfaceResizeMode(
                        tunnelingEnabled = true,
                        tunneledSurfaceFill = fill
                    ),
                    context
                )
                Log.d(
                    PlayerRuntimeController.TAG,
                    "Tunneled surface resize toggled: fill=$fill ($label)"
                )
                _uiState.update {
                    it.copy(
                        tunneledSurfaceFill = fill,
                        showAspectRatioIndicator = true,
                        aspectRatioIndicatorText = label
                    )
                }
                scope.launch {
                    deviceLocalPlayerPreferences.setTunneledSurfaceFill(fill)
                }
                hideAspectRatioIndicatorJob?.cancel()
                hideAspectRatioIndicatorJob = scope.launch {
                    delay(1500)
                    _uiState.update { it.copy(showAspectRatioIndicator = false) }
                }
            }
        }
        PlayerEvent.OnShowAspectDialog -> {
            // Tunneled playback only has Fit and Fill, so the button keeps toggling between them.
            if (_uiState.value.tunnelingEnabled) {
                onEvent(PlayerEvent.OnToggleAspectRatio)
            } else {
                hideControlsJob?.cancel()
                _uiState.update { it.copy(choiceDialog = PlayerChoiceDialog.ASPECT, showControls = true) }
            }
        }
        is PlayerEvent.OnSelectAspectMode -> {
            _uiState.update { if (it.choiceDialog == PlayerChoiceDialog.ASPECT) it.copy(choiceDialog = null) else it }
            if (event.mode != _uiState.value.aspectMode) applyAspectMode(event.mode)
            scheduleHideControls()
        }
        PlayerEvent.OnShowVideoQualityDialog -> {
            hideControlsJob?.cancel()
            _uiState.update { it.copy(choiceDialog = PlayerChoiceDialog.VIDEO_QUALITY, showControls = true) }
        }
        is PlayerEvent.OnSelectVideoQuality -> {
            _uiState.update { if (it.choiceDialog == PlayerChoiceDialog.VIDEO_QUALITY) it.copy(choiceDialog = null) else it }
            applyVideoQualityChoice(event.height)
            scheduleHideControls()
        }
        PlayerEvent.OnDismissChoiceDialog -> {
            _uiState.update { it.copy(choiceDialog = null) }
            scheduleHideControls()
        }
        PlayerEvent.OnSwitchInternalPlayerEngine -> {
            switchInternalPlayerEngineManually()
        }
        PlayerEvent.OnSwitchToMpvPlayer -> {
            switchToInternalPlayerEngine(InternalPlayerEngine.MPV_PLAYER)
        }
        PlayerEvent.OnSwitchToExoPlayer -> {
            switchToInternalPlayerEngine(InternalPlayerEngine.EXOPLAYER)
        }
        PlayerEvent.OnShowStreamInfo -> {
            val info = buildStreamInfoData()
            _uiState.update {
                it.copy(
                    // Stream info opens over whatever was open (the More row) and returns to it.
                    activeOverlay = PlayerOverlay.STREAM_INFO,
                    overlayBeneathStreamInfo = if (it.activeOverlay == PlayerOverlay.STREAM_INFO) {
                        it.overlayBeneathStreamInfo
                    } else {
                        it.activeOverlay
                    },
                    streamInfoData = info,
                    showControls = true
                )
            }
        }
        PlayerEvent.OnDismissStreamInfo -> {
            _uiState.update {
                if (it.activeOverlay == PlayerOverlay.STREAM_INFO) {
                    it.copy(activeOverlay = it.overlayBeneathStreamInfo, overlayBeneathStreamInfo = null)
                } else {
                    it
                }
            }
        }
        PlayerEvent.OnTogglePlayerStatsHud -> {
            val currentState = _uiState.value
            if (currentState.playerStatsHudButtonAvailable) {
                val newActive = !currentState.playerStatsHudEnabled
                scope.launch {
                    deviceLocalPlayerPreferences.setPlayerStatsHudActive(newActive)
                }
            }
        }
        PlayerEvent.OnShowSleepTimerDialog -> onShowSleepTimerDialog()
        is PlayerEvent.OnSelectSleepTimer -> onSelectSleepTimer(event.choice)
        PlayerEvent.OnSleepTimerKeepWatching -> onSleepTimerKeepWatching()
        PlayerEvent.OnSleepTimerExtend -> onSleepTimerExtend()
        PlayerEvent.OnSleepTimerStop -> onSleepTimerStop()
    }
}

internal fun PlayerRuntimeController.buildStreamInfoData(): StreamInfoData {
    val state = _uiState.value
    val selectedAudio = state.audioTracks.firstOrNull { it.isSelected }
    val selectedSubtitle = state.subtitleTracks.firstOrNull { it.isSelected }
    val addonSub = state.selectedAddonSubtitle

    val activeVideoFormat = _exoPlayer?.videoFormat
    val matchedFormat = _exoPlayer?.currentTracks?.groups
        ?.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.isSelected }
        ?.let { group ->
            (0 until group.length)
                .map { group.getTrackFormat(it) }
                .firstOrNull { it.id == activeVideoFormat?.id || (it.bitrate > 0 && it.bitrate == activeVideoFormat?.bitrate) }
        }

    // mpv has no ExoPlayer formats: its own properties fill the video section (#767).
    val mpvInfo = mpvVideoInfoOrNull()
    val videoWidth = matchedFormat?.width?.takeIf { it > 0 } ?: activeVideoFormat?.width?.takeIf { it > 0 }
        ?: mpvInfo?.width ?: currentVideoWidth
    val videoHeight = matchedFormat?.height?.takeIf { it > 0 } ?: activeVideoFormat?.height?.takeIf { it > 0 }
        ?: mpvInfo?.height ?: currentVideoHeight
    val videoBitrate = activeVideoFormat?.bitrate?.takeIf { it > 0 }
        ?: mpvInfo?.videoBitrateBps?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: currentVideoBitrate
    val videoCodec = activeVideoFormat?.let { format ->
        CustomDefaultTrackNameProvider.formatNameFromMime(format.sampleMimeType)
            ?: CustomDefaultTrackNameProvider.formatNameFromMime(format.codecs)
    } ?: mpvVideoCodecName(mpvInfo?.codec) ?: currentVideoCodec

    return StreamInfoData(
        addonName = currentAddonName,
        addonLogo = currentAddonLogo,
        streamName = state.currentStreamName,
        streamDescription = currentStreamDescription,
        filename = currentFilename,
        fileSize = currentVideoSize,
        videoCodec = videoCodec,
        videoWidth = videoWidth,
        videoHeight = videoHeight,
        videoFrameRate = state.detectedFrameRate.takeIf { it > 0f } ?: mpvInfo?.fps?.toFloat(),
        videoBitrate = videoBitrate,
        fileBitrate = PlayerBitrateEstimator.fileBitrateBps(
            currentVideoSize,
            playbackTimeline.value.duration
        ),
        audioCodec = selectedAudio?.codec,
        audioChannels = selectedAudio?.channelCount?.let {
            CustomDefaultTrackNameProvider.getChannelLayoutName(it)
        },
        audioSampleRate = selectedAudio?.sampleRate,
        audioLanguage = selectedAudio?.language,
        subtitleName = selectedSubtitle?.name ?: addonSub?.lang,
        subtitleCodec = selectedSubtitle?.codec,
        subtitleLanguage = selectedSubtitle?.language ?: addonSub?.lang,
        subtitleSource = when {
            addonSub != null -> context.getString(R.string.stream_info_subtitle_source_addon)
            selectedSubtitle != null -> context.getString(R.string.stream_info_subtitle_source_embedded)
            else -> null
        },
        playerEngine = when (currentInternalPlayerEngine) {
            com.fetch.tv.data.local.InternalPlayerEngine.EXOPLAYER -> context.getString(R.string.playback_engine_exoplayer)
            com.fetch.tv.data.local.InternalPlayerEngine.MPV_PLAYER -> context.getString(R.string.playback_engine_mvplayer)
            com.fetch.tv.data.local.InternalPlayerEngine.AUTO -> null
        },
        serverPlayback = serverPlaybackSummary()
    )
}
