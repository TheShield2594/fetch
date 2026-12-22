@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import com.fetch.tv.domain.model.Subtitle
import com.fetch.tv.ui.screens.player.autosync.AutoSyncSyncedSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun PlayerRuntimeController.filterEpisodeStreamsByAddon(addonName: String?) {
    val tab = sourceTab(_uiState.value.episodeAllStreams, addonName)

    _uiState.update {
        it.copy(
            episodeSelectedAddonFilter = addonName,
            episodeFilteredStreams = tab.streams,
            episodeStreamExclusions = tab.exclusions
        )
    }
}

internal fun PlayerRuntimeController.showControlsTemporarily() {
    hideSeekOverlayJob?.cancel()
    _uiState.update { it.copy(showControls = true, showSeekOverlay = false) }
    scheduleHideControls()
}


/** Hides a preview seek's overlay, and drops the preview, if its commit never arrives (a lost key-up). */
private const val SEEK_PREVIEW_FALLBACK_HIDE_MS = 5_000L

internal fun PlayerRuntimeController.showSeekOverlayTemporarily() {
    hideSeekOverlayJob?.cancel()
    _uiState.update { it.copy(showSeekOverlay = true) }
    hideSeekOverlayJob = scope.launch {
        delay(seekFeedbackLingerMs)
        _uiState.update { it.copy(showSeekOverlay = false) }
    }
}

/**
 * The overlay while a preview seek is pending: it stays up until the seek commits (#407). If the
 * commit never comes, the preview is dropped with the overlay: left pending, the timeline would
 * stay on the target, the next scrub would start from it and post-play would stay blocked (#712).
 */
internal fun PlayerRuntimeController.showSeekOverlayUntilCommit() {
    hideSeekOverlayJob?.cancel()
    _uiState.update { it.copy(showSeekOverlay = true) }
    hideSeekOverlayJob = scope.launch {
        delay(SEEK_PREVIEW_FALLBACK_HIDE_MS)
        pendingPreviewSeekPosition = null
        _uiState.update { it.copy(showSeekOverlay = false) }
    }
}

/**
 * A preview seek made while the controls are showing (#954). The overlay path above drops a
 * preview whose commit never comes; this path had no such fallback, so a lost key-up left the
 * scrubber on the preview position. Each repeat of a held key restarts the wait.
 */
internal fun PlayerRuntimeController.dropPreviewSeekIfNeverCommitted() {
    previewSeekFallbackJob?.cancel()
    previewSeekFallbackJob = scope.launch {
        delay(SEEK_PREVIEW_FALLBACK_HIDE_MS)
        pendingPreviewSeekPosition = null
    }
}

/**
 * Records where a seek is heading. Successive seeks keep the first one's origin, so the delta
 * adds up across presses. A pending preview keeps the feedback up; a committed seek clears it
 * [PlayerRuntimeController.seekFeedbackLingerMs] later, unless another seek comes first.
 */
internal fun PlayerRuntimeController.updateSeekFeedback(
    originMs: Long,
    targetMs: Long,
    committed: Boolean,
    stepMs: Long? = null
) {
    seekFeedbackJob?.cancel()
    if (seekThumbnailsEnabledSetting) {
        seekThumbnails.request(currentStreamUrl, currentHeaders, targetMs, isLive = _playbackTimeline.value.isLive)
    }
    _seekPreview.update {
        val origin = it.seekFeedback?.originMs ?: originMs
        it.copy(seekFeedback = SeekFeedback(originMs = origin, targetMs = targetMs, stepMs = stepMs.takeIf { !committed }))
    }
    seekFeedbackJob = scope.launch {
        delay(if (committed) seekFeedbackLingerMs else SEEK_PREVIEW_FALLBACK_HIDE_MS)
        _seekPreview.update { it.copy(seekFeedback = null) }
    }
}

internal fun PlayerRuntimeController.selectAudioTrack(trackIndex: Int) {
    if (isUsingMpvEngine()) {
        val wasPlaying = isPlaybackCurrentlyPlaying()
        val track = _uiState.value.audioTracks.getOrNull(trackIndex)
        val trackId = track?.trackId?.toIntOrNull()
        val changed = trackId != null && mpvView?.selectAudioTrackById(trackId) == true
        if (changed) {
            keepMpvPlayingIfNeeded(wasPlaying)
        }
        return
    }

    _exoPlayer?.let { player ->
        val tracks = player.currentTracks
        var currentAudioIndex = 0

        tracks.groups.forEach { trackGroup ->
            if (trackGroup.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until trackGroup.length) {
                    if (currentAudioIndex == trackIndex) {
                        val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(override)
                            .build()
                        if (hasRenderedFirstFrame) {
                            val pos = player.currentPosition
                            if (pos > 0) player.seekTo((pos - 1).coerceAtLeast(0))
                        }
                        return
                    }
                    currentAudioIndex++
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.rememberAudioSelection(trackIndex: Int) {
    val selectedTrack = _uiState.value.audioTracks.getOrNull(trackIndex) ?: return
    val basePreference = currentTrackPreferenceForPersistence()
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    rememberedTrackPreference =
        basePreference
            .copy(
                audio = PlayerRuntimeController.RememberedTrackSelection(
                    language = selectedTrack.language,
                    name = selectedTrack.name,
                    trackId = selectedTrack.trackId
                )
            )
    persistTrackPreference()
}

internal fun PlayerRuntimeController.applyAddonSubtitleOverride(addonTrackId: String): Boolean {
    val player = _exoPlayer ?: return false
    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_TEXT) return@forEach
        for (i in 0 until trackGroup.length) {
            val format = trackGroup.getTrackFormat(i)
            if (format.id?.contains(addonTrackId) == true || format.id == addonTrackId) {
                val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setOverrideForType(override)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .build()
                Log.d(
                    PlayerRuntimeController.TAG,
                    "applyAddonSubtitleOverride: found id=${format.id} at group/track $i " +
                        "mime=${format.sampleMimeType} codecs=${format.codecs} label=${format.label} lang=${format.language}"
                )
                return true
            }
        }
    }
    Log.d(PlayerRuntimeController.TAG, "applyAddonSubtitleOverride: track not found yet for id=$addonTrackId")
    return false
}

internal fun PlayerRuntimeController.applyAddonSubtitleOverrideByLanguage(
    language: String
): Boolean {
    val player = _exoPlayer ?: return false
    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_TEXT) return@forEach
        for (i in 0 until trackGroup.length) {
            val format = trackGroup.getTrackFormat(i)
            if (format.id?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) != true) {
                continue
            }
            if (!PlayerSubtitleUtils.matchesLanguageCode(format.language, language)) {
                continue
            }
            val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
            player.trackSelectionParameters = player.trackSelectionParameters
                .buildUpon()
                .setOverrideForType(override)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
            Log.d(
                PlayerRuntimeController.TAG,
                "applyAddonSubtitleOverrideByLanguage: found id=${format.id} lang=${format.language} at group/track $i"
            )
            return true
        }
    }
    Log.d(
        PlayerRuntimeController.TAG,
        "applyAddonSubtitleOverrideByLanguage: track not found yet for language=$language"
    )
    return false
}

internal fun PlayerRuntimeController.selectSubtitleTrack(trackIndex: Int) {
    if (isUsingMpvEngine()) {
        Log.d(PlayerRuntimeController.TAG, "Selecting INTERNAL subtitle trackIndex=$trackIndex (mpv)")
        cancelMpvAddonSubtitleSelection()
        val shouldKeepPlaying = !userPausedManually && !_uiState.value.playbackEnded
        val track = _uiState.value.subtitleTracks.getOrNull(trackIndex)
        val trackId = track?.trackId?.toIntOrNull()
        val changed = trackId != null && mpvView?.selectSubtitleTrackById(trackId) == true
        if (changed) {
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            updateMpvAvailableTracks()
            keepMpvPlayingIfNeeded(shouldKeepPlaying)
        }
        return
    }

    _exoPlayer?.let { player ->
        Log.d(PlayerRuntimeController.TAG, "Selecting INTERNAL subtitle trackIndex=$trackIndex")
        stopSidecarAddonSubtitle(clearView = true)
        val tracks = player.currentTracks
        var currentSubIndex = 0

        tracks.groups.forEach { trackGroup ->
            if (trackGroup.type == C.TRACK_TYPE_TEXT) {
                for (i in 0 until trackGroup.length) {
                    val format = trackGroup.getTrackFormat(i)
                    if (format.id?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) == true) continue
                    if (currentSubIndex == trackIndex) {
                        val override = TrackSelectionOverride(trackGroup.mediaTrackGroup, i)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setOverrideForType(override)
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .build()
                        _uiState.update {
                            it.copy(
                                selectedSubtitleTrackIndex = trackIndex,
                                selectedAddonSubtitle = null
                            )
                        }
                        return
                    }
                    currentSubIndex++
                }
            }
        }
    }
}

internal fun PlayerRuntimeController.rememberInternalSubtitleSelection(trackIndex: Int) {
    val selectedTrack = _uiState.value.subtitleTracks.getOrNull(trackIndex) ?: return
    val rememberedSelection = PlayerRuntimeController.RememberedSubtitleSelection.Internal(
        track = buildRememberedInternalSubtitleSelectionForEngineSwitch(
            state = _uiState.value,
            language = selectedTrack.language,
            name = selectedTrack.name,
            trackId = selectedTrack.trackId,
            isForced = selectedTrack.isForced,
            selectedUiTrackOverride = selectedTrack
        )
    )
    val basePreference = currentTrackPreferenceForPersistence()
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = rememberedSelection)
    persistTrackPreference(saveDelay = false)
    restoreSubtitleDelayForSelectedSubtitle()
}

internal fun PlayerRuntimeController.disableSubtitles() {
    resetSubtitleAutoSyncState()
    if (isUsingMpvEngine()) {
        cancelMpvAddonSubtitleSelection()
        if (mpvView?.disableSubtitles() == true) {
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = null,
                    selectedSubtitleTrackIndex = -1
                )
            }
            updateMpvAvailableTracks()
        }
        return
    }
    stopSidecarAddonSubtitle(clearView = true)
    _exoPlayer?.let { player ->
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
    }
    _uiState.update {
        it.copy(
            selectedAddonSubtitle = null,
            selectedSubtitleTrackIndex = -1
        )
    }
}

internal fun PlayerRuntimeController.refreshActiveSubtitleTrackAfterTimingChange() {
    // MPV applies delay via setSubtitleDelayMs; live Exo delay is applied by
    // SubtitleOffsetRenderer. This path only exists to flush any cue already on
    // screen under the previous offset. It must re-apply the active override
    // after re-enabling TEXT - otherwise the track stays selected in UI but
    // ExoPlayer has no TEXT override and subtitles disappear (issue #2710).
    if (isUsingMpvEngine()) return
    val player = _exoPlayer ?: return
    val state = _uiState.value
    if (state.selectedAddonSubtitle == null && state.selectedSubtitleTrackIndex < 0) return

    // Sidecar path applies delay via position offset in the render loop — force a fresh paint.
    if (isSidecarAddonSubtitleActive()) {
        lastSidecarCueSignature = null
        renderSidecarCuesAtCurrentPosition()
        return
    }

    // Force a renderer reset so stale cues from the old delay do not linger on screen.
    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        .build()

    subtitleTimingRefreshJob?.cancel()
    subtitleTimingRefreshJob = scope.launch {
        delay(90)
        if (_exoPlayer !== player) return@launch
        val latestState = _uiState.value
        val latestAddon = latestState.selectedAddonSubtitle
        val latestInternalIndex = latestState.selectedSubtitleTrackIndex
        if (latestAddon == null && latestInternalIndex < 0) {
            return@launch
        }

        // Re-enable TEXT, then restore the same selection override that was active
        // before the bounce. setTrackTypeDisabled(false) alone is not enough when
        // the previous selection was applied via TrackSelectionOverride.
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()

        if (latestAddon != null) {
            val trackId = buildAddonSubtitleTrackId(latestAddon)
            val restored = applyAddonSubtitleOverride(trackId) ||
                applyAddonSubtitleOverrideByLanguage(
                    PlayerSubtitleUtils.normalizeLanguageCode(latestAddon.lang)
                )
            if (!restored) {
                Log.w(
                    PlayerRuntimeController.TAG,
                    "refreshActiveSubtitleTrackAfterTimingChange: failed to restore addon " +
                        "subtitle id=${latestAddon.id} lang=${latestAddon.lang}"
                )
            }
        } else {
            selectSubtitleTrack(latestInternalIndex)
        }
    }
}

internal fun PlayerRuntimeController.rememberSubtitleDisabled() {
    val basePreference = currentTrackPreferenceForPersistence()
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = PlayerRuntimeController.RememberedSubtitleSelection.Disabled
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = PlayerRuntimeController.RememberedSubtitleSelection.Disabled)
    persistTrackPreference()
}

internal fun PlayerRuntimeController.buildAddonSubtitleTrackId(subtitle: Subtitle): String {
    val urlHashSuffix = subtitle.url.hashCode().toUInt().toString(16)
    return "${PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX}${subtitle.id}:$urlHashSuffix"
}

internal fun PlayerRuntimeController.isMpvAddonSubtitleTrackActive(
    subtitle: Subtitle
): Boolean {
    if (!isUsingMpvEngine()) return false

    val targetTrackId = buildAddonSubtitleTrackId(subtitle)
    return mpvView?.readTrackSnapshot()?.subtitleTracks?.any { track ->
        if (!track.isExternal || !track.isSelected) return@any false
        val normalizedTrackName = track.name.trim()
        normalizedTrackName.equals(targetTrackId, ignoreCase = true) ||
            normalizedTrackName.contains(targetTrackId, ignoreCase = true) ||
            targetTrackId.contains(normalizedTrackName, ignoreCase = true)
    } == true
}

internal fun PlayerRuntimeController.addonSubtitleKey(subtitle: Subtitle): String {
    return "${subtitle.id}|${subtitle.url}"
}

/** Routes for [SubtitleRoutingDataSourceFactory], keyed by configuration URI. When subtitles share a URI, the first route is used. */
internal fun PlayerRuntimeController.subtitleRoutes(subtitles: List<Subtitle>): Map<String, SubtitleRoute> =
    buildMap {
        subtitles.forEach { subtitle ->
            val key = toSubtitleConfiguration(subtitle).uri.toString()
            if (key !in this) put(key, SubtitleRoute(subtitle.url, subtitle.headers))
        }
    }

internal fun PlayerRuntimeController.toSubtitleConfiguration(subtitle: Subtitle): MediaItem.SubtitleConfiguration {
    val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
    val subtitleMimeType = addonSubtitleMimeType(subtitle.url)
    val addonTrackId = buildAddonSubtitleTrackId(subtitle)

    val baseUri = subtitle.url.toUri()
    val subtitleUri = baseUri.buildUpon()
        .appendQueryParameter("fetch_type", "subtitle")
        .build()

    return MediaItem.SubtitleConfiguration.Builder(subtitleUri)
        .setId(addonTrackId)
        .setLanguage(normalizedLang)
        .setMimeType(subtitleMimeType)
        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        .build()
}

internal fun PlayerRuntimeController.selectAddonSubtitle(subtitle: Subtitle) {
    if (isUsingMpvEngine()) {
        // A newer pick replaces the one still downloading, so the slower download can never win
        // over what the panel shows as selected, even when the newer pick is the track already
        // active and returns just below.
        cancelMpvAddonSubtitleSelection()
        val currentlySelected = _uiState.value.selectedAddonSubtitle
        if (
            currentlySelected?.id == subtitle.id &&
            currentlySelected.url == subtitle.url &&
            isMpvAddonSubtitleTrackActive(subtitle)
        ) {
            return
        }
        Log.d(PlayerRuntimeController.TAG, "Selecting ADDON subtitle lang=${subtitle.lang} id=${subtitle.id} (mpv)")
        val wasPlaying = isPlaybackCurrentlyPlaying()
        val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
        val trackTitle = buildAddonSubtitleTrackId(subtitle)
        AutoSyncSyncedSubtitle.clear() // AutoSync hook
        val pickToken = mpvAddonSubtitlePickToken
        _uiState.update { it.copy(loadingAddonSubtitleUrl = subtitle.url) }
        mpvAddonSubtitleSelectionJob = scope.launch {
            try {
                val localPath = try {
                    val decodedBody = downloadSubtitleBody(subtitle.url, subtitle.lang, subtitle.headers)
                    val sanitized = SubtitleMojibakeSanitizer.sanitize(decodedBody).toString()
                    withContext(Dispatchers.IO) {
                        writeMpvAddonSubtitleCacheFile(subtitle, sanitized).absolutePath
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(PlayerRuntimeController.TAG, "Failed to cache normalized subtitle for MPV, falling back to URL", e)
                    subtitle.url
                }
                ensureActive()

                val added = mpvView?.addAndSelectExternalSubtitle(
                    url = localPath,
                    title = trackTitle,
                    language = normalizedLang
                ) == true
                if (!added) {
                    // Not silent (#716): tell the user, and let auto-selection try the next one.
                    onAddonSubtitleAttachFailed(subtitle)
                    return@launch
                }

                pendingAddonSubtitleLanguage = null
                pendingAddonSubtitleTrackId = null
                pendingAudioSelectionAfterSubtitleRefresh = null
                _uiState.update {
                    it.copy(
                        selectedAddonSubtitle = subtitle,
                        selectedSubtitleTrackIndex = -1
                    )
                }
                updateMpvAvailableTracks()
                keepMpvPlayingIfNeeded(wasPlaying)
            } finally {
                // Only while this pick still owns the spinner: a newer pick, even of the same
                // subtitle, has moved the token on and shows its own.
                if (mpvAddonSubtitlePickToken == pickToken) {
                    _uiState.update { it.copy(loadingAddonSubtitleUrl = null) }
                }
            }
        }
        return
    }

    _exoPlayer?.let { player ->
        val currentlySelected = _uiState.value.selectedAddonSubtitle
        if (currentlySelected?.id == subtitle.id && currentlySelected.url == subtitle.url) {
            // Re-assert sidecar paint if the same track is already selected via hot path.
            if (isSidecarAddonSubtitleActive()) {
                lastSidecarCueSignature = null
                renderSidecarCuesAtCurrentPosition()
            }
            return@let
        }
        resetSubtitleAutoSyncState()
        val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
        val inferredMime = addonSubtitleMimeType(subtitle.url)
        Log.d(
            PlayerRuntimeController.TAG,
            "Selecting ADDON subtitle addon=${subtitle.addonName} lang=${subtitle.lang} normalizedLang=$normalizedLang " +
                "id=${subtitle.id} inferredMime=$inferredMime " +
                "url=${subtitle.url}"
        )

        // Prefer sidecar hot-attach so progressive/VOD buffer is not wiped (fast-startup path)
        // and subtitles pass through SubtitleCharsetDetector, SubtitleMojibakeSanitizer, and RTL formatting.
        // ASS/SSA with libass intentionally fall through to media reload (full Ass pipeline).
        if (canAttachAddonSubtitleViaSidecar(subtitle)) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Selecting ADDON subtitle via sidecar (buffer preserved) addon=${subtitle.addonName} " +
                    "id=${subtitle.id} mime=$inferredMime"
            )
            disableSubtitles()
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null
            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            startSidecarAddonSubtitle(subtitle)
            return@let
        }

        val addonTrackId = buildAddonSubtitleTrackId(subtitle)
        val preAttachedByStartup = attachedAddonSubtitleKeys.contains(addonSubtitleKey(subtitle))
        val appliedWithoutReload = applyAddonSubtitleOverride(addonTrackId) ||
            (preAttachedByStartup && applyAddonSubtitleOverrideByLanguage(normalizedLang))

        if (appliedWithoutReload) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Switching ADDON subtitle without media reload addon=${subtitle.addonName} id=${subtitle.id} " +
                    "trackId=$addonTrackId"
            )
            stopSidecarAddonSubtitle(clearView = true)
            pendingAddonSubtitleLanguage = null
            pendingAddonSubtitleTrackId = null
            pendingAudioSelectionAfterSubtitleRefresh = null

            _uiState.update {
                it.copy(
                    selectedAddonSubtitle = subtitle,
                    selectedSubtitleTrackIndex = -1
                )
            }
            return@let
        }

        if (inferredMime == androidx.media3.common.MimeTypes.TEXT_SSA &&
            (requestedUseLibassByUser || activePlayerUsesLibass)
        ) {
            Log.d(
                PlayerRuntimeController.TAG,
                "Selecting ASS/SSA addon via media reload (libass path preserved) " +
                    "addon=${subtitle.addonName} id=${subtitle.id} " +
                    "requestedLibass=$requestedUseLibassByUser activeLibass=$activePlayerUsesLibass"
            )
        }

        attachAddonSubtitleViaMediaReload(subtitle)
    }
}

/**
 * Legacy path: re-prepare media with sidecar [MediaItem.SubtitleConfiguration] tracks.
 * Wipes ExoPlayer's in-memory buffer — used only when the hot sidecar path cannot handle the format.
 */
internal fun PlayerRuntimeController.attachAddonSubtitleViaMediaReload(subtitle: Subtitle) {
    val player = _exoPlayer ?: return
    stopSidecarAddonSubtitle(clearView = true)
    val normalizedLang = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang)
    val addonTrackId = buildAddonSubtitleTrackId(subtitle)
    pendingAddonSubtitleLanguage = normalizedLang
    pendingAddonSubtitleTrackId = addonTrackId
    pendingAudioSelectionAfterSubtitleRefresh =
        captureCurrentAudioSelectionForSubtitleRefresh(player)
    val subtitleConfigurations = (_uiState.value.addonSubtitles + subtitle)
        .distinctBy { "${it.id}|${it.url}" }
        .map(::toSubtitleConfiguration)
    Log.d(
        PlayerRuntimeController.TAG,
        "Selecting ADDON subtitle with media refresh addon=${subtitle.addonName} id=${subtitle.id} " +
            "attachedConfigs=${subtitleConfigurations.size}"
    )
    attachedAddonSubtitleKeys = (_uiState.value.addonSubtitles + subtitle)
        .distinctBy { addonSubtitleKey(it) }
        .map(::addonSubtitleKey)
        .toSet()

    val currentPosition = player.currentPosition
    val playWhenReady = player.playWhenReady

    player.setMediaSource(
        mediaSourceFactory.createMediaSource(
            context = context,
            url = currentStreamUrl,
            headers = currentHeaders,
            subtitleConfigurations = subtitleConfigurations,
            subtitleRoutes = subtitleRoutes(_uiState.value.addonSubtitles + subtitle),
            filename = currentFilename,
            responseHeaders = currentStreamResponseHeaders,
            mimeTypeOverride = currentStreamMimeType,
            audioDelayUsProvider = audioDelayUs::get,
            cacheKey = currentStreamCacheKey
        ),
        currentPosition
    )
    player.prepare()
    player.playWhenReady = playWhenReady

    player.trackSelectionParameters = player.trackSelectionParameters
        .buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setPreferredTextLanguage(normalizedLang)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
        .build()

    _uiState.update {
        it.copy(
            selectedAddonSubtitle = subtitle,
            selectedSubtitleTrackIndex = -1
        )
    }
}


internal fun PlayerRuntimeController.rememberAddonSubtitleSelection(subtitle: Subtitle) {
    val rememberedSelection = PlayerRuntimeController.RememberedSubtitleSelection.Addon(
        id = subtitle.id,
        url = subtitle.url,
        language = PlayerSubtitleUtils.normalizeLanguageCode(subtitle.lang),
        addonName = subtitle.addonName
    )
    val basePreference = currentTrackPreferenceForPersistence()
    // Kept so a pick that then fails to load is not left saved as the preference (#951).
    subtitleBeforeAddonPick = subtitle.url to basePreference.subtitle
    isUserExplicitSubtitleSelection = true
    clearPendingEngineSwitchTrackPreference()
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    explicitSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    effectiveSubtitleSelectionForEngineSwitch =
        PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
            streamUrl = currentStreamUrl,
            selection = rememberedSelection
        )
    rememberedTrackPreference =
        basePreference
            .copy(subtitle = rememberedSelection)
    persistTrackPreference(saveDelay = false)
    restoreSubtitleDelayForSelectedSubtitle()
}

/**
 * The user picked [failedUrl] and it could not be loaded (#951): put back the subtitle preference
 * that was saved before the pick, so the next visit does not try the broken file first.
 */
internal fun PlayerRuntimeController.forgetFailedAddonSubtitlePick(failedUrl: String) {
    val (pickedUrl, previous) = subtitleBeforeAddonPick ?: return
    if (pickedUrl != failedUrl) return
    subtitleBeforeAddonPick = null
    val remembered = rememberedTrackPreference ?: return
    val rememberedSubtitle = remembered.subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon
    if (rememberedSubtitle?.url != failedUrl) return
    rememberedTrackPreference = remembered.copy(subtitle = previous)
    if (explicitSubtitleSelectionForEngineSwitch?.selection == rememberedSubtitle) {
        explicitSubtitleSelectionForEngineSwitch = null
    }
    if (effectiveSubtitleSelectionForEngineSwitch?.selection == rememberedSubtitle) {
        effectiveSubtitleSelectionForEngineSwitch = null
    }
    persistTrackPreference(saveDelay = false)
    restoreSubtitleDelayForSelectedSubtitle()
}

private fun PlayerRuntimeController.currentTrackPreferenceForPersistence(): PlayerRuntimeController.TrackPreference =
    trackPreferenceForPersistence(
        remembered = rememberedTrackPreference,
        loaded = loadedTrackPreference,
        pending = persistedTrackPreference
    )

/**
 * The track preference to save. A field picked this session wins; otherwise the saved value as
 * loaded. [pending] is only a last resort: restore drains it field by field as tracks are applied,
 * so building from it alone saved an all-null preference and erased the title's choice (#691).
 */
internal fun trackPreferenceForPersistence(
    remembered: PlayerRuntimeController.TrackPreference?,
    loaded: PlayerRuntimeController.TrackPreference?,
    pending: PlayerRuntimeController.TrackPreference?
): PlayerRuntimeController.TrackPreference = PlayerRuntimeController.TrackPreference(
    audio = remembered?.audio ?: loaded?.audio ?: pending?.audio,
    subtitle = remembered?.subtitle ?: loaded?.subtitle ?: pending?.subtitle
)

/**
 * Where the subtitle delay is stored: the video plus the release playing it, so an offset tuned
 * against one encode is not re-applied to another release of the same episode. Without a video id
 * (no contentId either) the release alone keys it.
 */
internal fun PlayerRuntimeController.subtitleDelayStorageKey(): String? {
    val vid = currentVideoId?.takeIf { it.isNotBlank() } ?: contentId?.takeIf { it.isNotBlank() }
    val release = currentFilename?.takeIf { it.isNotBlank() }
        ?: currentStreamCacheKey?.takeIf { it.isNotBlank() }
    return subtitleDelayStorageKey(vid, release)
}

internal fun subtitleDelayStorageKey(videoId: String?, release: String?): String? = when {
    videoId != null && release != null -> "$videoId|$release"
    videoId != null -> videoId
    release != null -> "release|$release"
    else -> null
}

/**
 * Where the delay for one subtitle of a stream is stored (#928): [streamKey] plus the subtitle's
 * identity. An offset tuned for an add-on subtitle then stays with that file and is not applied
 * to an embedded track, or another add-on subtitle, picked in the same session. Null when the
 * stream has no key, or no subtitle choice is known; the stream's own key is used then.
 */
internal fun subtitleDelayTrackKey(
    streamKey: String?,
    selection: PlayerRuntimeController.RememberedSubtitleSelection?
): String? {
    if (streamKey == null) return null
    val identity = when (selection) {
        is PlayerRuntimeController.RememberedSubtitleSelection.Addon ->
            "addon:" + selection.id.ifBlank { selection.url }
        is PlayerRuntimeController.RememberedSubtitleSelection.Internal ->
            "track:" + (selection.track.trackId?.takeIf { it.isNotBlank() }
                ?: "${selection.track.language.orEmpty()}/${selection.track.name.orEmpty()}")
        PlayerRuntimeController.RememberedSubtitleSelection.Disabled, null -> return null
    }
    // Hashed: an add-on subtitle id can be a whole URL, and this becomes a preference key name.
    return "$streamKey|sub|${Integer.toHexString(identity.hashCode())}"
}

internal fun PlayerRuntimeController.subtitleDelayTrackKey(): String? =
    subtitleDelayTrackKey(subtitleDelayStorageKey(), currentTrackPreferenceForPersistence().subtitle)

/**
 * The delay saved for this stream's chosen subtitle. A stream saved before delays were kept per
 * subtitle has only the stream-level value, so that is the fallback when the player is prepared.
 */
internal suspend fun PlayerRuntimeController.loadSubtitleDelayForPreparation(): Int? {
    val streamKey = subtitleDelayStorageKey() ?: return null
    val trackKey = subtitleDelayTrackKey()
    return (trackKey?.let { trackPreferenceDataStore.loadSubtitleDelayMs(it) }
        ?: trackPreferenceDataStore.loadSubtitleDelayMs(streamKey)) ?: 0
}

/**
 * After the subtitle choice changed (#928): applies the delay saved for the new subtitle, or none.
 * The previous subtitle's offset must not carry over and then be saved under the new one.
 */
internal fun PlayerRuntimeController.restoreSubtitleDelayForSelectedSubtitle() {
    val trackKey = subtitleDelayTrackKey() ?: return
    scope.launch {
        val savedDelayMs = trackPreferenceDataStore.loadSubtitleDelayMs(trackKey) ?: 0
        // Another pick, or another stream, since the read started.
        if (subtitleDelayTrackKey() != trackKey) return@launch
        if (savedDelayMs == _uiState.value.subtitleDelayMs) return@launch
        subtitleDelayUs.set(savedDelayMs.toLong() * 1000L)
        if (isUsingMpvEngine()) mpvView?.setSubtitleDelayMs(savedDelayMs)
        _uiState.update { it.copy(subtitleDelayMs = savedDelayMs) }
        refreshActiveSubtitleTrackAfterTimingChange()
    }
}

internal fun PlayerRuntimeController.persistSubtitleDelay() {
    val key = subtitleDelayTrackKey() ?: subtitleDelayStorageKey() ?: return
    val currentDelayMs = _uiState.value.subtitleDelayMs
    scope.launch {
        trackPreferenceDataStore.saveSubtitleDelayMs(key, currentDelayMs.takeIf { it != 0 })
    }
}

/**
 * Drops this title's remembered subtitle choice (keeping its audio), so a new Auto / Off / On
 * mode decides the next episode instead of an old "Off" or track pick (#771).
 */
internal fun PlayerRuntimeController.forgetRememberedSubtitleSelection() {
    val audio = currentTrackPreferenceForPersistence().audio
    rememberedTrackPreference = PlayerRuntimeController.TrackPreference(audio = audio)
    loadedTrackPreference = loadedTrackPreference?.copy(subtitle = null)
    persistedTrackPreference = persistedTrackPreference?.copy(subtitle = null)
    explicitSubtitleSelectionForEngineSwitch = null
    effectiveSubtitleSelectionForEngineSwitch = null
    pendingRestoredAddonSubtitle = null
    persistTrackPreference()
}

/**
 * [saveDelay] is false when the subtitle choice itself just changed: the delay on screen was tuned
 * for the previous subtitle and must not be saved under the new one (#928).
 */
internal fun PlayerRuntimeController.persistTrackPreference(saveDelay: Boolean = true) {
    // Saved before the contentId check: a delay is worth keeping even when the title has no id.
    if (saveDelay) persistSubtitleDelay()
    val id = trackPreferenceKey() ?: return
    // This session's picks layered over the preference as loaded, so a field the user did not
    // touch keeps its saved value (#1063, #691). Delay changes call persistSubtitleDelay() alone.
    val pref = currentTrackPreferenceForPersistence()
    val audio = pref.audio
    val subtitle = pref.subtitle
    val persisted = com.fetch.tv.data.local.PersistedTrackPreference(
        subtitleType = when (subtitle) {
            is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> "INTERNAL"
            is PlayerRuntimeController.RememberedSubtitleSelection.Addon -> "ADDON"
            PlayerRuntimeController.RememberedSubtitleSelection.Disabled -> "DISABLED"
            null -> null
        },
        subtitleLanguage = when (subtitle) {
            is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> subtitle.track.language
            is PlayerRuntimeController.RememberedSubtitleSelection.Addon -> subtitle.language
            else -> null
        },
        subtitleName = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.name,
        subtitleTrackId = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.trackId,
        subtitleIsForced = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Internal)?.track?.isForcedHint,
        addonSubtitleId = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.id,
        addonSubtitleUrl = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.url,
        addonSubtitleAddonName = (subtitle as? PlayerRuntimeController.RememberedSubtitleSelection.Addon)?.addonName,
        audioLanguage = audio?.language,
        audioName = audio?.name,
        audioTrackId = audio?.trackId
    )
    val saved = if (isLiveTrackPreferenceKey(id)) persisted.forAnyChannel() else persisted
    scope.launch { trackPreferenceDataStore.save(id, saved) }
}

internal fun PlayerRuntimeController.captureCurrentAudioSelectionForSubtitleRefresh(
    player: Player
): PlayerRuntimeController.PendingAudioSelection? {
    val state = _uiState.value
    state.audioTracks.getOrNull(state.selectedAudioTrackIndex)?.let { selected ->
        return PlayerRuntimeController.PendingAudioSelection(
            language = selected.language,
            name = selected.name,
            streamUrl = currentStreamUrl,
            trackId = selected.trackId
        )
    }

    player.currentTracks.groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_AUDIO) return@forEach
        for (i in 0 until trackGroup.length) {
            if (trackGroup.isTrackSelected(i)) {
                val format = trackGroup.getTrackFormat(i)
                return PlayerRuntimeController.PendingAudioSelection(
                    language = format.language,
                    name = format.label ?: format.language,
                    streamUrl = currentStreamUrl,
                    trackId = format.id
                )
            }
        }
    }
    return null
}

/**
 * Stops an addon subtitle download that mpv has not attached yet, so it cannot land on top of a
 * later choice (another addon subtitle, an internal track or Off), and drops its spinner.
 */
internal fun PlayerRuntimeController.cancelMpvAddonSubtitleSelection() {
    mpvAddonSubtitlePickToken++
    mpvAddonSubtitleSelectionJob?.cancel()
    mpvAddonSubtitleSelectionJob = null
    if (_uiState.value.loadingAddonSubtitleUrl != null) {
        _uiState.update { it.copy(loadingAddonSubtitleUrl = null) }
    }
}

/** Prefix of the files [writeMpvAddonSubtitleCacheFile] writes; [deleteMpvAddonSubtitleCacheFiles] removes them. */
internal const val MPV_ADDON_SUBTITLE_CACHE_PREFIX = "mpv_addon_"

/**
 * Writes the normalized subtitle for mpv under a name unique to the subtitle (id and URL) and
 * with the extension of its real format, so mpv picks the right demuxer for ASS and VTT.
 */
internal fun PlayerRuntimeController.writeMpvAddonSubtitleCacheFile(
    subtitle: Subtitle,
    body: String,
): java.io.File {
    val cacheDir = java.io.File(context.cacheDir, "subtitles").also { it.mkdirs() }
    val extension = when (PlayerSubtitleUtils.sniffSubtitleMimeType(body, subtitle.url)) {
        MimeTypes.TEXT_SSA -> "ass"
        MimeTypes.TEXT_VTT -> "vtt"
        MimeTypes.APPLICATION_TTML -> "ttml"
        else -> "srt"
    }
    val key = Integer.toHexString("${subtitle.id}\u0000${subtitle.url}".hashCode())
    val file = java.io.File(cacheDir, "$MPV_ADDON_SUBTITLE_CACHE_PREFIX$key.$extension")
    file.writeText(body, Charsets.UTF_8)
    return file
}

/** Removes every file mpv was handed for addon subtitles (plain and AutoSync copies). */
internal fun PlayerRuntimeController.deleteMpvAddonSubtitleCacheFiles() {
    val cacheDir = java.io.File(context.cacheDir, "subtitles")
    // Off the caller's (main) thread; mpv has read text subtitles into memory by now.
    Thread({
        runCatching {
            cacheDir.listFiles { file -> file.isFile && file.name.startsWith("mpv_") }
                ?.forEach { it.delete() }
        }
    }, "mpv-subtitle-cache-cleanup").start()
}
