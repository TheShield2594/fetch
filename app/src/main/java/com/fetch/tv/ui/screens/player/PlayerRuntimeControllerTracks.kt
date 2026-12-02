@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.SubtitleMode
import com.fetch.tv.data.local.forcedOnlyForMatchingAudio
import com.fetch.tv.data.local.suppressPlayerTextAutoSelect
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.common.util.UnstableApi
import com.fetch.tv.core.player.FrameRateUtils
import com.fetch.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.domain.model.Subtitle
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import com.fetch.tv.ui.util.languageCodeToName

@UnstableApi
internal fun PlayerRuntimeController.updateAvailableTracks(tracks: Tracks) {
    val audioTracks = mutableListOf<TrackInfo>()
    val subtitleTracks = mutableListOf<TrackInfo>()
    var selectedAudioIndex = -1
    var selectedSubtitleIndex = -1

    var hasVideoTrack = false
    var firstVideoFormat: Format? = null
    var selectedVideoFormat: Format? = null
    var bestVideoTrackSupport = C.FORMAT_UNSUPPORTED_TYPE
    val videoRenditions = mutableListOf<VideoQualityPolicy.Rendition>()
    var qualityFellBackToAuto = false
    var videoIsAdaptive = false
    var selectedVideoTrackSupport = C.FORMAT_UNSUPPORTED_TYPE

    tracks.groups.forEachIndexed { groupIndex, trackGroup ->
        val trackType = trackGroup.type

        when (trackType) {
            C.TRACK_TYPE_VIDEO -> {
                if (trackGroup.length > 0) {
                    hasVideoTrack = true
                    if (firstVideoFormat == null) {
                        firstVideoFormat = trackGroup.getTrackFormat(0)
                    }
                }

                // Renditions of an adaptive stream, for the quality picker (#775).
                if (trackGroup.length > 1 && trackGroup.isAdaptiveSupported) videoIsAdaptive = true
                for (i in 0 until trackGroup.length) {
                    videoRenditions += VideoQualityPolicy.Rendition(
                        height = trackGroup.getTrackFormat(i).height,
                        supported = trackGroup.isTrackSupported(i)
                    )
                }
                for (i in 0 until trackGroup.length) {
                    val support = trackGroup.getTrackSupport(i)
                    if (formatSupportRank(support) > formatSupportRank(bestVideoTrackSupport)) {
                        bestVideoTrackSupport = support
                    }
                    if (trackGroup.isTrackSelected(i)) {
                        val format = trackGroup.getTrackFormat(i)
                        val currentSelected = selectedVideoFormat
                        if (currentSelected == null || format.width > currentSelected.width ||
                            (format.width == currentSelected.width && (format.bitrate > currentSelected.bitrate))
                        ) {
                            selectedVideoFormat = format
                            selectedVideoTrackSupport = support
                        }
                    }
                }

                selectedVideoFormat?.let { format ->
                    if (format.frameRate > 0f) {
                        val raw = format.frameRate
                        val snapped = FrameRateUtils.snapToStandardRate(raw)
                        _uiState.update { currentState ->
                            if (currentState.detectedFrameRateSource == FrameRateSource.PROBE &&
                                currentState.detectedFrameRate > 0f
                            ) {
                                currentState
                            } else {
                                currentState.copy(
                                    detectedFrameRateRaw = raw,
                                    detectedFrameRate = snapped,
                                    detectedFrameRateSource = FrameRateSource.TRACK
                                )
                            }
                        }
                    }
                    // Extract video codec, resolution, and bitrate for stream info
                    currentVideoCodec = CustomDefaultTrackNameProvider.formatNameFromMime(format.sampleMimeType)
                        ?: CustomDefaultTrackNameProvider.formatNameFromMime(format.codecs)
                    currentVideoWidth = format.width.takeIf { it > 0 }
                    currentVideoHeight = format.height.takeIf { it > 0 }
                    currentVideoBitrate = format.bitrate.takeIf { it > 0 }
                }
            }
            C.TRACK_TYPE_AUDIO -> {
                for (i in 0 until trackGroup.length) {
                    val format = trackGroup.getTrackFormat(i)
                    val isSelected = trackGroup.isTrackSelected(i)
                    if (isSelected) selectedAudioIndex = audioTracks.size

                    val codecName = CustomDefaultTrackNameProvider.formatNameFromMime(format.sampleMimeType)
                    val describesVideo = (format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0
                    // The title is the label or the language; codec, layout and flags are the
                    // card's detail line, the same for both engines (#774).
                    val trackTexts = listOf(format.label, format.id)
                    audioTracks.add(
                        TrackInfo(
                            index = audioTracks.size,
                            name = TrackLabels.trackTitle(
                                format.label,
                                format.language,
                                context.getString(com.fetch.tv.R.string.player_track_audio_fallback, audioTracks.size + 1)
                            ),
                            language = format.language,
                            trackId = format.id,
                            codec = codecName,
                            channelCount = format.channelCount.takeIf { it > 0 },
                            isSelected = isSelected,
                            sampleRate = format.sampleRate.takeIf { it > 0 },
                            describesVideo = describesVideo,
                            isCommentary = TrackLabels.isCommentary(trackTexts, format.roleFlags),
                            isSupported = trackGroup.isTrackSupported(i)
                        )
                    )
                }
            }
            C.TRACK_TYPE_TEXT -> {
                for (i in 0 until trackGroup.length) {
                    val format = trackGroup.getTrackFormat(i)
                    // Skip addon subtitle tracks — they are managed separately
                    if (format.id?.contains(PlayerRuntimeController.ADDON_SUBTITLE_TRACK_ID_PREFIX) == true) continue
                    val isSelected = trackGroup.isTrackSelected(i)
                    if (isSelected) selectedSubtitleIndex = subtitleTracks.size

                    val hasForcedFlag = (format.selectionFlags and C.SELECTION_FLAG_FORCED) != 0
                    val trackTexts = listOfNotNull(format.label, format.language, format.id)
                    val nameHintForced = trackTexts.any { it.contains("forced", ignoreCase = true) }
                    val isSongsAndSigns = trackTexts.any {
                        it.contains("songs", ignoreCase = true) && it.contains("sign", ignoreCase = true)
                    }

                    subtitleTracks.add(
                        TrackInfo(
                            index = subtitleTracks.size,
                            // An unlabelled track reads "English", not "en" (#774).
                            name = TrackLabels.trackTitle(
                                format.label,
                                format.language,
                                context.getString(com.fetch.tv.R.string.player_track_subtitle_fallback, subtitleTracks.size + 1)
                            ),
                            language = format.language,
                            trackId = format.id,
                            codec = CustomDefaultTrackNameProvider.formatNameFromMime(format.sampleMimeType),
                            isForced = hasForcedFlag || nameHintForced || isSongsAndSigns,
                            isSelected = isSelected,
                            isSdh = TrackLabels.isSdh(listOf(format.label, format.id), format.roleFlags),
                            isCommentary = TrackLabels.isCommentary(listOf(format.label, format.id), format.roleFlags)
                        )
                    )
                }
            }
        }
    }

    currentStreamHasVideoTrack = hasVideoTrack
    val effectiveVideoFormat = selectedVideoFormat ?: firstVideoFormat
    val isHdrVideo = effectiveVideoFormat?.isHdrVideoFormat() == true
    if (effectiveVideoFormat != null) {
        currentVideoTrackMimeType = effectiveVideoFormat.sampleMimeType
        currentVideoTrackCodecs = effectiveVideoFormat.codecs
        currentVideoTrackWidth = effectiveVideoFormat.width.coerceAtLeast(0)
        currentVideoTrackHeight = effectiveVideoFormat.height.coerceAtLeast(0)
        currentVideoTrackBitrate = effectiveVideoFormat.bitrate
        currentVideoTrackColorTransfer = effectiveVideoFormat.colorInfo?.colorTransfer
        currentVideoTrackSelected = selectedVideoFormat != null
        currentVideoTrackBestSupport = if (selectedVideoFormat != null) {
            selectedVideoTrackSupport
        } else {
            bestVideoTrackSupport
        }
        currentVideoTrackIsLikelyVc1 = Vc1VideoFormatHeuristics.isLikelyVc1(
            sampleMimeType = effectiveVideoFormat.sampleMimeType,
            codecs = effectiveVideoFormat.codecs,
            label = effectiveVideoFormat.label
        )
        playbackAnalyticsDiagnostics.onVideoTrackSnapshot(
            format = effectiveVideoFormat,
            support = Util.getFormatSupportString(currentVideoTrackBestSupport),
            selected = currentVideoTrackSelected
        )
        val videoTrackSignature = buildString {
            append(currentVideoTrackMimeType ?: "unknown")
            append('|')
            append(currentVideoTrackCodecs ?: "unknown")
            append('|')
            append(currentVideoTrackWidth)
            append('x')
            append(currentVideoTrackHeight)
            append("|vc1=")
            append(currentVideoTrackIsLikelyVc1)
            append("|selected=")
            append(currentVideoTrackSelected)
            append("|support=")
            append(Util.getFormatSupportString(currentVideoTrackBestSupport))
            append("|vc1TrackBypass=")
            append(isVc1TrackSelectionBypassActiveForCurrentPlayback)
        }
        if (videoTrackSignature != lastLoggedVideoTrackSignature) {
            lastLoggedVideoTrackSignature = videoTrackSignature
            Log.i(
                PlayerRuntimeController.TAG,
                "VIDEO_TRACK: mime=${currentVideoTrackMimeType ?: "unknown"} " +
                        "codecs=${currentVideoTrackCodecs ?: "unknown"} " +
                        "size=${currentVideoTrackWidth}x${currentVideoTrackHeight} " +
                        "vc1=$currentVideoTrackIsLikelyVc1 " +
                        "selected=$currentVideoTrackSelected " +
                        "support=${Util.getFormatSupportString(currentVideoTrackBestSupport)} " +
                        "vc1TrackBypassActive=$isVc1TrackSelectionBypassActiveForCurrentPlayback"
            )
        }
        if (currentVideoTrackIsLikelyVc1 &&
            !currentVideoTrackSelected &&
            !isVc1TrackSelectionBypassActiveForCurrentPlayback
        ) {
            val currentPosition = _exoPlayer?.currentPosition ?: 0L
            vc1TrackSelectionBypassStreamUrls.add(currentStreamUrl)
            Log.w(
                PlayerRuntimeController.TAG,
                "VIDEO_TRACK: VC-1 present but unselected (audio-only); forcing video selection so the decoder can fail visibly " +
                    "support=${Util.getFormatSupportString(currentVideoTrackBestSupport)} positionMs=$currentPosition"
            )
            retryCurrentStreamWithVc1TrackSelectionBypass(currentPosition)
            return
        }
    } else {
        currentVideoTrackMimeType = null
        currentVideoTrackCodecs = null
        currentVideoTrackWidth = 0
        currentVideoTrackHeight = 0
        currentVideoTrackColorTransfer = null
        currentVideoTrackSelected = false
        currentVideoTrackBestSupport = C.FORMAT_UNSUPPORTED_TYPE
        currentVideoTrackIsLikelyVc1 = false
        lastLoggedVideoTrackSignature = null
    }

    hasScannedTextTracksOnce = true
    Log.d(
        PlayerRuntimeController.TAG,
        "TRACKS updated: internalSubs=${subtitleTracks.size}, selectedInternalIndex=$selectedSubtitleIndex, " +
                "selectedAddon=${_uiState.value.selectedAddonSubtitle?.lang}, " +
                "pendingAddonLang=$pendingAddonSubtitleLanguage, pendingAddonTrackId=$pendingAddonSubtitleTrackId"
    )

    val pendingAddonTrackId = pendingAddonSubtitleTrackId
    if (!pendingAddonTrackId.isNullOrBlank()) {
        if (applyAddonSubtitleOverride(pendingAddonTrackId)) {
            Log.d(PlayerRuntimeController.TAG, "Selecting pending addon subtitle track id=$pendingAddonTrackId")
            pendingAddonSubtitleTrackId = null
            pendingAddonSubtitleLanguage = null
        }
    }

    val pendingLang = pendingAddonSubtitleLanguage
    if (
        pendingAddonSubtitleTrackId.isNullOrBlank() &&
        pendingLang != null &&
        subtitleTracks.isNotEmpty() &&
        _uiState.value.selectedAddonSubtitle == null
    ) {
        val preferredIndex = findBestInternalSubtitleTrackIndex(
            subtitleTracks = subtitleTracks,
            targets = listOf(pendingLang)
        )
        if (preferredIndex >= 0) {
            selectSubtitleTrack(preferredIndex)
            selectedSubtitleIndex = preferredIndex
        } else {
            Log.d(
                PlayerRuntimeController.TAG,
                "Skipping pending subtitle track switch: no text track matches language=$pendingLang"
            )
        }
        pendingAddonSubtitleLanguage = null
    }

    maybeRestorePendingAudioSelectionAfterSubtitleRefresh(audioTracks)?.let { restoredIndex ->
        selectedAudioIndex = restoredIndex
    }

    _uiState.update { state ->
        val finalSubtitleIndex = when {
            state.selectedAddonSubtitle != null -> -1
            selectedSubtitleIndex >= 0 -> selectedSubtitleIndex
            else -> state.selectedSubtitleTrackIndex
        }
        val qualityOptions = VideoQualityPolicy.options(videoRenditions, videoIsAdaptive)
        qualityFellBackToAuto = state.videoQualityChoice != VideoQualityPolicy.AUTO &&
            VideoQualityPolicy.effectiveChoice(state.videoQualityChoice, qualityOptions) == VideoQualityPolicy.AUTO
        state.copy(
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            selectedAudioTrackIndex = selectedAudioIndex,
            selectedSubtitleTrackIndex = finalSubtitleIndex,
            isHdrVideo = isHdrVideo,
            videoQualityOptions = qualityOptions,
            videoQualityChoice = VideoQualityPolicy.effectiveChoice(state.videoQualityChoice, qualityOptions)
        )
    }
    // The picked height is gone from this stream's renditions: free the selector again (#775).
    if (qualityFellBackToAuto) applyVideoQualityChoice(VideoQualityPolicy.AUTO)
    updateAudioControlAvailability(audioTracks, selectedAudioIndex)
    rememberEffectiveExoSubtitleSelectionForEngineSwitch(
        subtitleTracks = subtitleTracks,
        selectedSubtitleIndex = selectedSubtitleIndex
    )
    applyPersistedTrackPreference(
        audioTracks = audioTracks,
        subtitleTracks = subtitleTracks
    )
    if (currentStreamHasVideoTrack) {
        maybeScheduleFirstFrameWatchdog()
    } else {
        cancelFirstFrameWatchdog()
    }
    tryAutoSelectPreferredSubtitleFromAvailableTracks()
    maybeAdjustLibassPipelineForTracks(tracks)
}

private fun formatSupportRank(@C.FormatSupport formatSupport: Int): Int {
    return when (formatSupport) {
        C.FORMAT_HANDLED -> 4
        C.FORMAT_EXCEEDS_CAPABILITIES -> 3
        C.FORMAT_UNSUPPORTED_DRM -> 2
        C.FORMAT_UNSUPPORTED_SUBTYPE -> 1
        else -> 0
    }
}

private fun PlayerRuntimeController.rememberEffectiveExoSubtitleSelectionForEngineSwitch(
    subtitleTracks: List<TrackInfo>,
    selectedSubtitleIndex: Int
) {
    if (isUsingMpvEngine()) return

    val selection = when {
        selectedSubtitleIndex >= 0 -> {
            val selectedTrack = subtitleTracks.getOrNull(selectedSubtitleIndex) ?: return
            PlayerRuntimeController.RememberedSubtitleSelection.Internal(
                track = buildRememberedInternalSubtitleSelectionForEngineSwitch(
                    state = _uiState.value,
                    language = selectedTrack.language,
                    name = selectedTrack.name,
                    trackId = selectedTrack.trackId,
                    isForced = selectedTrack.isForced,
                    selectedUiTrackOverride = selectedTrack
                )
            )
        }
        _uiState.value.selectedAddonSubtitle != null -> {
            val addon = _uiState.value.selectedAddonSubtitle ?: return
            PlayerRuntimeController.RememberedSubtitleSelection.Addon(
                id = addon.id,
                url = addon.url,
                language = addon.lang,
                addonName = addon.addonName
            )
        }
        else -> null
    }

    if (selection != null) {
        effectiveSubtitleSelectionForEngineSwitch =
            PlayerRuntimeController.ExplicitSubtitleSelectionForEngineSwitch(
                streamUrl = currentStreamUrl,
                selection = selection
            )
    }
}

internal fun PlayerRuntimeController.maybeAdjustLibassPipelineForTracks(tracks: Tracks) {
    if (libassPipelineSwitchInFlight) return

    val hasAssSsaTrack = tracks.hasAssSsaTextTrack()
    if (hasAssSsaTrack) {
        hasDetectedAssSsaTrackForCurrentStream = true
    }
    // Don't rebuild just to drop libass, except when it's holding the MKV extractor on a DV
    // file and blocking conversion; then drop it so the DV extractor runs.
    val desiredUseLibass = requestedUseLibassByUser && hasDetectedAssSsaTrackForCurrentStream
    if (desiredUseLibass == activePlayerUsesLibass) return
    if (!desiredUseLibass) {
        val libassBlockingDvConvert = activePlayerUsesLibass &&
                isExperimentalDv7ToDv81ActiveForCurrentPlayback &&
                tracks.hasDolbyVisionConvertibleVideoTrack()
        if (!libassBlockingDvConvert) return
    }

    val player = _exoPlayer ?: return
    val resumePosition = player.currentPosition.takeIf { it > 0L }
    libassPipelineOverrideForCurrentStream = desiredUseLibass
    libassPipelineSwitchInFlight = true

    pendingSeekPosition = resumePosition ?: pendingSeekPosition
    _uiState.update { state ->
        state.copy(
            showLoadingOverlay = state.loadingOverlayEnabled
        )
    }

    scope.launch {
        releasePlayer(flushPlaybackState = true)
        initializePlayer(currentStreamUrl, currentHeaders)
    }
}

private fun Tracks.hasAssSsaTextTrack(): Boolean {
    groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_TEXT) return@forEach
        for (index in 0 until trackGroup.length) {
            val format = trackGroup.getTrackFormat(index)
            if (format.sampleMimeType == MimeTypes.TEXT_SSA) return true

            val hasAssCodec = format.codecs
                ?.split(',')
                ?.asSequence()
                ?.map { it.trim().lowercase(Locale.US) }
                ?.any { codec ->
                    codec == MimeTypes.TEXT_SSA ||
                            codec == "s_text/ass" ||
                            codec == "s_text/ssa" ||
                            codec.endsWith("/x-ssa")
                } == true
            if (hasAssCodec) return true
        }
    }
    return false
}

private val DV_CODEC_PREFIX = Regex("^(dvhe|dvh1|dvav|dva1|dav1)\\.")

/** PQ (HDR10/HDR10+), HLG or Dolby Vision video, whose bright output calls for the HDR subtitle style. */
private fun Format.isHdrVideoFormat(): Boolean {
    val transfer = colorInfo?.colorTransfer
    if (transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG) return true
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) return true
    return DV_CODEC_PREFIX.containsMatchIn(codecs?.lowercase(Locale.US).orEmpty())
}

// Profiles that the DolbyVisionExtractorsFactory actually converts (7 always, 5 when enabled).
private val DV_CONVERTIBLE_CODEC = Regex("^(dvhe|dvh1|dvav|dva1)\\.0?[57]\\.")

private fun Tracks.hasDolbyVisionConvertibleVideoTrack(): Boolean {
    groups.forEach { trackGroup ->
        if (trackGroup.type != C.TRACK_TYPE_VIDEO) return@forEach
        for (index in 0 until trackGroup.length) {
            val codec = trackGroup.getTrackFormat(index).codecs?.lowercase(Locale.US).orEmpty()
            if (DV_CONVERTIBLE_CODEC.containsMatchIn(codec)) return true
        }
    }
    return false
}

/** Whether a track's language is the remembered one, comparing codes ("eng" and "en" alike). */
internal fun rememberedLanguageMatches(trackLanguage: String?, rememberedLanguage: String?): Boolean {
    if (rememberedLanguage.isNullOrBlank()) return true
    if (trackLanguage.isNullOrBlank()) return false
    if (trackLanguage.trim().equals(rememberedLanguage.trim(), ignoreCase = true)) return true
    return PlayerSubtitleUtils.matchesLanguageCode(trackLanguage, rememberedLanguage)
}

internal fun PlayerRuntimeController.normalizeTrackMatchValue(value: String?): String? = value
    ?.lowercase()
    ?.replace(Regex("\\s+"), " ")
    ?.trim()
    ?.takeIf { it.isNotBlank() }

internal fun PlayerRuntimeController.maybeRestorePendingAudioSelectionAfterSubtitleRefresh(
    audioTracks: List<TrackInfo>
): Int? {
    val pending = pendingAudioSelectionAfterSubtitleRefresh ?: return null
    if (pending.streamUrl != currentStreamUrl) {
        pendingAudioSelectionAfterSubtitleRefresh = null
        return null
    }
    if (audioTracks.isEmpty()) return null

    val targetLang = normalizeTrackMatchValue(pending.language)
    val targetName = normalizeTrackMatchValue(pending.name)

    fun languageMatches(trackLanguage: String?): Boolean {
        val trackLang = normalizeTrackMatchValue(trackLanguage)
        return !targetLang.isNullOrBlank() &&
                !trackLang.isNullOrBlank() &&
                (trackLang == targetLang ||
                        trackLang.startsWith("$targetLang-") ||
                        trackLang.startsWith("${targetLang}_"))
    }

    // The track itself first: since #774 two unlabelled tracks of one language share a title.
    // Language must agree only when the saved selection had one: tracks with no language still
    // restore by id.
    val trackIdIndex = pending.trackId?.takeIf { it.isNotBlank() }?.let { id ->
        audioTracks.indexOfFirst { it.trackId == id && (targetLang.isNullOrBlank() || languageMatches(it.language)) }
    } ?: -1

    val exactNameIndex = if (trackIdIndex < 0 && !targetName.isNullOrBlank()) {
        audioTracks.indexOfFirst { track ->
            normalizeTrackMatchValue(track.name) == targetName
        }
    } else {
        -1
    }

    val nameContainsIndex = if (trackIdIndex < 0 && exactNameIndex < 0 && !targetName.isNullOrBlank()) {
        audioTracks.indexOfFirst { track ->
            normalizeTrackMatchValue(track.name)?.contains(targetName) == true
        }
    } else {
        -1
    }

    val languageIndex = if (trackIdIndex < 0 && exactNameIndex < 0 && nameContainsIndex < 0) {
        audioTracks.indexOfFirst { track -> languageMatches(track.language) }
    } else {
        -1
    }

    val index = when {
        trackIdIndex >= 0 -> trackIdIndex
        exactNameIndex >= 0 -> exactNameIndex
        nameContainsIndex >= 0 -> nameContainsIndex
        else -> languageIndex
    }

    pendingAudioSelectionAfterSubtitleRefresh = null
    if (index < 0) {
        Log.d(
            PlayerRuntimeController.TAG,
            "Audio restore skipped after subtitle refresh: no match for lang=$targetLang name=$targetName"
        )
        return null
    }

    val restoredTrack = audioTracks[index]
    Log.d(
        PlayerRuntimeController.TAG,
        "Restoring audio after subtitle refresh index=$index lang=${restoredTrack.language} name=${restoredTrack.name}"
    )
    selectAudioTrack(index)
    return index
}

internal fun PlayerRuntimeController.findMatchingTrackIndex(
    tracks: List<TrackInfo>,
    target: PlayerRuntimeController.RememberedTrackSelection
): Int {
    val strictIndex = findStrictMatchingTrackIndex(
        tracks = tracks,
        target = target
    )
    if (strictIndex >= 0) {
        return strictIndex
    }

    return findLanguageFallbackTrackIndex(
        tracks = tracks,
        target = target
    )
}

internal fun PlayerRuntimeController.findMatchingTrackIndexForEngineSwitchToMpv(
    tracks: List<TrackInfo>,
    target: PlayerRuntimeController.RememberedTrackSelection,
    sourceEngine: InternalPlayerEngine
): Int {
    val strictIndex = findStrictMatchingTrackIndex(
        tracks = tracks,
        target = target
    )
    if (strictIndex >= 0) {
        return strictIndex
    }

    if (sourceEngine == InternalPlayerEngine.EXOPLAYER && isUsingMpvEngine()) {
        val hintedIndex = findEngineSwitchHintTrackIndex(
            tracks = tracks,
            target = target
        )
        if (hintedIndex >= 0) {
            return hintedIndex
        }
    }

    return findLanguageFallbackTrackIndex(
        tracks = tracks,
        target = target
    )
}

private fun PlayerRuntimeController.findStrictMatchingTrackIndex(
    tracks: List<TrackInfo>,
    target: PlayerRuntimeController.RememberedTrackSelection
): Int {
    val targetTrackId = normalizeTrackMatchValue(target.trackId)
    val targetName = normalizeTrackMatchValue(target.name)

    val exactTrackIdIndex = if (!targetTrackId.isNullOrBlank()) {
        tracks.indexOfFirst { track ->
            normalizeTrackMatchValue(track.trackId) == targetTrackId &&
                    rememberedLanguageMatches(track.language, target.language) &&
                    (targetName.isNullOrBlank() || normalizeTrackMatchValue(track.name) == targetName ||
                            normalizeTrackMatchValue(track.name)?.contains(targetName) == true ||
                            // Saved before #774 with the codec suffix ("English (AAC 5.1)" or
                            // "und (AAC 5.1)"), now "English".
                            normalizeTrackMatchValue(track.name)?.let {
                                TrackLabels.legacySavedNameMatches(targetName, it, normalizeTrackMatchValue(track.language))
                            } == true)
        }
    } else {
        -1
    }
    if (exactTrackIdIndex >= 0) return exactTrackIdIndex

    val exactNameIndex = if (!targetName.isNullOrBlank()) {
        tracks.indexOfFirst { track ->
            normalizeTrackMatchValue(track.name) == targetName &&
                    rememberedLanguageMatches(track.language, target.language)
        }
    } else {
        -1
    }
    if (exactNameIndex >= 0) return exactNameIndex

    // Several names can contain the remembered one ("English" in "English Commentary"): rank
    // them, and leave commentary or description the remembered track wasn't to the language
    // fallback, which also weighs tracks whose names don't contain it (#722).
    val nameContainsIndex = if (!targetName.isNullOrBlank()) {
        val candidates = tracks.filter { track ->
            normalizeTrackMatchValue(track.name)?.contains(targetName) == true &&
                    rememberedLanguageMatches(track.language, target.language)
        }
        RememberedTrackFallback.pickNameMatch(candidates, target.name)
            ?.let { picked -> tracks.indexOfFirst { it === picked } } ?: -1
    } else {
        -1
    }
    if (nameContainsIndex >= 0) return nameContainsIndex

    return -1
}

private fun PlayerRuntimeController.findLanguageFallbackTrackIndex(
    tracks: List<TrackInfo>,
    target: PlayerRuntimeController.RememberedTrackSelection
): Int {
    val targetLang = normalizeTrackMatchValue(target.language)
    val result = if (!targetLang.isNullOrBlank()) {
        // Detect the regional variant from the remembered selection's name/language
        val targetVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
            language = target.language,
            name = target.name,
            trackId = target.trackId
        )
        val langCandidates = tracks.indices.filter { index ->
            val trackLang = normalizeTrackMatchValue(tracks[index].language)
            !trackLang.isNullOrBlank() &&
                    (trackLang == targetLang ||
                            trackLang.startsWith("$targetLang-") ||
                            trackLang.startsWith("${targetLang}_") ||
                            // mpv reports "eng", ExoPlayer "en": a preference saved under one
                            // engine still matches under the other (#722).
                            rememberedLanguageMatches(tracks[index].language, target.language))
        }

        // If the remembered track was forced, only consider forced candidates.
        // This prevents restoring a non-forced subtitle when the user had a forced
        // track selected (e.g. switching episodes where the new one lacks forced subs).
        val filteredCandidates = if (target.isForcedHint == true) {
            langCandidates.filter { index -> tracks[index].isForced }
        } else {
            langCandidates
        }

        if (filteredCandidates.size <= 1) {
            filteredCandidates.firstOrNull() ?: -1
        } else {
            // Not simply the first same-language track: that could be commentary or audio
            // description in a new release. Ties keep the stream's order (#722).
            filteredCandidates.maxBy { index ->
                val trackVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
                    language = tracks[index].language,
                    name = tracks[index].name,
                    trackId = tracks[index].trackId
                )
                RememberedTrackFallback.score(
                    candidate = tracks[index],
                    rememberedName = target.name,
                    sameVariant = trackVariant == targetVariant
                )
            }
        }
    } else {
        -1
    }
    return result
}

private fun PlayerRuntimeController.findEngineSwitchHintTrackIndex(
    tracks: List<TrackInfo>,
    target: PlayerRuntimeController.RememberedTrackSelection
): Int {
    val indexHint = target.indexHint?.takeIf { it >= 0 } ?: -1
    val languageIndexHint = target.languageIndexHint?.takeIf { it >= 0 }
    val targetForced = target.isForcedHint
    val sparseMetadata = hasSparseMpvSubtitleMetadataForEngineSwitch(tracks)
    val targetVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
        language = target.language,
        name = target.name,
        trackId = target.trackId
    )

    val baseCandidates = tracks.indices.filter { index ->
        val track = tracks[index]
        target.language.isNullOrBlank() ||
                PlayerSubtitleUtils.matchesLanguageCode(track.language, target.language) ||
                PlayerSubtitleUtils.detectTrackLanguageVariant(
                    language = track.language,
                    name = track.name,
                    trackId = track.trackId
                ) == targetVariant
    }
    val sparseCandidates = if (sparseMetadata) {
        if (targetForced == null) {
            tracks.indices.toList()
        } else {
            tracks.indices.filter { index -> tracks[index].isForced == targetForced }
                .ifEmpty { tracks.indices.toList() }
        }
    } else {
        emptyList()
    }

    if (baseCandidates.isEmpty()) {
        if (indexHint in sparseCandidates) {
            return indexHint
        }
        if (languageIndexHint != null && languageIndexHint in sparseCandidates.indices) {
            val resolved = sparseCandidates[languageIndexHint]
            return resolved
        }
        return -1
    }

    val preferredCandidates = if (targetForced == null) {
        baseCandidates
    } else {
        baseCandidates.filter { index -> tracks[index].isForced == targetForced }
            .ifEmpty { baseCandidates }
    }

    if (indexHint in preferredCandidates) {
        return indexHint
    }
    if (languageIndexHint != null && languageIndexHint in preferredCandidates.indices) {
        val resolved = preferredCandidates[languageIndexHint]
        return resolved
    }
    if (indexHint in baseCandidates) {
        return indexHint
    }
    if (indexHint in sparseCandidates) {
        return indexHint
    }
    if (languageIndexHint != null && languageIndexHint in sparseCandidates.indices) {
        val resolved = sparseCandidates[languageIndexHint]
        return resolved
    }

    return -1
}

private fun PlayerRuntimeController.hasSparseMpvSubtitleMetadataForEngineSwitch(
    tracks: List<TrackInfo>
): Boolean {
    if (tracks.isEmpty()) return false
    val sparseCount = tracks.count { track ->
        val normalizedName = normalizeTrackMatchValue(track.name)
        track.language.isNullOrBlank() &&
                (
                        normalizedName.isNullOrBlank() ||
                                normalizedName == "subtitle" ||
                                normalizedName.startsWith("subtitle ")
                        )
    }
    return sparseCount > 0 && sparseCount * 2 >= tracks.size
}

internal fun PlayerRuntimeController.applyPersistedTrackPreference(
    audioTracks: List<TrackInfo>,
    subtitleTracks: List<TrackInfo>
) {
    val switchPending = pendingEngineSwitchTrackPreference
        ?.takeIf { it.streamUrl == currentStreamUrl }
    if (pendingEngineSwitchTrackPreference != null && switchPending == null) {
        pendingEngineSwitchTrackPreference = null
    }
    val usingSwitchPending = switchPending != null
    val pendingCandidate = switchPending?.preference ?: persistedTrackPreference
    val pending: PlayerRuntimeController.TrackPreference = pendingCandidate ?: run {
        return
    }
    val switchSourceEngine = switchPending?.sourceEngine
    var updatedPending = pending
    var updatedSubtitleIndex: Int? = null
    var updatedAddonSubtitle: com.fetch.tv.domain.model.Subtitle? = null

    pending.audio?.let { audioSelection ->
        if (audioTracks.isEmpty()) {
            Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: audio deferred (no tracks yet)")
        } else {
            val index = findMatchingTrackIndex(audioTracks, audioSelection)
            if (index >= 0) {
                val alreadySelected = audioTracks.getOrNull(index)?.isSelected == true
                if (!alreadySelected) {
                    Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: audio index=$index lang=${audioTracks[index].language} name=${audioTracks[index].name}")
                    selectAudioTrack(index)
                    _uiState.update { it.copy(selectedAudioTrackIndex = index) }
                } else {
                    Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: audio index=$index already selected, clearing")
                    updatedPending = updatedPending.copy(audio = null)
                }
            } else {
                Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: audio no match for lang=${audioSelection.language} name=${audioSelection.name}, clearing")
                updatedPending = updatedPending.copy(audio = null)
            }
        }
    }

    when (val subtitleSelection = pending.subtitle) {
        null -> Unit
        PlayerRuntimeController.RememberedSubtitleSelection.Disabled -> {
            val alreadyDisabled = subtitleTracks.none { it.isSelected }
            if (!alreadyDisabled) {
                Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: subtitle disabled (re-applying)")
                autoSubtitleSelected = true
                isUserExplicitSubtitleSelection = true
                subtitleDisabledByPersistedPreference = true
                disableSubtitles()
                updatedSubtitleIndex = -1
            } else {
                Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: subtitle already disabled, clearing")
                autoSubtitleSelected = true
                isUserExplicitSubtitleSelection = true
                subtitleDisabledByPersistedPreference = true
                updatedSubtitleIndex = -1
                updatedPending = updatedPending.copy(subtitle = null)
            }
        }
        is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> {
            if (subtitleTracks.isEmpty()) {
                Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: internal subtitle deferred (no tracks yet)")
            } else {
                val index = if (usingSwitchPending && switchSourceEngine != null) {
                    findMatchingTrackIndexForEngineSwitchToMpv(
                        tracks = subtitleTracks,
                        target = subtitleSelection.track,
                        sourceEngine = switchSourceEngine
                    )
                } else {
                    findMatchingTrackIndex(subtitleTracks, subtitleSelection.track)
                }
                if (index >= 0) {
                    val alreadySelected = subtitleTracks.getOrNull(index)?.isSelected == true
                    if (!alreadySelected) {
                        Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: internal subtitle index=$index (re-applying)")
                        autoSubtitleSelected = true
                        isUserExplicitSubtitleSelection = true
                        selectSubtitleTrack(index)
                        updatedSubtitleIndex = index
                        updatedPending = updatedPending.copy(subtitle = null)
                    } else {
                        Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: internal subtitle index=$index already selected, keeping for pipeline restart")
                        autoSubtitleSelected = true
                        isUserExplicitSubtitleSelection = true
                        updatedSubtitleIndex = index
                    }
                } else {
                    val shouldDeferSwitchRestore = usingSwitchPending &&
                            switchSourceEngine == InternalPlayerEngine.EXOPLAYER &&
                            isUsingMpvEngine() &&
                            hasSparseMpvSubtitleMetadataForEngineSwitch(subtitleTracks)
                    val resolvedVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
                        language = subtitleSelection.track.language,
                        name = subtitleSelection.track.name,
                        trackId = subtitleSelection.track.trackId
                    )
                    if (!shouldDeferSwitchRestore) {
                        val state = _uiState.value
                        val addonFallback = state.addonSubtitles.firstOrNull { subtitle ->
                            PlayerSubtitleUtils.matchesLanguageCode(subtitle.lang, resolvedVariant)
                        }
                        if (addonFallback != null) {
                            Log.d(
                                PlayerRuntimeController.TAG,
                                "TRACK_PREF restore: internal no match, falling back to addon lang=${addonFallback.lang} variant=$resolvedVariant"
                            )
                            autoSubtitleSelected = true
                            isUserExplicitSubtitleSelection = true
                            subtitleAddonRestoredByPersistedPreference = true
                            pendingRestoredAddonSubtitle = addonFallback
                            selectAddonSubtitle(addonFallback)
                            maybeRunAutomaticSubtitleSync(addonFallback) // AutoSync hook
                            updatedAddonSubtitle = addonFallback
                            updatedPending = updatedPending.copy(subtitle = null)
                        } else if (state.isLoadingAddonSubtitles) {
                            // Addon subtitles are still arriving: keep the preference, so the
                            // fallback is searched again once they have loaded (#722).
                        } else {
                            Log.d(PlayerRuntimeController.TAG, "TRACK_PREF restore: internal subtitle no match, no addon fallback for variant=$resolvedVariant, clearing")
                            updatedPending = updatedPending.copy(subtitle = null)
                        }
                    }
                }
            }
        }
        is PlayerRuntimeController.RememberedSubtitleSelection.Addon -> {
            val state = _uiState.value
            // Only restore addon subtitle on exact match (same addon + same track ID).
            // Looser matches (same addon + same language, or any addon + same language)
            // should NOT override the normal auto-selection logic which prefers embedded
            // tracks over addon subtitles.
            val addonMatch = state.addonSubtitles.firstOrNull { subtitle ->
                subtitle.addonName == subtitleSelection.addonName && subtitle.id == subtitleSelection.id
            }
            if (addonMatch != null) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "Restoring same-series addon subtitle lang=${addonMatch.lang} id=${addonMatch.id}"
                )
                autoSubtitleSelected = true
                isUserExplicitSubtitleSelection = true
                subtitleAddonRestoredByPersistedPreference = true
                pendingRestoredAddonSubtitle = addonMatch
                selectAddonSubtitle(addonMatch)
                maybeRunAutomaticSubtitleSync(addonMatch) // AutoSync hook
                updatedAddonSubtitle = addonMatch
                val shouldKeepPendingUntilMpvConfirmsSelection =
                    usingSwitchPending && isUsingMpvEngine()
                val addonSelectedInMpv =
                    !shouldKeepPendingUntilMpvConfirmsSelection ||
                            isMpvAddonSubtitleTrackActive(addonMatch)
                if (addonSelectedInMpv) {
                    updatedPending = updatedPending.copy(subtitle = null)
                }
            } else {
                val addonSubtitlesStillLoading = state.isLoadingAddonSubtitles || state.addonSubtitles.isEmpty()
                if (addonSubtitlesStillLoading) {
                    // Addon subtitles haven't loaded yet — keep the preference
                    // so it can be restored once they arrive. Block auto-selection
                    // to prevent internal tracks from overriding the user's choice.
                    autoSubtitleSelected = true
                    isUserExplicitSubtitleSelection = true
                    subtitleAddonRestoredByPersistedPreference = true
                } else {
                    // Clear the persisted subtitle preference so tryAutoSelectPreferredSubtitleFromAvailableTracks
                    // can run its normal logic (prefer embedded over addon).
                    updatedPending = updatedPending.copy(subtitle = null)
                    // Reset auto-select flag in case it was set during the defer
                    // phase — allows tryAutoSelect to pick an embedded track.
                    autoSubtitleSelected = false
                    isUserExplicitSubtitleSelection = false
                    subtitleAddonRestoredByPersistedPreference = false
                }
            }
        }
    }

    _uiState.update { state ->
        state.copy(
            selectedSubtitleTrackIndex = updatedSubtitleIndex ?: state.selectedSubtitleTrackIndex,
            selectedAddonSubtitle = updatedAddonSubtitle ?: if (updatedSubtitleIndex != null) null else state.selectedAddonSubtitle
        )
    }
    val normalizedPending = updatedPending.takeUnless { it.audio == null && it.subtitle == null }
    if (usingSwitchPending) {
        pendingEngineSwitchTrackPreference = normalizedPending?.let { preference ->
            PlayerRuntimeController.PendingEngineSwitchTrackPreference(
                streamUrl = currentStreamUrl,
                preference = preference,
                sourceEngine = switchSourceEngine ?: currentInternalPlayerEngine
            )
        }
    } else {
        persistedTrackPreference = normalizedPending
    }
}

internal fun PlayerRuntimeController.subtitleLanguageTargets(): List<String> {
    val preferred = _uiState.value.subtitleStyle.preferredLanguage.lowercase()
    if (preferred == "none") return emptyList()
    val secondary = _uiState.value.subtitleStyle.secondaryPreferredLanguage?.lowercase()
    return listOfNotNull(preferred, secondary)
}

internal fun PlayerRuntimeController.findBestInternalSubtitleTrackIndex(
    subtitleTracks: List<TrackInfo>,
    targets: List<String>,
    forcedOnly: Boolean = false,
    normalOnly: Boolean = false,
    selectedAudioTrack: TrackInfo? = null
): Int {
    for ((targetPosition, target) in targets.withIndex()) {
        if (forcedOnly) {
            val forcedIndex = findBestForcedSubtitleTrackIndex(
                subtitleTracks = subtitleTracks,
                target = target,
                selectedAudioTrack = selectedAudioTrack
            )
            if (forcedIndex >= 0) return forcedIndex
            if (targetPosition == 0) return -1
            continue
        }
        val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
        val candidateIndexes = subtitleTracks.indices.filter { index ->
            val track = subtitleTracks[index]
            (!normalOnly || !track.isForced) && subtitleTrackMatchesLanguage(track, target)
        }
        if (candidateIndexes.isEmpty()) {
            if (normalizedTarget == "pt-br") {
                val brazilianFromGenericPt = findBrazilianPortugueseInGenericPtTracks(subtitleTracks, normalOnly)
                if (brazilianFromGenericPt >= 0) {
                    Log.d(
                        PlayerRuntimeController.TAG,
                        "AUTO_SUB pick internal pt-br via generic-pt tags index=$brazilianFromGenericPt"
                    )
                    return brazilianFromGenericPt
                }
                if (targetPosition == 0) {
                    return -1
                }
            }
            if (normalizedTarget == "es-419") {
                val latinoFromGenericEs = findLatinoSpanishInGenericEsTracks(subtitleTracks, normalOnly)
                if (latinoFromGenericEs >= 0) {
                    Log.d(
                        PlayerRuntimeController.TAG,
                        "AUTO_SUB pick internal es-419 via generic-es tags index=$latinoFromGenericEs"
                    )
                    return latinoFromGenericEs
                }
                if (targetPosition == 0) {
                    return -1
                }
            }
            continue
        }
        val preferredCandidateIndexes = TrackLabels.preferPlainSubtitles(
            candidateIndexes.filter { index -> !subtitleTracks[index].isForced }
                .takeIf { it.isNotEmpty() }
                ?: if (normalOnly) {
                    // Forced tracks are the only candidates but we explicitly want non-forced.
                    // Continue to the next target or let addon fallback handle it.
                    continue
                } else {
                    candidateIndexes
                }
        ) { index -> subtitleTracks[index] } // Plain before SDH, commentary last (#774).
        if (preferredCandidateIndexes.size == 1) {
            // For regional targets, verify the single candidate is actually the right variant.
            // A track with language="por" matches both "pt" and "pt-br" by language code,
            // but may be the wrong accent based on its name tags.
            if (normalizedTarget == "pt" || normalizedTarget == "es") {
                val track = subtitleTracks[preferredCandidateIndexes.first()]
                val variant = PlayerSubtitleUtils.detectTrackLanguageVariant(
                    language = track.language,
                    name = track.name,
                    trackId = track.trackId
                )
                if (variant != normalizedTarget && variant != track.language?.lowercase()) {
                    // Single candidate is a different variant (e.g. PT-BR when we want PT).
                    // Skip it so the search can continue to secondary target or addon fallback.
                    continue
                }
            }
            return preferredCandidateIndexes.first()
        }

        if (normalizedTarget == "pt" || normalizedTarget == "pt-br") {
            val tieBroken = breakPortugueseSubtitleTie(
                subtitleTracks = subtitleTracks,
                candidateIndexes = preferredCandidateIndexes,
                normalizedTarget = normalizedTarget
            )
            if (tieBroken >= 0) return tieBroken
        }
        if (normalizedTarget == "es" || normalizedTarget == "es-419") {
            val tieBroken = breakSpanishSubtitleTie(
                subtitleTracks = subtitleTracks,
                candidateIndexes = preferredCandidateIndexes,
                normalizedTarget = normalizedTarget
            )
            if (tieBroken >= 0) return tieBroken
        }
        return preferredCandidateIndexes.first()
    }
    return -1
}

private fun findBestForcedSubtitleTrackIndex(
    subtitleTracks: List<TrackInfo>,
    target: String,
    selectedAudioTrack: TrackInfo?
): Int {
    // isForced is set from both the ExoPlayer SELECTION_FLAG_FORCED and name/label/id containing "forced"
    val directMatch = subtitleTracks.indexOfFirst { track ->
        track.isForced &&
            subtitleTrackMatchesLanguage(track, target) &&
            selectedAudioTrack != null &&
            subtitleTrackMatchesSelectedAudioLanguage(track, selectedAudioTrack)
    }
    if (directMatch >= 0) return directMatch

    // For regional variants (pt-br, es-419) the track may have a generic language code
    // (e.g. "pt") but carry regional tags in its name/trackId. Use detectTrackLanguageVariant
    // to resolve the actual variant and match against the target.
    val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
    if (normalizedTarget == "pt-br" || normalizedTarget == "es-419") {
        return subtitleTracks.indexOfFirst { track ->
            track.isForced &&
                selectedAudioTrack != null &&
                subtitleTrackMatchesSelectedAudioLanguage(track, selectedAudioTrack) &&
                PlayerSubtitleUtils.detectTrackLanguageVariant(
                    language = track.language,
                    name = track.name,
                    trackId = track.trackId
                ) == normalizedTarget
        }
    }
    return -1
}

private fun subtitleTrackMatchesLanguage(track: TrackInfo, target: String): Boolean {
    return trackMatchesLanguage(
        name = track.name,
        language = track.language,
        trackId = track.trackId,
        target = target
    )
}

private fun audioTrackMatchesLanguage(track: TrackInfo, target: String): Boolean {
    return trackMatchesLanguage(
        name = track.name,
        language = track.language,
        trackId = track.trackId,
        target = target
    )
}

internal fun trackMatchesLanguage(
    name: String?,
    language: String?,
    trackId: String?,
    target: String
): Boolean {
    if (PlayerSubtitleUtils.matchesLanguageCode(language, target)) return true
    val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
    if (!PlayerSubtitleUtils.isUndeterminedLanguageTag(language)) {
        // A real language tag is trusted over the title: "English (HI)" is not Hindi and
        // "English DTS-ES" is not Spanish (#721). Only the Chinese script variant is read from
        // the title, since "chi" tracks often carry "CHS" / "繁體" there.
        return (normalizedTarget == "zh-cn" || normalizedTarget == "zh-tw") &&
            PlayerSubtitleUtils.detectTrackLanguageVariant(language, name, trackId) == normalizedTarget
    }
    // Untagged track: match whole language names only, never a bare code inside the title.
    return trackTitleNamesLanguage(listOfNotNull(name, trackId).joinToString(" "), target)
}

/**
 * Whether an untagged track's title names [target]: the title reads as that language
 * ("Spanish", "Português (Brasil)", "ENG"), or contains its display name as a whole word.
 */
private fun trackTitleNamesLanguage(title: String, target: String): Boolean {
    if (title.isBlank()) return false
    // Only a title that resolves to a known language counts ("HE-AAC" must not read as Hebrew).
    val rawTitle = title.trim().lowercase(Locale.ROOT).replace('_', '-')
    val normalizedTitle = PlayerSubtitleUtils.normalizeLanguageCode(title)
    val titleIsLanguage = normalizedTitle != rawTitle ||
        (rawTitle.length in 2..3 && rawTitle.all { it.isLetter() })
    if (titleIsLanguage && PlayerSubtitleUtils.matchesLanguageCode(normalizedTitle, target)) return true
    val targetName = languageCodeToName(target).lowercase(Locale.ROOT)
    return targetName.isNotBlank() &&
        targetName != target.lowercase(Locale.ROOT) &&
        languageCodeAppearsInHaystack(title.lowercase(Locale.ROOT), targetName)
}

internal fun PlayerRuntimeController.selectedAudioMatchesResolvedPreferredAudio(track: TrackInfo): Boolean {
    return mpvPreferredAudioLanguages.any { target -> audioTrackMatchesLanguage(track, target) }
}

private fun languageCodeAppearsInHaystack(haystack: String, normalizedTarget: String): Boolean =
    PlayerSubtitleUtils.containsWholeWord(haystack, normalizedTarget)

private fun subtitleTrackMatchesSelectedAudioLanguage(
    subtitleTrack: TrackInfo,
    selectedAudioTrack: TrackInfo
): Boolean {
    selectedAudioLanguageTarget(selectedAudioTrack)?.let { audioLanguage ->
        if (subtitleTrackMatchesLanguage(subtitleTrack, audioLanguage)) return true
    }

    val subtitleLanguageName = subtitleTrack.language
        ?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        ?.let { languageCodeToName(it).lowercase(Locale.ROOT) }
    val audioHaystack = listOfNotNull(
        selectedAudioTrack.name,
        selectedAudioTrack.language,
        selectedAudioTrack.trackId
    ).joinToString(" ").lowercase(Locale.ROOT)
    return !subtitleLanguageName.isNullOrBlank() && languageCodeAppearsInHaystack(audioHaystack, subtitleLanguageName)
}

internal fun selectedAudioTrackForSubtitleMatching(state: PlayerUiState): TrackInfo? {
    return state.audioTracks.getOrNull(state.selectedAudioTrackIndex)
        ?: state.audioTracks.firstOrNull { it.isSelected }
}

internal fun selectedAudioLanguageTarget(track: TrackInfo): String? {
    track.language
        ?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        ?.let { return it }

    // Untagged audio: read the language from the title, by whole names only, so
    // "English DTS-ES 6.1" is English rather than Spanish (#721).
    val title = listOfNotNull(track.name, track.trackId).joinToString(" ")
    return AVAILABLE_SUBTITLE_LANGUAGES.firstOrNull { language ->
        trackTitleNamesLanguage(title, language.code)
    }?.code
}

internal fun addonSubtitleIsForced(subtitle: Subtitle): Boolean {
    return listOf(subtitle.id, subtitle.url, subtitle.addonName).any {
        it.contains("forced", ignoreCase = true)
    }
}

/**
 * The first addon subtitle in [target]'s language that is a full one. Every full-subtitle pick goes
 * through here, so a forced addon is only ever chosen by the forced-only branch (#771).
 */
internal fun List<Subtitle>.firstFullSubtitleFor(target: String): Subtitle? = firstOrNull { subtitle ->
    !addonSubtitleIsForced(subtitle) && PlayerSubtitleUtils.matchesLanguageCode(subtitle.lang, target)
}

private fun addonSubtitleMatchesLanguage(subtitle: Subtitle, target: String): Boolean {
    if (PlayerSubtitleUtils.matchesLanguageCode(subtitle.lang, target)) return true
    // A real language tag is trusted; the id/url/addon-name fallback is only for untagged subtitles (#721).
    if (!PlayerSubtitleUtils.isUndeterminedLanguageTag(subtitle.lang)) return false
    val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
    val targetName = languageCodeToName(target).lowercase(Locale.ROOT)
    val haystack = listOf(subtitle.lang, subtitle.id, subtitle.url, subtitle.addonName)
        .joinToString(" ")
        .lowercase(Locale.ROOT)
    return languageCodeAppearsInHaystack(haystack, normalizedTarget) ||
        (targetName.isNotBlank() && languageCodeAppearsInHaystack(haystack, targetName))
}

private fun addonSubtitleMatchesSelectedAudioLanguage(
    subtitle: Subtitle,
    selectedAudioTrack: TrackInfo
): Boolean {
    selectedAudioLanguageTarget(selectedAudioTrack)?.let { audioLanguage ->
        if (addonSubtitleMatchesLanguage(subtitle, audioLanguage)) return true
    }

    val subtitleLanguageName = subtitle.lang
        .takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        ?.let { languageCodeToName(it).lowercase(Locale.ROOT) }
    val audioHaystack = listOfNotNull(
        selectedAudioTrack.name,
        selectedAudioTrack.language,
        selectedAudioTrack.trackId
    ).joinToString(" ").lowercase(Locale.ROOT)
    return !subtitleLanguageName.isNullOrBlank() && languageCodeAppearsInHaystack(audioHaystack, subtitleLanguageName)
}

internal fun PlayerRuntimeController.findBrazilianPortugueseInGenericPtTracks(
    subtitleTracks: List<TrackInfo>,
    normalOnly: Boolean = false
): Int {
    val genericPtIndexes = subtitleTracks.indices.filter { index ->
        if (normalOnly && subtitleTracks[index].isForced) return@filter false
        val trackLanguage = subtitleTracks[index].language ?: return@filter false
        PlayerSubtitleUtils.normalizeLanguageCode(trackLanguage) == "pt"
    }
    if (genericPtIndexes.isEmpty()) return -1

    val brazilianNonForced = genericPtIndexes.filter { index ->
        !subtitleTracks[index].isForced &&
                subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.BRAZILIAN_TAGS) &&
                !subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.EUROPEAN_PT_TAGS)
    }
    if (brazilianNonForced.isNotEmpty()) return brazilianNonForced.first()

    return genericPtIndexes.firstOrNull { index ->
        subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.BRAZILIAN_TAGS) &&
                !subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.EUROPEAN_PT_TAGS)
    } ?: genericPtIndexes.firstOrNull { index ->
        subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.BRAZILIAN_TAGS)
    } ?: -1
}

internal fun PlayerRuntimeController.breakPortugueseSubtitleTie(
    subtitleTracks: List<TrackInfo>,
    candidateIndexes: List<Int>,
    normalizedTarget: String
): Int {
    fun hasBrazilianTags(index: Int): Boolean {
        return subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.BRAZILIAN_TAGS)
    }

    fun hasEuropeanTags(index: Int): Boolean {
        return subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.EUROPEAN_PT_TAGS)
    }

    return if (normalizedTarget == "pt-br") {
        candidateIndexes.firstOrNull { hasBrazilianTags(it) && !hasEuropeanTags(it) }
            ?: candidateIndexes.firstOrNull { hasBrazilianTags(it) }
            ?: candidateIndexes.first()
    } else {
        candidateIndexes.firstOrNull { hasEuropeanTags(it) && !hasBrazilianTags(it) }
            ?: candidateIndexes.firstOrNull { hasEuropeanTags(it) }
            ?: candidateIndexes.firstOrNull { !hasBrazilianTags(it) }
            ?: candidateIndexes.first()
    }
}

internal fun PlayerRuntimeController.findLatinoSpanishInGenericEsTracks(
    subtitleTracks: List<TrackInfo>,
    normalOnly: Boolean = false
): Int {
    val genericEsIndexes = subtitleTracks.indices.filter { index ->
        if (normalOnly && subtitleTracks[index].isForced) return@filter false
        val trackLanguage = subtitleTracks[index].language ?: return@filter false
        PlayerSubtitleUtils.normalizeLanguageCode(trackLanguage) == "es"
    }
    if (genericEsIndexes.isEmpty()) return -1

    val latinoNonForced = genericEsIndexes.filter { index ->
        !subtitleTracks[index].isForced &&
                subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.LATINO_TAGS) &&
                !subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.CASTILIAN_TAGS)
    }
    if (latinoNonForced.isNotEmpty()) return latinoNonForced.first()

    return genericEsIndexes.firstOrNull { index ->
        subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.LATINO_TAGS) &&
                !subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.CASTILIAN_TAGS)
    } ?: genericEsIndexes.firstOrNull { index ->
        subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.LATINO_TAGS)
    } ?: -1
}

internal fun PlayerRuntimeController.breakSpanishSubtitleTie(
    subtitleTracks: List<TrackInfo>,
    candidateIndexes: List<Int>,
    normalizedTarget: String
): Int {
    fun hasLatinoTags(index: Int): Boolean {
        return subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.LATINO_TAGS)
    }

    fun hasCastilianTags(index: Int): Boolean {
        return subtitleHasAnyTag(subtitleTracks[index], PlayerSubtitleUtils.CASTILIAN_TAGS)
    }

    return if (normalizedTarget == "es-419") {
        candidateIndexes.firstOrNull { hasLatinoTags(it) && !hasCastilianTags(it) }
            ?: candidateIndexes.firstOrNull { hasLatinoTags(it) }
            ?: candidateIndexes.first()
    } else {
        candidateIndexes.firstOrNull { hasCastilianTags(it) && !hasLatinoTags(it) }
            ?: candidateIndexes.firstOrNull { hasCastilianTags(it) }
            ?: candidateIndexes.firstOrNull { !hasLatinoTags(it) }
            ?: candidateIndexes.first()
    }
}

internal fun PlayerRuntimeController.subtitleHasAnyTag(track: TrackInfo, tags: List<String>): Boolean {
    val haystack = listOfNotNull(track.name, track.language, track.trackId)
        .joinToString(" ")
        .lowercase(Locale.ROOT)
    return tags.any { tag -> haystack.contains(tag) }
}

/**
 * Checks whether the selected audio track matches the subtitle target language for the purpose
 * of activating forced-only subtitle mode. This is more lenient than [audioTrackMatchesLanguage]
 * for regional variants: if the target is "pt-br" and the audio language is generic "pt",
 * we consider it a match because the audio is likely Brazilian Portuguese even without explicit
 * regional tags. Same logic applies to "es-419" matching generic "es" audio.
 */
private fun audioMatchesSubtitleTargetForForced(audioTrack: TrackInfo, target: String): Boolean {
    if (audioTrackMatchesLanguage(audioTrack, target)) return true

    val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
    val baseTarget = normalizedTarget.substringBefore('-')
    if (baseTarget == normalizedTarget) return false // not a regional variant

    // Check if the audio track's base language matches the target's base language.
    // e.g. audio="pt" matches target="pt-br", audio="es" matches target="es-419"
    val audioVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
        language = audioTrack.language,
        name = audioTrack.name,
        trackId = audioTrack.trackId
    )
    // If audio is generic base (e.g. "pt") or the same regional variant (e.g. "pt-br"), match.
    return audioVariant == baseTarget || audioVariant == normalizedTarget
}

internal fun PlayerRuntimeController.tryAutoSelectPreferredSubtitleFromAvailableTracks() {
    if (isUserExplicitSubtitleSelection) {
        // A remembered "Off" means no regular subtitles, not no forced narrative ones (#771).
        if (subtitleDisabledByPersistedPreference) showForcedNarrativeSubtitleWhileOff()
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: user explicitly selected current subtitle")
        return
    }
    if (hasBurnedInServerSubtitle) {
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: server is burning in a subtitle")
        return
    }
    // Addon subtitles that already failed on this stream are not picked again (#716).
    val state = _uiState.value.let { current ->
        if (failedAutoAddonSubtitleUrls.isEmpty()) {
            current
        } else {
            current.copy(addonSubtitles = current.addonSubtitles.filterNot { it.url in failedAutoAddonSubtitleUrls })
        }
    }
    val preferredTargets = subtitleLanguageTargets()
    val primaryTarget = preferredTargets.firstOrNull()

    if (autoSubtitleSelected) {
        val currentSelectedLang = when {
            state.selectedAddonSubtitle != null -> state.selectedAddonSubtitle?.lang
            state.selectedSubtitleTrackIndex >= 0 -> state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)?.language
            else -> null
        }
        val isPrimarySatisfied = primaryTarget != null && currentSelectedLang != null &&
            PlayerSubtitleUtils.matchesLanguageCode(currentSelectedLang, primaryTarget)
        val hasBetterAddonMatch = !isPrimarySatisfied && primaryTarget != null &&
            state.addonSubtitles.any { PlayerSubtitleUtils.matchesLanguageCode(it.lang, primaryTarget) }

        if (!hasBetterAddonMatch) return
    }
    val selectedAudioTrack = selectedAudioTrackForSubtitleMatching(state)
    val mode = state.subtitleStyle.mode
    val useForcedSubtitles = state.subtitleStyle.forcedOnlyForMatchingAudio
    val forcedTarget = when {
        !useForcedSubtitles -> null
        primaryTarget != null && selectedAudioTrack != null && audioMatchesSubtitleTargetForForced(selectedAudioTrack, primaryTarget) ->
            primaryTarget
        // Off: forced subtitles for whatever language the audio is in, and never full ones.
        mode == SubtitleMode.OFF && selectedAudioTrack != null ->
            selectedAudioLanguageTarget(selectedAudioTrack)
        primaryTarget == null &&
            selectedAudioTrack != null &&
            selectedAudioMatchesResolvedPreferredAudio(selectedAudioTrack) ->
            selectedAudioLanguageTarget(selectedAudioTrack)
        else -> null
    }
    val forcedOnly = forcedTarget != null
    val targets = when {
        forcedTarget != null -> listOf(forcedTarget)
        mode == SubtitleMode.OFF -> emptyList()
        primaryTarget != null -> preferredTargets
        // On with no preferred language: subtitles in the audio's language.
        mode == SubtitleMode.ON && selectedAudioTrack != null ->
            listOfNotNull(selectedAudioLanguageTarget(selectedAudioTrack))
        else -> emptyList()
    }
    Log.d(
        PlayerRuntimeController.TAG,
        "AUTO_SUB eval: targets=$targets, forcedOnly=$forcedOnly, selectedAudio=${selectedAudioTrack?.language}/${selectedAudioTrack?.name}, scannedText=$hasScannedTextTracksOnce, " +
            "internalCount=${state.subtitleTracks.size}, selectedInternal=${state.selectedSubtitleTrackIndex}, " +
            "addonCount=${state.addonSubtitles.size}, selectedAddon=${state.selectedAddonSubtitle?.lang}"
    )
    if (useForcedSubtitles && selectedAudioTrack == null) {
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB defer: selected audio track unknown")
        return
    }
    if (targets.isEmpty()) {
        autoSubtitleSelected = true
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: preferred=none mode=$mode")
        if (isUsingMpvEngine()) {
            mpvView?.disableSubtitles()
        } else if (mode == SubtitleMode.OFF && (state.selectedSubtitleTrackIndex >= 0 || state.selectedAddonSubtitle != null)) {
            disableSubtitles()
            _uiState.update { it.copy(selectedSubtitleTrackIndex = -1, selectedAddonSubtitle = null) }
        }
        return
    }

    val internalIndex = findBestInternalSubtitleTrackIndex(
        subtitleTracks = state.subtitleTracks,
        targets = targets,
        forcedOnly = forcedOnly,
        normalOnly = !forcedOnly,
        selectedAudioTrack = selectedAudioTrack
    )
    if (internalIndex >= 0 && hasScannedTextTracksOnce) {
        // Determine which target position this internal match satisfies,
        // taking regional variant into account so that e.g. a PT-BR track
        // is not treated as a primary match when the user wants PT.
        val matchedTrack = state.subtitleTracks[internalIndex]
        val trackVariant = PlayerSubtitleUtils.detectTrackLanguageVariant(
            language = matchedTrack.language,
            name = matchedTrack.name,
            trackId = matchedTrack.trackId
        )
        val matchedTargetPosition = targets.indexOfFirst { target ->
            val normalizedTarget = PlayerSubtitleUtils.normalizeLanguageCode(target)
            trackVariant == normalizedTarget ||
                    PlayerSubtitleUtils.matchesLanguageCode(trackVariant, target)
        }
        val addonSubtitlesLoaded = !state.isLoadingAddonSubtitles
        if (matchedTargetPosition > 0 && !addonSubtitlesLoaded) {
            Log.d(
                PlayerRuntimeController.TAG,
                "AUTO_SUB defer: internal match is secondary target pos=$matchedTargetPosition, addons still loading"
            )
            return
        }
        // If internal match is secondary and a primary addon match exists, prefer the addon.
        if (matchedTargetPosition > 0 && addonSubtitlesLoaded) {
            val primaryTarget = targets.first()
            val primaryAddonMatch = state.addonSubtitles.firstFullSubtitleFor(primaryTarget)
            if (primaryAddonMatch != null) {
                autoSubtitleSelected = true
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SUB pick addon (primary) over internal (secondary): addon lang=${primaryAddonMatch.lang} vs internal variant=$trackVariant"
                )
                selectAddonSubtitle(primaryAddonMatch)
                maybeRunAutomaticSubtitleSync(primaryAddonMatch) // AutoSync hook
                return
            }
        }
        autoSubtitleSelected = true
        val currentInternal = state.selectedSubtitleTrackIndex
        val currentAddon = state.selectedAddonSubtitle
        if (currentInternal != internalIndex || currentAddon != null) {
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB pick internal index=$internalIndex lang=${state.subtitleTracks[internalIndex].language}")
            selectSubtitleTrack(internalIndex)
            _uiState.update { it.copy(selectedSubtitleTrackIndex = internalIndex, selectedAddonSubtitle = null) }
        } else {
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: preferred internal already selected")
        }
        return
    }

    if (forcedOnly) {
        val requiredForcedTarget = forcedTarget ?: return
        if (!hasScannedTextTracksOnce) {
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB defer forced: text tracks not scanned yet")
            return
        }
        if (state.isLoadingAddonSubtitles) {
            // Disable any non-forced subtitle ExoPlayer auto-selected while we wait.
            val hasNonForcedSubtitleActive = state.selectedSubtitleTrackIndex >= 0 &&
                state.subtitleTracks.getOrNull(state.selectedSubtitleTrackIndex)?.isForced != true
            if (hasNonForcedSubtitleActive) {
                Log.d(PlayerRuntimeController.TAG, "AUTO_SUB forced: disabling non-forced subtitle while addons load")
                disableSubtitles()
                _uiState.update { it.copy(selectedSubtitleTrackIndex = -1) }
            }
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB defer forced: addon subtitles still loading")
            return
        }
        val forcedAddonMatch = state.addonSubtitles.firstOrNull { subtitle ->
            addonSubtitleIsForced(subtitle) &&
                addonSubtitleMatchesLanguage(subtitle, requiredForcedTarget) &&
                selectedAudioTrack != null &&
                addonSubtitleMatchesSelectedAudioLanguage(subtitle, selectedAudioTrack)
        }
        if (forcedAddonMatch != null) {
            autoSubtitleSelected = true
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB pick forced addon lang=${forcedAddonMatch.lang} id=${forcedAddonMatch.id}")
            selectAddonSubtitle(forcedAddonMatch)
            return
        }
        autoSubtitleSelected = true
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: forced subtitles requested but no forced match found")
        disableSubtitles()
        return
    }

    val selectedAddon = state.selectedAddonSubtitle
    val selectedAddonMatchesTarget = selectedAddon != null &&
        // Full subtitles only: a forced addon is picked by the forced-only branch above.
        !addonSubtitleIsForced(selectedAddon) &&
        targets.any { target -> PlayerSubtitleUtils.matchesLanguageCode(selectedAddon.lang, target) }
    if (selectedAddonMatchesTarget) {
        val matchingSelectedAddon = selectedAddon ?: return
        val selectedMatchesPrimary = PlayerSubtitleUtils.matchesLanguageCode(
            matchingSelectedAddon.lang, targets.first()
        )
        if (selectedMatchesPrimary) {
            autoSubtitleSelected = true
            maybeRunAutomaticSubtitleSync(matchingSelectedAddon) // AutoSync hook
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB stop: matching addon already selected (primary match)")
            return
        }
        Log.d(
            PlayerRuntimeController.TAG,
            "AUTO_SUB: selected addon ${matchingSelectedAddon.lang} matches secondary target, checking for primary addon"
        )
    }

    // Wait until we have at least one full text-track scan to avoid choosing addon too early.
    if (!hasScannedTextTracksOnce) {
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB defer addon fallback: text tracks not scanned yet")
        return
    }

    val playerReady = if (isUsingMpvEngine()) {
        mpvView != null
    } else {
        _exoPlayer?.playbackState == Player.STATE_READY
    }
    if (!playerReady) {
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB defer addon fallback: player not ready")
        return
    }

    val addonMatch = run {
        // Try each target in priority order so primary language is preferred over secondary.
        for (target in targets) {
            val match = state.addonSubtitles.firstFullSubtitleFor(target)
            if (match != null) {
                Log.d(
                    PlayerRuntimeController.TAG,
                    "AUTO_SUB addon fallback: target=$target matched addon lang=${match.lang} id=${match.id} " +
                            "(addons=${state.addonSubtitles.size}, targets=$targets)"
                )
                return@run match
            }
        }
        null
    }
    if (addonMatch != null) {
        autoSubtitleSelected = true
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB pick addon lang=${addonMatch.lang} id=${addonMatch.id}")
        selectAddonSubtitle(addonMatch)
        maybeRunAutomaticSubtitleSync(addonMatch) // AutoSync hook
    } else {
        Log.d(PlayerRuntimeController.TAG, "AUTO_SUB no addon match for targets=$targets")
    }
}

internal fun PlayerRuntimeController.applySubtitlePreferences(preferred: String, secondary: String?) {
    if (isUserExplicitSubtitleSelection) return
    // On with no preferred language picks subtitles in the audio's language; "none" here must not
    // switch those off again on the next settings emission.
    if (preferred == "none" && _uiState.value.subtitleStyle.mode == SubtitleMode.ON) return
    if (isUsingMpvEngine()) {
        mpvView?.applySubtitleLanguagePreferences(preferred, secondary)
        if (preferred == "none") {
            mpvView?.disableSubtitles()
            _uiState.update {
                it.copy(
                    selectedSubtitleTrackIndex = -1,
                    selectedAddonSubtitle = null
                )
            }
        }
        return
    }

    _exoPlayer?.let { player ->
        val builder = player.trackSelectionParameters.buildUpon()

        if (preferred == "none") {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            builder.setPreferredTextLanguage(null)
        } else {
            val userDisabledSubtitles = autoSubtitleSelected &&
                    _uiState.value.selectedSubtitleTrackIndex == -1 &&
                    _uiState.value.selectedAddonSubtitle == null
            // Suppress ExoPlayer auto-select when forced mode is active —
            // our custom logic handles track selection.
            val style = _uiState.value.subtitleStyle
            val shouldSuppressExoAutoSelect = style.suppressPlayerTextAutoSelect && !autoSubtitleSelected
            // Off never hands text selection back to ExoPlayer: a forced track it wants is
            // selected explicitly, and ExoPlayer left to itself would pick a full one.
            if (!userDisabledSubtitles && !shouldSuppressExoAutoSelect && style.mode != SubtitleMode.OFF) {
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            }
            if (!shouldSuppressExoAutoSelect) {
                builder.setPreferredTextLanguage(preferred)
            }
        }

        // Update forced flag handling: when forced subtitles are disabled,
        // tell ExoPlayer to ignore SELECTION_FLAG_FORCED.
        val useForcedSubtitles = _uiState.value.subtitleStyle.forcedOnlyForMatchingAudio
        val currentFlags = player.trackSelectionParameters.ignoredTextSelectionFlags
        val newFlags = if (!useForcedSubtitles) {
            currentFlags or C.SELECTION_FLAG_FORCED
        } else {
            currentFlags and C.SELECTION_FLAG_FORCED.inv()
        }
        builder.setIgnoredTextSelectionFlags(newFlags)

        player.trackSelectionParameters = builder.build()
    }
}

/**
 * With subtitles remembered as off for this title, still shows a forced narrative track in the
 * audio's language when the stream has one, without remembering it as the user's choice. Drops a
 * forced track picked for a previous audio language that no longer matches.
 */
internal fun PlayerRuntimeController.showForcedNarrativeSubtitleWhileOff() {
    if (hasBurnedInServerSubtitle || !hasScannedTextTracksOnce) return
    val state = _uiState.value
    // "Use forced subtitles" turned off means off really is off.
    if (!state.subtitleStyle.useForcedSubtitles) return
    if (state.selectedAddonSubtitle != null) return
    val audio = selectedAudioTrackForSubtitleMatching(state) ?: return
    val target = selectedAudioLanguageTarget(audio) ?: return
    val index = findBestInternalSubtitleTrackIndex(
        subtitleTracks = state.subtitleTracks,
        targets = listOf(target),
        forcedOnly = true,
        normalOnly = false,
        selectedAudioTrack = audio
    ).takeIf { it >= 0 && state.subtitleTracks.getOrNull(it)?.isForced == true }
    val current = state.selectedSubtitleTrackIndex
    when {
        index != null && index != current -> {
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB off: forced narrative index=$index lang=${state.subtitleTracks[index].language}")
            selectSubtitleTrack(index)
            _uiState.update { it.copy(selectedSubtitleTrackIndex = index) }
        }
        index == null && current >= 0 && state.subtitleTracks.getOrNull(current)?.isForced == true -> {
            Log.d(PlayerRuntimeController.TAG, "AUTO_SUB off: forced track no longer matches the audio")
            disableSubtitles()
            _uiState.update { it.copy(selectedSubtitleTrackIndex = -1) }
        }
    }
}

/**
 * Holds an adaptive stream to the picked height, or lets it adapt again under the data-saver
 * limit for [VideoQualityPolicy.AUTO] (#775). ExoPlayer only: mpv's HLS demuxer picks its
 * variant when the stream opens.
 */
internal fun PlayerRuntimeController.applyVideoQualityChoice(height: Int) {
    val choice = VideoQualityPolicy.effectiveChoice(height, _uiState.value.videoQualityOptions)
    _uiState.update { it.copy(videoQualityChoice = choice) }
    val selector = trackSelector ?: return
    val (minHeight, maxHeight) = VideoQualityPolicy.heightBounds(choice, adaptiveVideoMaxHeightSetting)
    selector.setParameters(
        selector.buildUponParameters()
            .setMinVideoSize(0, minHeight)
            .setMaxVideoSize(Int.MAX_VALUE, maxHeight)
    )
    Log.i(PlayerRuntimeController.TAG, "VIDEO_QUALITY: choice=${if (choice > 0) "${choice}p" else "auto"} cap=$adaptiveVideoMaxHeightSetting")
}
