@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.SeekParameters
import com.fetch.tv.data.local.InternalPlayerEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val MPV_RESUME_SEEK_TOLERANCE_MS = 1500L

internal fun PlayerRuntimeController.attachMpvView(view: FetchMpvSurfaceView?) {
    val previous = mpvView
    if (previous === view) return
    // The outgoing view owns a native core. Nothing else can reach it once mpvView moves on, so
    // releaseMpvPlayer() would no-op and the core would keep its cache, audio output and the
    // relay (and through it this controller) alive (#728). Release it here, and remember where
    // it was so a replacement view resumes there instead of at 0:00.
    val handoverPositionMs = previous?.let { detachAndReleaseMpvView(it) } ?: 0L
    // The surface detaches with null before a recreated view attaches, so the position is kept
    // as a pending seek for whichever view comes next. A seek already queued is left alone.
    if (handoverPositionMs > 0L && pendingSeekPosition == null) pendingSeekPosition = handoverPositionMs
    mpvView = view

    if (view == null) return
    if (!isUsingMpvEngine()) return
    if (currentStreamUrl.isBlank()) return
    if (!mpvMediaLoadPrepared) return
    if (mpvInitializationInProgress) return

    runCatching {
        performPendingMpvHardRestartIfNeeded(view)
        view.applyHi10pGnextSoftwareFallback(shouldUseMpvHi10pGnextSoftwareFallback())
        view.applyHardwareDecodeMode(mpvHardwareDecodeModeSetting)
        view.applyDemuxerCacheLimits(mpvDemuxerCacheLimits())
        registerMpvEventRelay(view)
        view.setMedia(currentStreamUrl, currentHeaders)
        view.setPlaybackSpeed(_uiState.value.playbackSpeed)
        view.applyAudioDynamics(_uiState.value.audioAmplificationDb, _uiState.value.nightModeEnabled)
        view.applyAudioLanguagePreferences(mpvPreferredAudioLanguages)
        view.applySubtitleLanguagePreferences(
            preferred = _uiState.value.subtitleStyle.preferredLanguage,
            secondary = _uiState.value.subtitleStyle.secondaryPreferredLanguage
        )
        view.applySubtitleStyle(_uiState.value.effectiveSubtitleStyle)
        view.setSubtitleDelayMs(_uiState.value.subtitleDelayMs)
        applyMpvAudioRoute(view, currentAudioOutputRoute?.isBluetooth == true)
        view.setAudioDelayMs(_uiState.value.audioDelayMs)
        view.applyAspectMode(_uiState.value.aspectMode)
        // initializePlayer sets userPausedManually for startPaused; honour it, or a retry while
        // paused or in the background starts audible playback (#706).
        view.setPaused(userPausedManually)
        applyPendingMpvSeekIfNeeded(view)
        hasRenderedFirstFrame = false
        endDetectionArmed = false
        mpvEofSeenClear = false
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = view.isPlayingNow(),
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null
            )
        }
        cancelPauseOverlay()
        startProgressUpdates()
        startWatchProgressSaving()
        startMpvPlatformIntegration()
        updateMpvAvailableTracks()
        // ON_STOP came while this start-up was pending (AFR preflight, waiting for the surface):
        // it skipped the unload then, so do it now that there is a file to unload.
        if (lifecycleStopped && !mpvStoppedForLifecycle) stopMpvForLifecycle(fromStartup = true)
        scheduleHideControls()
        // Started paused (#706): the scrobble starts when playback does, on resume.
        if (!userPausedManually) emitScrobbleStart()
    }.onFailure {
        val technical = it.message?.trim()?.takeIf { message -> message.isNotEmpty() }
        val explanation = context.getString(com.fetch.tv.R.string.player_error_mpv_surface_failed)
        val detailedError = if (technical == null || technical.equals(explanation, ignoreCase = true)) {
            explanation
        } else {
            "$explanation\n\n$technical"
        }
        if (
            maybeAutoSwitchInternalPlayerOnStartupError(
                detailedError = detailedError,
                allowEngineFailover = true
            )
        ) {
            return@onFailure
        }
        cancelNextEpisodeAutoPlayOnFatalError()
        _uiState.update { state ->
            state.copy(
                error = detailedError,
                showLoadingOverlay = false,
                playbackEnded = false,
                postPlayMode = null
            )
        }
    }
}

/** The user's buffer settings for mpv's demuxer cache, by the same rule as ExoPlayer's target. */
internal fun PlayerRuntimeController.applyMpvBufferSettings(settings: com.fetch.tv.data.local.PlayerSettings) {
    mpvUserBufferTargetMbSetting =
        if (settings.bufferEngineEnabled && !settings.bufferBudgetManaged) {
            settings.bufferSettings.targetBufferSizeMb.takeIf { it > 0 }
        } else {
            null
        }
    mpvAllowBufferAboveBudgetSetting = settings.allowLargeTargetBuffer
}

/** mpv's demuxer cache for a load starting now: the user's buffer target within this session's memory budget. */
internal fun PlayerRuntimeController.mpvDemuxerCacheLimits(): MpvDemuxerCachePolicy.Limits {
    val budgetMb = runCatching { com.fetch.tv.ui.screens.settings.MemoryBudget.playbackBudgetMb(context) }
        .getOrDefault(MpvDemuxerCachePolicy.MIN_TOTAL_MB)
    val limits = MpvDemuxerCachePolicy.limits(
        userTargetMb = mpvUserBufferTargetMbSetting,
        playbackBudgetMb = budgetMb,
        allowAboveBudget = mpvAllowBufferAboveBudgetSetting
    )
    // After a critical memory trim this title keeps no back cache (#935).
    return if (playbackMemoryTrimmed) limits.copy(backMb = 0) else limits
}

internal fun PlayerRuntimeController.initializeMpvPlayer(
    url: String,
    headers: Map<String, String>,
    allowEngineFailover: Boolean = true
) {
    mpvMediaLoadPrepared = true
    prefetchAutoSyncIndex(url, headers) // AutoSync hook
    _exoPlayer?.let { player ->
        player.release()
        lastExoPlayerReleaseElapsedMs = SystemClock.elapsedRealtime()
    }
    _exoPlayer = null
    trackSelector = null
    try {
        currentMediaSession?.release()
    } catch (_: Exception) {
    }
    currentMediaSession = null
    notifyAudioSessionUpdate(false)

    val view = mpvView
    if (view == null) {
        setLoadingStatus(
            phase = "mpv_waiting_surface",
            message = context.getString(com.fetch.tv.R.string.player_loading_building),
            showOverlay = true
        )
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = false,
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null
            )
        }
        return
    }

    runCatching {
        setLoadingStatus(
            phase = "mpv_starting",
            message = context.getString(com.fetch.tv.R.string.player_loading_starting),
            showOverlay = true
        )
        performPendingMpvHardRestartIfNeeded(view)
        view.applyHi10pGnextSoftwareFallback(shouldUseMpvHi10pGnextSoftwareFallback())
        view.applyHardwareDecodeMode(mpvHardwareDecodeModeSetting)
        view.applyDemuxerCacheLimits(mpvDemuxerCacheLimits())
        registerMpvEventRelay(view)
        val initialResumePosition = resolvePendingInitialResumePosition()
            .takeIf { it > 0L }
            ?: (pendingSeekPosition?.coerceAtLeast(0L) ?: 0L)
        playbackAnalyticsDiagnostics.setStartupStartPosition(initialResumePosition)
        view.setMedia(url, headers, initialResumePosition)
        playbackAnalyticsDiagnostics.recordRawEventLine(
            "PLAYER_INIT: engine=MPV host=${url.safeLogHost()} " +
                "playbackSpeed=${_uiState.value.playbackSpeed} resumePositionMs=$initialResumePosition"
        )
        if (initialResumePosition > 0L) {
            clearPendingInitialResumePosition()
            pendingSeekPosition = null
            updatePlaybackTimeline(currentPosition = initialResumePosition)
        }
        view.setPlaybackSpeed(_uiState.value.playbackSpeed)
        view.applyAudioDynamics(_uiState.value.audioAmplificationDb, _uiState.value.nightModeEnabled)
        view.applyAudioLanguagePreferences(mpvPreferredAudioLanguages)
        view.applySubtitleLanguagePreferences(
            preferred = _uiState.value.subtitleStyle.preferredLanguage,
            secondary = _uiState.value.subtitleStyle.secondaryPreferredLanguage
        )
        view.applySubtitleStyle(_uiState.value.effectiveSubtitleStyle)
        view.setSubtitleDelayMs(_uiState.value.subtitleDelayMs)
        applyMpvAudioRoute(view, currentAudioOutputRoute?.isBluetooth == true)
        view.setAudioDelayMs(_uiState.value.audioDelayMs)
        view.applyAspectMode(_uiState.value.aspectMode)
        // initializePlayer sets userPausedManually for startPaused; honour it, or a retry while
        // paused or in the background starts audible playback (#706).
        view.setPaused(userPausedManually)
        applyPendingMpvSeekIfNeeded(view)

        hasRenderedFirstFrame = false
        endDetectionArmed = false
        mpvEofSeenClear = false
        _uiState.update {
            it.copy(
                isBuffering = true,
                isPlaying = view.isPlayingNow(),
                showLoadingOverlay = it.loadingOverlayEnabled,
                error = null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                selectedAudioTrackIndex = -1,
                selectedSubtitleTrackIndex = -1
            )
        }
        cancelPauseOverlay()
        startProgressUpdates()
        startWatchProgressSaving()
        startMpvPlatformIntegration()
        updateMpvAvailableTracks()
        // ON_STOP came while this start-up was pending (AFR preflight, waiting for the surface):
        // it skipped the unload then, so do it now that there is a file to unload.
        if (lifecycleStopped && !mpvStoppedForLifecycle) stopMpvForLifecycle(fromStartup = true)
        scheduleHideControls()
        // Started paused (#706): the scrobble starts when playback does, on resume.
        if (!userPausedManually) emitScrobbleStart()
    }.onFailure { error ->
        Log.e(PlayerRuntimeController.TAG, "libmpv initialize failed: ${error.message}", error)
        val technical = error.message?.trim()?.takeIf { it.isNotEmpty() }
        val explanation = context.getString(com.fetch.tv.R.string.player_error_mpv_playback_failed)
        val detailedError = if (technical == null || technical.equals(explanation, ignoreCase = true)) {
            explanation
        } else {
            "$explanation\n\n$technical"
        }
        if (
            maybeAutoSwitchInternalPlayerOnStartupError(
                detailedError = detailedError,
                allowEngineFailover = allowEngineFailover
            )
        ) {
            return@onFailure
        }
        cancelNextEpisodeAutoPlayOnFatalError()
        _uiState.update {
            it.copy(
                error = detailedError,
                showLoadingOverlay = false,
                isBuffering = false,
                playbackEnded = false,
                postPlayMode = null
            )
        }
    }
}

/**
 * Unhooks the relay from [view], destroys its core and returns the position it was playing at,
 * or 0 when there is nothing to resume (live, released, nothing loaded). Must run while
 * [view] is still [PlayerRuntimeController.mpvView], so the relay comes off the right core.
 */
private fun PlayerRuntimeController.detachAndReleaseMpvView(view: FetchMpvSurfaceView): Long {
    val resumePositionMs = if (
        isReleasingPlayer ||
        !isUsingMpvEngine() ||
        currentStreamUrl.isBlank() ||
        isLiveForWatchProgress()
    ) {
        0L
    } else {
        runCatching {
            view.currentPositionMs().takeIf { it > 0L && view.isPositionFromRequestedMedia() }
        }.getOrNull() ?: _playbackTimeline.value.currentPosition
    }
    unregisterMpvEventRelay()
    runCatching { view.releasePlayer() }
        .onFailure { Log.w(PlayerRuntimeController.TAG, "mpv release of detached view failed: ${it.message}") }
    return resumePositionMs.coerceAtLeast(0L)
}

internal fun PlayerRuntimeController.releaseMpvPlayer() {
    unregisterMpvEventRelay()
    runCatching { mpvView?.releasePlayer() }
}

internal fun PlayerRuntimeController.pauseForLifecycle() {
    // Mark we're in background so onPlayerError can defer recovery to onResume.
    isInBackground = true

    // Release the MediaSession so the system doesn't route media commands
    // (play/pause, audio focus) to this player while the app is in the background.
    try {
        currentMediaSession?.release()
        currentMediaSession = null
    } catch (e: Exception) {
        e.printStackTrace()
    }

    resumePlaybackAfterTransientPause = !userPausedManually && hasActivePlayIntent()
    // Mark as user-paused so autoplay logic doesn't resume playback.
    userPausedManually = true
    shouldEnforceAutoplayOnFirstReady = false
    logScrobbleDiagnostic("lifecycle_pause", "userPaused=$userPausedManually")

    if (isUsingMpvEngine()) {
        mpvView?.setPaused(true)
        emitPauseScrobbleForCurrentProgress()
        stopWatchProgressSaving()
        // The app is going to the background and can be killed there: this counts as leaving.
        saveWatchProgress(WatchProgressSaveReason.LEAVING)
        stopProgressUpdates()
        // Not buffering either: a stale flag from a cache stall would read as loading, and the
        // server report skips loading snapshots, so the PAUSE would never be sent.
        _uiState.update { it.copy(isPlaying = false, isBuffering = false) }
        // The tick that reports to media servers stops in the background: report the pause now.
        reportServerPlayback()
        return
    }
    _exoPlayer?.let { player ->
        // Disable automatic audio focus handling so ExoPlayer can't
        // re-acquire focus and set playWhenReady=true behind our back.
        player.setAudioAttributes(player.audioAttributes, false)
        player.playWhenReady = false
        player.pause()
    }
}

/**
 * The app is no longer visible. A paused ExoPlayer still holds its video and audio codecs, and
 * some TVs (Sony BRAVIA) reclaim a held decoder from the background app in a way that leaves
 * video broken in the foreground app. stop() releases the codecs but keeps the media item and
 * position, so [startForLifecycle] can prepare it again, paused, where it was.
 */
internal fun PlayerRuntimeController.stopForLifecycle() {
    // Hidden, not just covered by an overlay: coming back waits for the user to press play. A live
    // channel that was playing goes on by itself instead, at the live edge: there is no place in it
    // to come back to (#1688). One the viewer paused stays paused where it was.
    resumePlaybackAfterTransientPause = resumePlaybackAfterTransientPause &&
        (isLiveForWatchProgress() || isLiveChannel())
    lifecycleStopped = true
    if (isUsingMpvEngine()) {
        stopMpvForLifecycle()
        return
    }
    val player = _exoPlayer ?: return
    if (player.playbackState == androidx.media3.common.Player.STATE_IDLE) return
    exoStoppedForLifecycle = true
    holdExoTracksAcrossStop = true
    player.playWhenReady = false
    player.stop()
}

internal fun PlayerRuntimeController.startForLifecycle() {
    lifecycleStopped = false
    if (mpvStoppedForLifecycle) {
        startMpvForLifecycle()
        return
    }
    if (!exoStoppedForLifecycle) return
    exoStoppedForLifecycle = false
    // resumeForLifecycle rebuilds the player for this case.
    if (pendingBackgroundCrashRecovery) return
    val player = _exoPlayer ?: return
    if (isUsingMpvEngine()) return
    if (player.playbackState == androidx.media3.common.Player.STATE_IDLE) {
        if (resumePlaybackAfterTransientPause) player.seekToDefaultPosition()
        player.prepare()
    }
}

/**
 * mpv's counterpart of the ExoPlayer stop above (#766): the paused file is unloaded, which frees
 * the decoder, the network connection and the demuxer cache, and [startMpvForLifecycle] loads it
 * again, paused, where it was. The core itself stays, so the surface callbacks stay valid.
 */
internal fun PlayerRuntimeController.stopMpvForLifecycle(fromStartup: Boolean = false) {
    val view = mpvView ?: return
    // A start-up still pending (AFR preflight) unloads itself once it loads; see initializeMpvPlayer.
    if (isReleasingPlayer || (mpvInitializationInProgress && !fromStartup) || currentStreamUrl.isBlank()) return
    val state = _uiState.value
    // An ended or failed playback has nothing to come back to; reloading it would replay the end.
    if (state.playbackEnded || state.error != null) return
    val position = if (isLiveForWatchProgress()) {
        0L
    } else {
        view.currentPositionMs().takeIf { it > 0L && view.isPositionFromRequestedMedia() }
            ?: _playbackTimeline.value.currentPosition
    }
    mpvStoppedForLifecycle = true
    mpvLifecycleResumePositionMs = position.coerceAtLeast(0L)
    // Nothing on screen is updated in the background, and an unloaded file must not read as idle.
    // A start-up that finished while stopped started the progress saving too.
    stopProgressUpdates()
    stopWatchProgressSaving()
    cancelStallWatchdog()
    unregisterMpvEventRelay()
    runCatching { view.stopForBackground() }
        .onFailure { Log.w(PlayerRuntimeController.TAG, "mpv background stop failed: ${it.message}") }
    mpvSessionPlayer?.refresh()
}

private fun PlayerRuntimeController.startMpvForLifecycle() {
    mpvStoppedForLifecycle = false
    val position = mpvLifecycleResumePositionMs
    mpvLifecycleResumePositionMs = 0L
    if (!isUsingMpvEngine() || isReleasingPlayer || currentStreamUrl.isBlank()) return
    if (position > 0L) pendingSeekPosition = position
    // Paused, as ExoPlayer comes back from its stop: pauseForLifecycle set userPausedManually.
    // A live channel that was playing starts playing instead (#1688).
    userPausedManually = !resumePlaybackAfterTransientPause
    shouldEnforceAutoplayOnFirstReady = false
    initializeMpvPlayer(currentStreamUrl, currentHeaders, allowEngineFailover = false)
}

/**
 * The player the MediaSession drives, for either engine: its play and pause (#705) and its seeks,
 * next, previous and stop (#768) take the remote's path.
 */
internal fun PlayerRuntimeController.mediaSessionPlayer(player: androidx.media3.common.Player): SafeMediaSessionPlayer =
    SafeMediaSessionPlayer(
        player = player,
        routes = MediaSessionRoutes(
            play = { onEvent(PlayerEvent.OnPlay) },
            pause = { onEvent(PlayerEvent.OnPause) },
            seekTo = { onEvent(PlayerEvent.OnSeekTo(it)) },
            seekStep = { forward -> onEvent(if (forward) PlayerEvent.OnSeekForward else PlayerEvent.OnSeekBackward) },
            seekBackIncrementMs = { seekStepsSetting.backMs },
            seekForwardIncrementMs = { seekStepsSetting.forwardMs },
            hasNext = { sessionHasNextEpisode() },
            next = { onEvent(PlayerEvent.OnPlayNextEpisode) },
            previous = { onEvent(PlayerEvent.OnSeekTo(0L)) },
            // A pause, as mpv's session has always taken it: leaving is the user's call.
            stop = { onEvent(PlayerEvent.OnPause) },
        ),
    ).also { sessionPlayer = it }

/**
 * The player's MediaSession over [player] (#768): commands routed as [mediaSessionPlayer] routes
 * them, and a search from a controller ("play … on Fetch") opens Fetch's search for it.
 */
internal fun PlayerRuntimeController.buildPlayerMediaSession(
    player: androidx.media3.common.Player
): androidx.media3.session.MediaSession =
    androidx.media3.session.MediaSession.Builder(context, mediaSessionPlayer(player))
        .setCallback(PlayFromSearchSessionCallback { query -> openSearchFromSession(context, query) })
        .build()

/** Session "next" goes to the next episode once it has aired, as the Next button does. */
internal fun PlayerRuntimeController.sessionHasNextEpisode(): Boolean =
    _uiState.value.nextEpisode?.hasAired == true

internal fun PlayerRuntimeController.resumeForLifecycle() {
    isInBackground = false
    val resumeTransientPause = resumePlaybackAfterTransientPause
    resumePlaybackAfterTransientPause = false

    // If the codec crashed while in background, the player was released to free
    // resources. Rebuild it now with the saved position so the user comes back
    // to a clean, paused player ready to play.
    if (pendingBackgroundCrashRecovery) {
        pendingBackgroundCrashRecovery = false
        val savedPosition = backgroundCrashSavedPositionMs
        backgroundCrashSavedPositionMs = 0L
        if (savedPosition > 0L && !resumeTransientPause) {
            pendingSeekPosition = savedPosition
        }
        if (currentStreamUrl.isNotEmpty()) {
            if (resumeTransientPause) userPausedManually = false
            initializePlayer(currentStreamUrl, currentHeaders, startPaused = !resumeTransientPause)
        }
        return
    }

    if (isUsingMpvEngine()) {
        // pauseForLifecycle stopped the tick; it would otherwise only restart on the next Play
        // press, leaving the timeline, tracks and server reporting frozen (TheShield2594/fetch#732).
        if (mpvView != null && !isReleasingPlayer) {
            // The MediaSession was released for the background; media keys work again (#766).
            if (currentStreamUrl.isNotBlank()) ensureMpvMediaSession()
            startProgressUpdates()
            if (resumeTransientPause && userPausedManually) {
                // Only an overlay covered the player (it was never hidden): carry on playing.
                onEvent(PlayerEvent.OnPlay)
            } else if (userPausedManually && !_uiState.value.isPlaying) {
                schedulePauseOverlay()
                showControlsTemporarily()
            }
        }
        return
    }

    val player = _exoPlayer
    if (player != null && !isUsingMpvEngine()) {
        // Restore automatic audio focus handling that was disabled in pauseForLifecycle().
        player.setAudioAttributes(player.audioAttributes, true)

        // A pause for the background left a still frame with no controls; show them, and the
        // pause overlay after its delay, as a pause from the remote does (#705).
        if (resumeTransientPause && userPausedManually) {
            // Only an overlay covered the player (it was never hidden): carry on playing.
            onEvent(PlayerEvent.OnPlay)
        } else if (userPausedManually && !_uiState.value.isPlaying) {
            schedulePauseOverlay()
            showControlsTemporarily()
        }

        // Re-create the MediaSession so media controls work in the foreground.
        if (currentMediaSession == null) {
            try {
                currentMediaSession = buildPlayerMediaSession(player)
                updateMediaSessionMetadata()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }
}

/** Makes the next progress tick re-read the mpv track list. Safe to call from any thread. */
internal fun PlayerRuntimeController.markMpvTracksStale() {
    mpvTrackRefreshGate.markStale()
}

/**
 * Progress-tick entry point. Reading the track list costs about a dozen synchronous mpv property
 * reads per track on the main thread, so the tick only re-reads it after mpv reports a
 * track-list change. The track decisions still run on every tick, on the tracks already known:
 * some of them wait on things that are not track-list changes, such as the first frame or
 * add-on subtitles arriving one add-on at a time.
 */
internal fun PlayerRuntimeController.updateMpvTracksOnTick() {
    updateMpvHdrVideoState()
    checkMpvHdrRouting()
    if (mpvTrackRefreshGate.isStale) {
        updateMpvAvailableTracks()
        return
    }
    if (!isUsingMpvEngine() || mpvTrackRefreshInProgress || mpvView == null) return
    val state = _uiState.value
    markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks = state.subtitleTracks.isNotEmpty())
    maybeRestorePendingAudioSelectionAfterSubtitleRefresh(state.audioTracks)
    applyPersistedTrackPreference(
        audioTracks = state.audioTracks,
        subtitleTracks = state.subtitleTracks
    )
    tryAutoSelectPreferredSubtitleFromAvailableTracks()
}

/**
 * mpv never reports HDR video. It renders through `vo=gpu` / `gpu-next` on an OpenGL ES context,
 * which tone-maps PQ and HLG to SDR, so the picture on screen is SDR whatever the source. Flagging
 * it HDR dimmed subtitles for a picture that was not HDR (TheShield2594/fetch#733). Cleared on
 * each tick in case an ExoPlayer session flagged it before an engine switch.
 */
private fun PlayerRuntimeController.updateMpvHdrVideoState() {
    if (!isUsingMpvEngine()) return
    if (_uiState.value.isHdrVideo) {
        _uiState.update { it.copy(isHdrVideo = false) }
    }
}

/** A file without embedded subtitles only counts as text-scanned once the first frame is up. */
private fun PlayerRuntimeController.markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks: Boolean) {
    if (hasInternalSubtitleTracks || hasRenderedFirstFrame) {
        hasScannedTextTracksOnce = true
    }
}

internal fun PlayerRuntimeController.updateMpvAvailableTracks() {
    if (!isUsingMpvEngine()) return
    if (mpvTrackRefreshInProgress) return
    val view = mpvView ?: return
    val streamUrlAtRefresh = currentStreamUrl
    mpvTrackRefreshGate.onRefreshStarted()
    mpvTrackRefreshInProgress = true
    mpvTrackRefreshJob = scope.launch {
        try {
            val snapshot = view.readTrackSnapshot()
            if (!isUsingMpvEngine() || mpvView !== view || currentStreamUrl != streamUrlAtRefresh) return@launch
            applyMpvTrackSnapshot(snapshot)
            applyMpvFrameRateFallback(view)
            tryAutoSelectPreferredSubtitleFromAvailableTracks()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.w(PlayerRuntimeController.TAG, "Failed to refresh MPV track snapshot: ${error.message}")
        } finally {
            mpvTrackRefreshInProgress = false
        }
    }
}

/**
 * The frame rate from mpv's container when the network probe found none (#767), as ExoPlayer
 * takes it from the selected track: Stream Info and the frame-rate badge show it. A probe's
 * result is never replaced.
 */
private fun PlayerRuntimeController.applyMpvFrameRateFallback(view: FetchMpvSurfaceView) {
    if (_uiState.value.detectedFrameRate > 0f) return
    val raw = view.containerFps()?.toFloat()?.takeIf { it > 0f } ?: return
    val snapped = com.fetch.tv.core.player.FrameRateUtils.snapToStandardRate(raw)
    _uiState.update { state ->
        if (state.detectedFrameRate > 0f) {
            state
        } else {
            state.copy(
                detectedFrameRateRaw = raw,
                detectedFrameRate = snapped,
                detectedFrameRateSource = FrameRateSource.TRACK
            )
        }
    }
}

private fun PlayerRuntimeController.applyMpvTrackSnapshot(snapshot: MpvTrackSnapshot) {
    val switchPending = pendingEngineSwitchTrackPreference
        ?.takeIf { it.streamUrl == currentStreamUrl && it.sourceEngine == InternalPlayerEngine.EXOPLAYER }

    val audioTracks = snapshot.audioTracks
        .mapIndexed { index, track ->
            // Labelled as ExoPlayer labels its tracks (#767, #774): the codec's name rather than
            // ffmpeg's id, the title or the language's name, the details on the card's second line.
            val codecName = mpvAudioCodecName(track.codec, track.codecProfile)
            TrackInfo(
                index = index,
                name = TrackLabels.trackTitle(track.title, track.language, track.name),
                language = track.language,
                trackId = track.id.toString(),
                codec = codecName,
                channelCount = track.channelCount,
                isSelected = track.isSelected,
                sampleRate = track.sampleRate,
                describesVideo = track.describesVideo,
                isCommentary = TrackLabels.isCommentary(listOf(track.title))
            )
        }

    val internalSubtitleTracks = snapshot.subtitleTracks
        .filterNot { it.isExternal }
        .mapIndexed { index, track ->
            TrackInfo(
                index = index,
                name = TrackLabels.trackTitle(track.title, track.language, track.name),
                language = track.language,
                trackId = track.id.toString(),
                codec = track.codec,
                isForced = track.isForced,
                isSelected = track.isSelected,
                isSdh = track.hearingImpaired || TrackLabels.isSdh(listOf(track.title)),
                isCommentary = TrackLabels.isCommentary(listOf(track.title))
            )
        }

    val selectedAudioIndex = audioTracks.indexOfFirst { it.isSelected }
    val selectedSubtitleIndex = internalSubtitleTracks.indexOfFirst { it.isSelected }
    val selectedExternalSubtitleTrack = snapshot.subtitleTracks.firstOrNull { it.isExternal && it.isSelected }
    val selectedExternalSubtitle = selectedExternalSubtitleTrack != null

    markMpvTextTracksScannedIfReady(hasInternalSubtitleTracks = internalSubtitleTracks.isNotEmpty())
    maybeRestorePendingAudioSelectionAfterSubtitleRefresh(audioTracks)

    _uiState.update { state ->
        val selectedAddonFromMpvTrack = selectedExternalSubtitleTrack?.let { track ->
            state.addonSubtitles.firstOrNull { subtitle ->
                buildAddonSubtitleTrackId(subtitle).equals(track.name, ignoreCase = true)
            }
        }

        val addonSelection = when {
            selectedAddonFromMpvTrack != null -> selectedAddonFromMpvTrack
            selectedExternalSubtitle -> null
            selectedSubtitleIndex >= 0 -> null
            else -> state.selectedAddonSubtitle
        }
        val normalizedSelectedSubtitleIndex = if (selectedExternalSubtitle) {
            -1
        } else {
            selectedSubtitleIndex
        }

        if (
            state.audioTracks == audioTracks &&
            state.subtitleTracks == internalSubtitleTracks &&
            state.selectedAudioTrackIndex == selectedAudioIndex &&
            state.selectedSubtitleTrackIndex == normalizedSelectedSubtitleIndex &&
            state.selectedAddonSubtitle == addonSelection
        ) {
            state
        } else {
            state.copy(
                audioTracks = audioTracks,
                subtitleTracks = internalSubtitleTracks,
                selectedAudioTrackIndex = selectedAudioIndex,
                selectedSubtitleTrackIndex = normalizedSelectedSubtitleIndex,
                selectedAddonSubtitle = addonSelection
            )
        }
    }
    applyPersistedTrackPreference(
        audioTracks = audioTracks,
        subtitleTracks = internalSubtitleTracks
    )
}

private fun PlayerRuntimeController.performPendingMpvHardRestartIfNeeded(view: FetchMpvSurfaceView): Boolean {
    if (!pendingMpvHardRestartOnNextAttach) return false
    pendingMpvHardRestartOnNextAttach = false
    runCatching {
        Log.d(PlayerRuntimeController.TAG, "Applying MPV hard restart for startup engine failover")
        view.releasePlayer()
    }.onFailure {
        Log.w(PlayerRuntimeController.TAG, "MPV hard restart release failed: ${it.message}")
    }
    return true
}

internal fun PlayerRuntimeController.applyPendingMpvSeekIfNeeded(
    view: FetchMpvSurfaceView,
    currentPositionMs: Long = view.currentPositionMs().coerceAtLeast(0L),
    durationMs: Long = view.durationMs().coerceAtLeast(0L)
) {
    if (!isUsingMpvEngine()) return

    // The player's own signal too: on the first tick the timeline hasn't caught up yet.
    if (pendingResumeProgress != null && (isLiveForWatchProgress() || view.isLiveStreamNow())) {
        // Live: stay at the live edge rather than resuming into the DVR window. While saved
        // progress is pending, pendingSeekPosition only holds the retry of that same seek.
        pendingResumeProgress = null
        pendingSeekPosition = null
        return
    }
    val state = _uiState.value
    val savedResume = pendingResumeProgress
    val queuedPosition = pendingSeekPosition ?: savedResume?.position
    if (queuedPosition == null) return
    if (queuedPosition <= 0L && savedResume == null) {
        pendingSeekPosition = null
        pendingResumeProgress = null
        return
    }

    // Until the requested file has loaded, position and duration can still be the previous
    // file's: an "already at target" read off them would drop the resume seek.
    if (!view.isPositionFromRequestedMedia()) return

    val target = when {
        savedResume != null && durationMs > 0L -> {
            savedResume.resolveResumePositionWithRewind(durationMs, System.currentTimeMillis()).coerceAtLeast(0L)
        }
        savedResume != null -> {
            val requiresDurationForPercentResume = savedResume.progressPercent != null &&
                savedResume.duration <= 0L
            if (requiresDurationForPercentResume) {
                return
            }
            savedResume.position.coerceAtLeast(0L)
        }
        else -> queuedPosition.coerceAtLeast(0L)
    }

    if (target <= 0L) {
        pendingSeekPosition = null
        pendingResumeProgress = null
        return
    }

    val isAlreadyAtTarget = currentPositionMs >= target ||
        abs(currentPositionMs - target) <= MPV_RESUME_SEEK_TOLERANCE_MS
    if (isAlreadyAtTarget) {
        if (pendingSeekPosition != null || savedResume != null) {
            pendingSeekPosition = null
            pendingResumeProgress = null
        }
        return
    }

    val canSeekNow = durationMs > 0L || currentPositionMs > 0L || hasRenderedFirstFrame
    if (!canSeekNow) return

    view.seekToMs(target)
    view.setSubtitleDelayMs(state.subtitleDelayMs)
    view.setAudioDelayMs(state.audioDelayMs)
    pendingSeekPosition = target
}

internal fun PlayerRuntimeController.isUsingMpvEngine(): Boolean {
    return currentInternalPlayerEngine == InternalPlayerEngine.MPV_PLAYER
}

internal fun PlayerRuntimeController.currentPlaybackPositionMs(): Long? {
    return if (isUsingMpvEngine()) {
        mpvView?.currentPositionMs()
    } else {
        _exoPlayer?.currentPosition
    }
}

internal fun PlayerRuntimeController.currentPlaybackDurationMs(): Long {
    return if (isUsingMpvEngine()) {
        mpvView?.durationMs() ?: 0L
    } else {
        _exoPlayer?.duration ?: 0L
    }
}

internal fun PlayerRuntimeController.isCurrentPlaybackSeekable(): Boolean {
    return if (isUsingMpvEngine()) {
        mpvView?.isSeekableNow() == true
    } else {
        val player = _exoPlayer ?: return false
        // A live window can be seekable while its duration is still unknown.
        player.isCurrentMediaItemSeekable &&
            (player.isCurrentMediaItemLive || player.duration > 0L)
    }
}

/** Seeking is blocked only for a live stream without a seekable window. */
internal fun PlayerRuntimeController.isLiveSeekBlocked(): Boolean =
    LivePlaybackUiPolicy.blocksSeeking(
        isLive = _playbackTimeline.value.isLive,
        playerSeekable = isCurrentPlaybackSeekable()
    )

internal fun PlayerRuntimeController.isPlaybackCurrentlyPlaying(): Boolean {
    return if (isUsingMpvEngine()) {
        mpvView?.isPlayingNow() == true
    } else {
        _exoPlayer?.isPlaying == true
    }
}

/**
 * Play intent survives transient states: ExoPlayer reports isPlaying=false while buffering,
 * but pausing on a route change then would strand playback stopped once buffering ends.
 */
internal fun PlayerRuntimeController.hasActivePlayIntent(): Boolean {
    return if (isUsingMpvEngine()) {
        mpvView?.isPlayingNow() == true
    } else {
        _exoPlayer?.playWhenReady == true
    }
}

internal fun PlayerRuntimeController.seekPlaybackTo(
    positionMs: Long,
    seekParameters: SeekParameters = SeekParameters.CLOSEST_SYNC
) {
    if (isUsingMpvEngine()) {
        mpvView?.let { view ->
            // The parameters ExoPlayer would get decide mpv's precision too (#767).
            view.seekToMs(positionMs, exact = mpvSeekIsExact(seekParameters))
            // Keep subtitle/audio delay sticky during FF/RW seeks.
            view.setSubtitleDelayMs(_uiState.value.subtitleDelayMs)
            view.setAudioDelayMs(_uiState.value.audioDelayMs)
        }
    } else {
        _exoPlayer?.let { player ->
            if (FetchExoPlayerPerformanceHelper.enabled) {
                val currentPos = player.currentPosition
                val isForwardSeek = positionMs >= currentPos
                val inBuffer = isForwardSeek && FetchExoPlayerPerformanceHelper.isSeekInBuffer(player, positionMs)
                if (inBuffer) {
                    suppressBufferingUiForSeek = true
                    scheduleSeekSuppressTimeout()
                } else {
                    // Out of buffer or backward seek: show spinner immediately
                    seekBufferingUiDeferred = false
                    suppressBufferingUiForSeek = false
                    seekBufferingUiJob?.cancel()
                    _uiState.update { it.copy(isBuffering = true) }
                }
                FetchExoPlayerPerformanceHelper.buildScrubbingParams()?.let { params ->
                    isScrubbingModeActive = true
                    player.setScrubbingModeParameters(params)
                }
            }
            player.setSeekParameters(seekParameters)
            player.seekTo(positionMs)
        }
    }
}

/**
 * Back to the live edge (#660). ExoPlayer's default position for a live window is the live
 * edge; mpv's is the end of what it has, which is the same place for a live stream.
 */
internal fun PlayerRuntimeController.seekToLiveEdge() {
    if (!_playbackTimeline.value.isLive) return
    if (isUsingMpvEngine()) {
        mpvView?.let { view ->
            val end = currentPlaybackDurationMs()
            if (end > 0L) view.seekToMs(end)
        }
    } else {
        _exoPlayer?.seekToDefaultPosition()
    }
}

internal fun PlayerRuntimeController.setPlaybackSpeedInternal(speed: Float) {
    if (isUsingMpvEngine()) {
        mpvView?.setPlaybackSpeed(speed)
    } else {
        _exoPlayer?.setPlaybackSpeed(speed)
    }
}

internal fun PlayerRuntimeController.setPlaybackPaused(paused: Boolean) {
    if (isUsingMpvEngine()) {
        mpvView?.setPaused(paused)
        _uiState.update { it.copy(isPlaying = !paused) }
    } else {
        _exoPlayer?.let { player ->
            if (paused) player.pause() else player.play()
        }
    }
}

internal fun PlayerRuntimeController.pauseForStillWatchingPrompt() {
    userPausedManually = true
    setPlaybackPaused(true)
    if (isUsingMpvEngine()) {
        // The progress tick keeps running while paused (TheShield2594/fetch#732).
        stopWatchProgressSaving()
        emitPauseScrobbleForCurrentProgress()
    }
}

internal fun PlayerRuntimeController.keepMpvPlayingIfNeeded(wasPlaying: Boolean) {
    if (!wasPlaying || !isUsingMpvEngine()) return
    scope.launch {
        // If track switch forces a pause, nudge playback back only when needed.
        repeat(6) {
            if (!isUsingMpvEngine()) return@launch
            val view = mpvView ?: return@launch
            val pausedByCache = view.isPausedForCacheNow()
            val coreIdle = view.isCoreIdleNow()
            if (view.isPlayingNow() && !pausedByCache && !coreIdle) {
                _uiState.update { state ->
                    if (state.isPlaying) state else state.copy(isPlaying = true, isBuffering = false)
                }
                return@launch
            }
            view.setPaused(false)
            _uiState.update { it.copy(isPlaying = true, isBuffering = false) }
            delay(120L)
        }
    }
}

/**
 * After an in-buffer seek, automatically clear the buffering-UI suppression
 * flag after a short timeout so normal buffering states resume if the seek
 * takes longer than expected.
 */
internal fun PlayerRuntimeController.scheduleSeekSuppressTimeout() {
    scope.launch {
        delay(FetchExoPlayerPerformanceHelper.SEEK_SUPPRESS_TIMEOUT_MS)
        suppressBufferingUiForSeek = false
    }
}

/** Whether a seek with [seekParameters] lands on its exact frame in mpv, or on a keyframe. */
internal fun mpvSeekIsExact(seekParameters: SeekParameters): Boolean =
    seekParameters.toleranceBeforeUs == 0L && seekParameters.toleranceAfterUs == 0L

/** mpv's seek flags: absolute, and exact or to the nearest keyframe. */
internal fun mpvSeekFlags(exact: Boolean): String = if (exact) "absolute+exact" else "absolute+keyframes"

/** A position as mpv's seek command reads it: seconds, with a dot whatever the locale. */
internal fun mpvSeekSeconds(positionMs: Long): String =
    String.format(java.util.Locale.ROOT, "%.3f", positionMs.coerceAtLeast(0L) / 1000.0)

/**
 * ffmpeg's audio codec id as ExoPlayer's track names spell the codec (#767): "eac3" is "E-AC-3",
 * and a DTS track whose profile says HD or MA is "DTS-HD". Unknown ids are shown upper-cased.
 */
internal fun mpvAudioCodecName(codec: String?, profile: String? = null): String? {
    val id = codec?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    val profileLower = profile?.lowercase(java.util.Locale.ROOT).orEmpty()
    return when {
        id == "dts" && ("ma" in profileLower.split(' ', '-') || "hd" in profileLower) -> "DTS-HD"
        id == "dts" && "express" in profileLower -> "DTS Express"
        id == "dts" -> "DTS"
        id == "truehd" || id == "mlp" -> "TrueHD"
        id == "ac3" -> "AC-3"
        id == "eac3" && "atmos" in profileLower -> "E-AC-3-JOC"
        id == "eac3" -> "E-AC-3"
        id == "ac4" -> "AC-4"
        id == "aac" || id == "aac_latm" -> "AAC"
        id == "mp3" || id == "mp3float" -> "MP3"
        id == "mp2" -> "MP2"
        id == "vorbis" -> "Vorbis"
        id == "opus" -> "Opus"
        id == "flac" -> "FLAC"
        id == "alac" -> "ALAC"
        id.startsWith("pcm_") -> "PCM"
        id.startsWith("amr_nb") -> "AMR-NB"
        id.startsWith("amr_wb") -> "AMR-WB"
        id == "wmav2" || id == "wmapro" || id == "wmav1" -> "WMA"
        else -> id.uppercase(java.util.Locale.ROOT)
    }
}

/** mpv's video info while mpv plays, else null. */
internal fun PlayerRuntimeController.mpvVideoInfoOrNull(): MpvVideoInfo? =
    if (isUsingMpvEngine()) runCatching { mpvView?.readVideoInfo() }.getOrNull() else null

/** ffmpeg's video codec id as ExoPlayer's Stream Info spells it ("hevc" is "HEVC"). */
internal fun mpvVideoCodecName(codec: String?): String? {
    val id = codec?.trim()?.lowercase(java.util.Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when (id) {
        "h264" -> "AVC"
        "hevc", "h265" -> "HEVC"
        "av1" -> "AV1"
        "vp8" -> "VP8"
        "vp9" -> "VP9"
        "mpeg2video" -> "MPEG-2"
        "mpeg4" -> "MPEG-4"
        "vc1", "wmv3" -> "VC-1"
        else -> codec.trim()
    }
}

/** What to do with a title mpv found to be HDR or Dolby Vision (#913). */
internal enum class MpvHdrAction {
    /** SDR, or nothing better to offer: mpv keeps playing. */
    KEEP,
    /** Move to ExoPlayer at the same position, which shows HDR and Dolby Vision as they are. */
    SWITCH_TO_EXOPLAYER,
    /** mpv was chosen: say once that it shows this title as SDR, and how to switch. */
    NOTIFY
}

/**
 * mpv tone-maps HDR10, HDR10+ and HLG to SDR, and draws Dolby Vision profile 5 (no HDR10 base
 * layer) in the wrong colours (#913). Auto picked mpv from the stream's text alone, so an
 * untagged HDR title moves to ExoPlayer once mpv has decoded it. mpv chosen in Settings or by
 * hand keeps playing with a notice, except profile 5, whose picture is wrong. When mpv is
 * playing because ExoPlayer already failed on this stream, nothing moves back.
 */
internal fun mpvHdrAction(
    chosenByAuto: Boolean,
    exoPlayerFailedHere: Boolean,
    transfer: String?,
    dolbyVisionProfile: Int?
): MpvHdrAction {
    val hdrTransfer = transfer?.trim()?.lowercase(java.util.Locale.ROOT) in setOf("pq", "hlg")
    val dolbyVision = dolbyVisionProfile != null && dolbyVisionProfile > 0
    if (!hdrTransfer && !dolbyVision) return MpvHdrAction.KEEP
    if (exoPlayerFailedHere) return MpvHdrAction.NOTIFY
    if (chosenByAuto || dolbyVisionProfile == 5) return MpvHdrAction.SWITCH_TO_EXOPLAYER
    return MpvHdrAction.NOTIFY
}

/** Checks a stream's dynamic range once mpv has decoded it, and acts on [mpvHdrAction]. */
private fun PlayerRuntimeController.checkMpvHdrRouting() {
    if (!isUsingMpvEngine() || !hasRenderedFirstFrame || isReleasingPlayer) return
    val stream = currentStreamUrl.takeIf { it.isNotBlank() } ?: return
    if (mpvHdrCheckedStream == stream) return
    val signal = mpvView?.readHdrSignal() ?: return
    mpvHdrCheckedStream = stream
    val action = mpvHdrAction(
        chosenByAuto = resolvedAutoPlayerEngine == InternalPlayerEngine.MPV_PLAYER &&
            runtimeInternalPlayerEngineOverride == null,
        exoPlayerFailedHere = runtimeInternalPlayerEngineOverride == InternalPlayerEngine.MPV_PLAYER &&
            !runtimeInternalPlayerEngineOverrideIsManual,
        transfer = signal.transfer,
        dolbyVisionProfile = signal.dolbyVisionProfile
    )
    Log.i(
        PlayerRuntimeController.TAG,
        "mpv HDR check: transfer=${signal.transfer} dv=${signal.dolbyVisionProfile} -> $action"
    )
    when (action) {
        MpvHdrAction.KEEP -> Unit
        MpvHdrAction.SWITCH_TO_EXOPLAYER -> switchToInternalPlayerEngine(InternalPlayerEngine.EXOPLAYER)
        MpvHdrAction.NOTIFY -> {
            hidePlayerEngineSwitchInfoJob?.cancel()
            _uiState.update {
                it.copy(
                    showPlayerEngineSwitchInfo = true,
                    playerEngineSwitchInfoIsNote = false,
                    playerEngineSwitchInfoText = context.getString(com.fetch.tv.R.string.player_mpv_hdr_as_sdr_notice)
                )
            }
            hidePlayerEngineSwitchInfoJob = scope.launch {
                delay(MPV_HDR_NOTICE_MS)
                _uiState.update { state -> state.copy(showPlayerEngineSwitchInfo = false) }
            }
        }
    }
}

/** Long enough to read the HDR notice and find the switch. */
private const val MPV_HDR_NOTICE_MS = 8_000L
