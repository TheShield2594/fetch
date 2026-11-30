@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.util.Log
import androidx.media3.exoplayer.SeekParameters
import com.fetch.tv.domain.model.WatchProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update

/**
 * The progress to resume from, given [chosen] (the newest one, as before) and this device's own
 * (#937). When [chosen] came from elsewhere and this device saved a position far from it, the
 * answer given earlier this session decides; otherwise playback opens at [chosen] and a prompt
 * offers this device's position.
 */
internal suspend fun PlayerRuntimeController.resolveResumeChoice(
    chosen: WatchProgress,
    fromMediaServer: Boolean,
    season: Int?,
    episode: Int?
): WatchProgress {
    val origin = if (fromMediaServer) ResumeOrigin.MEDIA_SERVER else ResumeConflictPolicy.originOf(chosen.source)
    origin ?: return chosen
    val progressContentId = contentId ?: return chosen
    val device = try {
        watchProgressRepository.getDeviceProgress(progressContentId, season, episode, profileId).firstOrNull()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
    val prompt = ResumeConflictPolicy.prompt(device, chosen, origin) ?: return chosen
    val key = ResumeChoiceMemory.key(profileId, progressContentId, season, episode)
    resumeChoiceKey = key
    resumeChoiceDeviceProgress = device
    return when (ResumeChoiceMemory.get(key)) {
        true -> device ?: chosen
        false -> chosen
        null -> {
            Log.i(
                PlayerRuntimeController.TAG,
                "RESUME_CHOICE: device=${prompt.devicePositionMs} other=${prompt.otherPositionMs} origin=${prompt.otherOrigin}"
            )
            _uiState.update { it.copy(resumeChoice = prompt) }
            chosen
        }
    }
}

/** Clears the prompt before another title's progress is read. */
internal fun PlayerRuntimeController.resetResumeChoice() {
    resumeChoiceKey = null
    resumeChoiceDeviceProgress = null
    _uiState.update { it.copy(resumeChoice = null) }
}

/**
 * The viewer's answer to the resume prompt: [useThisDevice] true moves to this device's position,
 * false keeps the synced one, null dismisses without an answer (asked again next time).
 */
internal fun PlayerRuntimeController.chooseResumePosition(useThisDevice: Boolean?) {
    val prompt = _uiState.value.resumeChoice ?: return
    _uiState.update { it.copy(resumeChoice = null) }
    if (useThisDevice == null) return
    resumeChoiceKey?.let { ResumeChoiceMemory.remember(it, useThisDevice) }
    if (!useThisDevice) return
    val device = resumeChoiceDeviceProgress
    // Not applied yet (the player is still opening): resume from this device's progress instead.
    if (pendingResumeProgress != null && device != null) {
        pendingResumeProgress = device
        return
    }
    if (isLiveSeekBlocked()) return
    val origin = currentPlaybackPositionMs()?.coerceAtLeast(0L) ?: 0L
    val target = prompt.devicePositionMs
    seekPlaybackTo(target, SeekParameters.EXACT)
    updatePlaybackTimeline(currentPosition = target)
    updateSeekFeedback(originMs = origin, targetMs = target, committed = true)
    scheduleProgressSyncAfterSeek()
}
