@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.settings

import com.fetch.tv.core.streams.ranking.StreamRankingRules
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.fetch.tv.data.local.DeviceLocalPlayerPreferences
import com.fetch.tv.data.local.LibassRenderType
import com.fetch.tv.data.local.InternalPlayerEngine
import com.fetch.tv.data.local.Dv7HandlingMode
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.PlayerSettingsGroup
import com.fetch.tv.data.local.SubtitleMode
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.core.player.LastPlaybackDiagnostics
import com.fetch.tv.data.local.FrameRateMatchingMode
import com.fetch.tv.data.local.NextEpisodeThresholdMode
import com.fetch.tv.data.local.StreamAutoPlayMode
import com.fetch.tv.data.local.AudioOutputChannels
import com.fetch.tv.data.local.AutoSkipSegmentType
import com.fetch.tv.data.local.MpvHardwareDecodeMode
import com.fetch.tv.data.local.VodCacheSizeMode
import com.fetch.tv.domain.model.enabledAddons
import com.fetch.tv.domain.repository.AddonRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class PlaybackSettingsViewModel @Inject constructor(
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val addonRepository: AddonRepository,
    private val profileManager: com.fetch.tv.core.profile.ProfileManager
) : ViewModel() {

    val playerSettings: Flow<PlayerSettings> = playerSettingsDataStore.playerSettings
    val transparentLetterbox: Flow<Boolean> = deviceLocalPlayerPreferences.transparentLetterbox
    val lastPlaybackDiagnostics: Flow<LastPlaybackDiagnostics> = playerSettingsDataStore.lastPlaybackDiagnostics
    val installedAddonNames: Flow<List<String>> = addonRepository.getInstalledAddons().map { addons ->
        addons
            .enabledAddons()
            .filter { addon ->
                addon.resources.any { resource ->
                    resource.name.equals("stream", ignoreCase = true)
                }
            }
            .map { it.displayName }
            .distinct()
            .sorted()
    }

    /**
     * Runs a settings write in the ViewModel's scope, so leaving the page mid-write (or a
     * held-key repeat outliving the composition) does not cancel it (#888).
     */
    fun update(block: suspend PlaybackSettingsViewModel.() -> Unit) {
        viewModelScope.launch { block() }
    }

    // The memory-budget setters read the settings and then write: held-key repeats would
    // otherwise interleave and write from a stale read (#888).
    private val memoryBudgetMutex = Mutex()

    suspend fun setPlayerPreference(preference: PlayerPreference) {
        playerSettingsDataStore.setPlayerPreference(preference)
    }

    suspend fun setInternalPlayerEngine(engine: InternalPlayerEngine) {
        playerSettingsDataStore.setInternalPlayerEngine(engine)
    }

    suspend fun setAutoSwitchInternalPlayerOnError(enabled: Boolean) {
        playerSettingsDataStore.setAutoSwitchInternalPlayerOnError(enabled)
    }

    suspend fun setExternalPlayerForwardSubtitles(enabled: Boolean) {
        playerSettingsDataStore.setExternalPlayerForwardSubtitles(enabled)
    }

    suspend fun setExternalPlayerSendSkipSegments(enabled: Boolean) {
        playerSettingsDataStore.setExternalPlayerSendSkipSegments(enabled)
    }

    // Audio settings

    suspend fun setDecoderPriority(priority: Int) {
        playerSettingsDataStore.setDecoderPriority(priority)
    }

    suspend fun setDownmixEnabled(enabled: Boolean) {
        playerSettingsDataStore.setDownmixEnabled(enabled)
    }

    suspend fun setAudioOutputChannels(channels: AudioOutputChannels) {
        playerSettingsDataStore.setAudioOutputChannels(channels)
    }

    suspend fun setMaintainOriginalAudioOnDownmix(enabled: Boolean) {
        playerSettingsDataStore.setMaintainOriginalAudioOnDownmix(enabled)
    }

    suspend fun setTunnelingEnabled(enabled: Boolean) {
        playerSettingsDataStore.setTunnelingEnabled(enabled)
    }

    suspend fun setForceOpticalPassthrough(enabled: Boolean) {
        playerSettingsDataStore.setForceOpticalPassthrough(enabled)
    }

    suspend fun setSkipSilence(enabled: Boolean) {
        playerSettingsDataStore.setSkipSilence(enabled)
    }

    suspend fun setRememberAudioDelayPerDevice(enabled: Boolean) {
        playerSettingsDataStore.setRememberAudioDelayPerDevice(enabled)
    }

    suspend fun setNightModeEnabled(enabled: Boolean) {
        playerSettingsDataStore.setNightModeEnabled(enabled)
    }

    suspend fun setPreferredAudioLanguage(language: String) {
        playerSettingsDataStore.setPreferredAudioLanguage(language, profileManager.currentProfileId())
    }

    suspend fun setSecondaryPreferredAudioLanguage(language: String?) {
        playerSettingsDataStore.setSecondaryPreferredAudioLanguage(language)
    }

    suspend fun setLoadingOverlayEnabled(enabled: Boolean) {
        playerSettingsDataStore.setLoadingOverlayEnabled(enabled)
    }

    suspend fun setShowPlayerLoadingStatus(enabled: Boolean) {
        playerSettingsDataStore.setShowPlayerLoadingStatus(enabled)
    }

    suspend fun setPauseOverlayEnabled(enabled: Boolean) {
        playerSettingsDataStore.setPauseOverlayEnabled(enabled)
    }

    suspend fun setOsdClockEnabled(enabled: Boolean) {
        playerSettingsDataStore.setOsdClockEnabled(enabled)
    }

    suspend fun setSeekThumbnailsEnabled(enabled: Boolean) {
        playerSettingsDataStore.setSeekThumbnailsEnabled(enabled)
    }

    suspend fun setSeekBackSeconds(seconds: Int) {
        playerSettingsDataStore.setSeekBackSeconds(seconds)
    }

    suspend fun setSeekForwardSeconds(seconds: Int) {
        playerSettingsDataStore.setSeekForwardSeconds(seconds)
    }

    suspend fun setSeekFeedbackLingerMs(ms: Int) {
        playerSettingsDataStore.setSeekFeedbackLingerMs(ms)
    }

    suspend fun setPauseOverlayDelaySeconds(seconds: Int) {
        playerSettingsDataStore.setPauseOverlayDelaySeconds(seconds)
    }

    suspend fun setControlsAutoHideSeconds(seconds: Int) {
        playerSettingsDataStore.setControlsAutoHideSeconds(seconds)
    }

    suspend fun setTransparentLetterbox(enabled: Boolean) {
        deviceLocalPlayerPreferences.setTransparentLetterbox(enabled)
    }

    /** A page's "Reset to default" (#900): its rows go back to a new profile's values. */
    suspend fun resetToDefaults(group: PlayerSettingsGroup) {
        playerSettingsDataStore.resetToDefaults(group)
        // The Video page's letterbox row is kept per device rather than per profile.
        if (group == PlayerSettingsGroup.VIDEO) {
            deviceLocalPlayerPreferences.setTransparentLetterbox(DeviceLocalPlayerPreferences.TRANSPARENT_LETTERBOX_DEFAULT)
        }
    }

    suspend fun setSkipIntroEnabled(enabled: Boolean) {
        playerSettingsDataStore.setSkipIntroEnabled(enabled)
    }

    suspend fun setParentalGuideEnabled(enabled: Boolean) {
        playerSettingsDataStore.setParentalGuideEnabled(enabled)
    }

    suspend fun setAutoSkipSegmentTypeEnabled(segmentType: AutoSkipSegmentType, enabled: Boolean) {
        playerSettingsDataStore.setAutoSkipSegmentTypeEnabled(segmentType, enabled)
    }

    suspend fun setFrameRateMatchingMode(mode: FrameRateMatchingMode) {
        playerSettingsDataStore.setFrameRateMatchingMode(mode)
    }

    suspend fun setResolutionMatchingEnabled(enabled: Boolean) {
        playerSettingsDataStore.setResolutionMatchingEnabled(enabled)
    }

    suspend fun setAdaptiveVideoMaxHeight(height: Int) {
        playerSettingsDataStore.setAdaptiveVideoMaxHeight(height)
    }

    suspend fun disableAfrAndResolution() {
        playerSettingsDataStore.setFrameRateMatchingMode(FrameRateMatchingMode.OFF)
        playerSettingsDataStore.setResolutionMatchingEnabled(false)
    }

    suspend fun setMpvHardwareDecodeMode(mode: MpvHardwareDecodeMode) {
        playerSettingsDataStore.setMpvHardwareDecodeMode(mode)
    }

    suspend fun setMpvHi10pGnextSoftwareFallbackEnabled(enabled: Boolean) {
        playerSettingsDataStore.setMpvHi10pGnextSoftwareFallbackEnabled(enabled)
    }


    suspend fun setDv5ToDv81Enabled(enabled: Boolean) {
        playerSettingsDataStore.setDv5ToDv81Enabled(enabled)
    }

    suspend fun setDv7ToDv81PreserveMappingEnabled(enabled: Boolean) {
        playerSettingsDataStore.setDv7ToDv81PreserveMappingEnabled(enabled)
    }

    suspend fun setDv7HandlingMode(mode: Dv7HandlingMode) {
        playerSettingsDataStore.setDv7HandlingMode(mode)
        // The conversion-mode override only applies when handling is Convert to
        // DV8.1. Any other mode clears the override back to None so a stale forced
        // mode can't linger (disabled in UI but still stored).
        if (mode != Dv7HandlingMode.DV81_LIBDOVI) {
            playerSettingsDataStore.setDv7LibdoviModeOverride(-1)
        }
    }

    suspend fun setDv7LibdoviModeOverride(mode: Int) {
        playerSettingsDataStore.setDv7LibdoviModeOverride(mode)
    }

    suspend fun setStripHdr10PlusSei(enabled: Boolean) {
        playerSettingsDataStore.setStripHdr10PlusSei(enabled)
    }

    suspend fun setUseLibass(enabled: Boolean) {
        playerSettingsDataStore.setUseLibass(enabled)
    }

    suspend fun setLibassRenderType(renderType: LibassRenderType) {
        playerSettingsDataStore.setLibassRenderType(renderType)
    }

    suspend fun setSubtitlePreferredLanguage(language: String) {
        playerSettingsDataStore.setSubtitlePreferredLanguage(language, profileManager.currentProfileId())
    }

    suspend fun setSubtitleSecondaryLanguage(language: String?) {
        playerSettingsDataStore.setSubtitleSecondaryLanguage(language)
    }

    suspend fun setSubtitleMode(mode: SubtitleMode) {
        playerSettingsDataStore.setSubtitleMode(mode)
    }

    suspend fun setUseForcedSubtitles(enabled: Boolean) {
        playerSettingsDataStore.setUseForcedSubtitles(enabled)
    }

    suspend fun setSubtitleShowOnlyPreferredLanguages(enabled: Boolean) {
        playerSettingsDataStore.setSubtitleShowOnlyPreferredLanguages(enabled)
    }

    suspend fun setSubtitleStripSdh(enabled: Boolean) {
        playerSettingsDataStore.setSubtitleStripSdh(enabled)
    }

    suspend fun setSubtitleSize(size: Int) {
        playerSettingsDataStore.setSubtitleSize(size)
    }

    suspend fun setSubtitleVerticalOffset(offset: Int) {
        playerSettingsDataStore.setSubtitleVerticalOffset(offset)
    }

    suspend fun setSubtitleBold(bold: Boolean) {
        playerSettingsDataStore.setSubtitleBold(bold)
    }

    suspend fun setSubtitleUseSystemCaptionStyle(enabled: Boolean) {
        playerSettingsDataStore.setSubtitleUseSystemCaptionStyle(enabled)
    }

    suspend fun setSubtitleTextColor(color: Int) {
        playerSettingsDataStore.setSubtitleTextColor(color)
    }

    suspend fun setSubtitleBackgroundColor(color: Int) {
        playerSettingsDataStore.setSubtitleBackgroundColor(color)
    }

    suspend fun setSubtitleOutlineEnabled(enabled: Boolean) {
        playerSettingsDataStore.setSubtitleOutlineEnabled(enabled)
    }

    suspend fun setSubtitleOutlineColor(color: Int) {
        playerSettingsDataStore.setSubtitleOutlineColor(color)
    }

    suspend fun setSubtitleHdrStyleEnabled(enabled: Boolean) {
        playerSettingsDataStore.setSubtitleHdrStyleEnabled(enabled)
    }

    suspend fun setSubtitleHdrTextColor(color: Int) {
        playerSettingsDataStore.setSubtitleHdrTextColor(color)
    }

    suspend fun setSubtitleHdrBrightness(brightness: Int) {
        playerSettingsDataStore.setSubtitleHdrBrightness(brightness)
    }

    // Buffer settings functions

    suspend fun setBufferMinBufferMs(ms: Int) {
        playerSettingsDataStore.setBufferMinBufferMs(ms)
    }

    suspend fun setBufferMaxBufferMs(ms: Int) {
        playerSettingsDataStore.setBufferMaxBufferMs(ms)
    }

    suspend fun setBufferForPlaybackMs(ms: Int) {
        playerSettingsDataStore.setBufferForPlaybackMs(ms)
    }

    suspend fun setBufferForPlaybackAfterRebufferMs(ms: Int) {
        playerSettingsDataStore.setBufferForPlaybackAfterRebufferMs(ms)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun setBufferTargetSizeMb(mb: Int): Unit = memoryBudgetMutex.withLock {
        val current = playerSettings.first()
        if (!current.useParallelConnections || current.fetchPerformanceModeEnabled || current.allowLargeTargetBuffer) {
            playerSettingsDataStore.setBufferTargetSizeMb(mb)
            return@withLock
        }
        val currentChunkMb = Math.ceil(current.parallelChunkSizeKb / 1024.0).toInt()
        val (adjBuffer, adjChunkMb) = MemoryBudget.enforce(
            mb,
            currentChunkMb,
            current.parallelConnectionCount
        )
        if (adjBuffer == mb && adjChunkMb == currentChunkMb) {
            playerSettingsDataStore.setBufferTargetSizeMb(mb)
        } else {
            playerSettingsDataStore.updateMemorySettings(
                targetBufferSizeMb = adjBuffer,
                parallelChunkSizeKb = adjChunkMb * 1024
            )
        }
    }

    suspend fun setBufferBackBufferDurationMs(ms: Int) {
        playerSettingsDataStore.setBufferBackBufferDurationMs(ms)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun resetBufferSettingsToDefaults(): Unit = memoryBudgetMutex.withLock {
        playerSettingsDataStore.resetBufferSettingsToDefaults()
        val current = playerSettings.first()
        if (!current.useParallelConnections || current.fetchPerformanceModeEnabled || current.allowLargeTargetBuffer) return@withLock

        val currentChunkMb = Math.ceil(current.parallelChunkSizeKb / 1024.0).toInt()
        val (adjBuffer, adjChunkMb) = MemoryBudget.enforce(
            MemoryBudget.defaultBufferSizeMb,
            currentChunkMb,
            current.parallelConnectionCount
        )
        if (adjChunkMb != currentChunkMb ||
            adjBuffer != MemoryBudget.defaultBufferSizeMb
        ) {
            playerSettingsDataStore.updateMemorySettings(
                targetBufferSizeMb = adjBuffer,
                parallelChunkSizeKb = adjChunkMb * 1024
            )
        }
    }

    suspend fun resetNetworkSettingsToDefaults() {
        playerSettingsDataStore.resetNetworkSettingsToDefaults()
    }

    suspend fun setVodCacheEnabled(enabled: Boolean) {
        playerSettingsDataStore.setVodCacheEnabled(enabled)
    }
    suspend fun setBufferEngineEnabled(enabled: Boolean) {
        playerSettingsDataStore.setBufferEngineEnabled(enabled)
    }

    suspend fun setParallelNetworkEnabled(enabled: Boolean) {
        playerSettingsDataStore.setParallelNetworkEnabled(enabled)
    }

    suspend fun setAllowLargeTargetBuffer(enabled: Boolean) {
        playerSettingsDataStore.setAllowLargeTargetBuffer(enabled)
    }
    suspend fun setBufferBudgetManaged(enabled: Boolean) {
        playerSettingsDataStore.setBufferBudgetManaged(enabled)
    }
    suspend fun setUseParallelConnections(enabled: Boolean): Unit = memoryBudgetMutex.withLock {
        if (!enabled) {
            playerSettingsDataStore.setUseParallelConnections(false)
            return@withLock
        }
        val current = playerSettings.first()
        if (current.fetchPerformanceModeEnabled || current.allowLargeTargetBuffer) {
            playerSettingsDataStore.setUseParallelConnections(true)
            return@withLock
        }
        val bufferMb = MemoryBudget.effectiveBufferMb(current.bufferSettings.targetBufferSizeMb)
        val currentChunkMb = Math.ceil(current.parallelChunkSizeKb / 1024.0).toInt()
        val (adjBuffer, adjChunkMb) = MemoryBudget.enforce(
            bufferMb,
            currentChunkMb,
            current.parallelConnectionCount
        )
        if (adjBuffer == bufferMb && adjChunkMb == currentChunkMb) {
            playerSettingsDataStore.setUseParallelConnections(true)
        } else {
            playerSettingsDataStore.updateMemorySettings(
                useParallelConnections = true,
                targetBufferSizeMb = if (adjBuffer != bufferMb) adjBuffer else null,
                parallelChunkSizeKb = adjChunkMb * 1024
            )
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun setParallelConnectionCount(count: Int): Unit = memoryBudgetMutex.withLock {
        val current = playerSettings.first()
        if (current.fetchPerformanceModeEnabled || current.allowLargeTargetBuffer) {
            playerSettingsDataStore.setParallelConnectionCount(count)
            return@withLock
        }
        if (count <= current.parallelConnectionCount) {
            playerSettingsDataStore.setParallelConnectionCount(count)
        } else {
            val bufferMb = MemoryBudget.effectiveBufferMb(current.bufferSettings.targetBufferSizeMb)
            val maxChunk = MemoryBudget.maxChunkMb(bufferMb, count)
            val currentChunkMb = Math.ceil(current.parallelChunkSizeKb / 1024.0).toInt()
            val newChunkMb = currentChunkMb.coerceAtMost(maxChunk)
            if (newChunkMb == currentChunkMb) {
                playerSettingsDataStore.setParallelConnectionCount(count)
            } else {
                playerSettingsDataStore.updateMemorySettings(
                    parallelConnectionCount = count,
                    parallelChunkSizeKb = newChunkMb * 1024
                )
            }
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun setParallelChunkSizeKb(kb: Int): Unit = memoryBudgetMutex.withLock {
        val current = playerSettings.first()
        if (current.fetchPerformanceModeEnabled || current.allowLargeTargetBuffer) {
            playerSettingsDataStore.setParallelChunkSizeKb(kb)
            return@withLock
        }
        val bufferMb = MemoryBudget.effectiveBufferMb(current.bufferSettings.targetBufferSizeMb)
        val maxChunk = MemoryBudget.maxChunkMb(bufferMb, current.parallelConnectionCount)
        val clampedChunkKb = kb.coerceAtMost(maxChunk * 1024)
        playerSettingsDataStore.setParallelChunkSizeKb(clampedChunkKb)
    }

    suspend fun setStreamAutoPlayMode(mode: StreamAutoPlayMode) {
        playerSettingsDataStore.setStreamAutoPlayMode(mode)
    }

    suspend fun setStreamRankingRules(rules: StreamRankingRules) {
        playerSettingsDataStore.setStreamRankingRules(rules)
    }

    suspend fun setStreamAutoPlaySelectedAddons(addons: Set<String>) {
        playerSettingsDataStore.setStreamAutoPlaySelectedAddons(addons)
    }

    suspend fun setStreamAutoPlayRegex(regex: String) {
        playerSettingsDataStore.setStreamAutoPlayRegex(regex)
    }

    suspend fun setPostPlayRecommendationsEnabled(enabled: Boolean) {
        playerSettingsDataStore.setPostPlayRecommendationsEnabled(enabled)
    }

    suspend fun setPostPlayMovieThresholdPercent(percent: Int) {
        playerSettingsDataStore.setPostPlayMovieThresholdPercent(percent)
    }

    suspend fun setStreamAutoPlayNextEpisodeEnabled(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayNextEpisodeEnabled(enabled, profileManager.currentProfileId())
    }

    suspend fun setStreamAutoPlayNextEpisodeFallbackEnabled(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayNextEpisodeFallbackEnabled(enabled)
    }

    suspend fun setStreamAutoPlayPreferBingeGroupForNextEpisode(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayPreferBingeGroupForNextEpisode(enabled)
    }

    suspend fun setStreamAutoPlayReuseBingeGroup(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayReuseBingeGroup(enabled)
    }

    suspend fun setStreamAutoPlayTimeoutSeconds(seconds: Int) {
        playerSettingsDataStore.setStreamAutoPlayTimeoutSeconds(seconds)
    }

    suspend fun setPreloadNextEpisodeSources(enabled: Boolean) {
        playerSettingsDataStore.setPreloadNextEpisodeSources(enabled)
    }

    suspend fun setStillWatchingEnabled(enabled: Boolean) {
        playerSettingsDataStore.setStillWatchingEnabled(enabled)
    }

    suspend fun setAutoPlayCountdownSeconds(seconds: Int) {
        playerSettingsDataStore.setAutoPlayCountdownSeconds(seconds)
    }

    suspend fun setStillWatchingEpisodeThreshold(threshold: Int) {
        playerSettingsDataStore.setStillWatchingEpisodeThreshold(threshold)
    }

    suspend fun setNextEpisodeThresholdMode(mode: NextEpisodeThresholdMode) {
        playerSettingsDataStore.setNextEpisodeThresholdMode(mode)
    }

    suspend fun setNextEpisodeThresholdPercent(percent: Float) {
        playerSettingsDataStore.setNextEpisodeThresholdPercent(percent)
    }

    suspend fun setNextEpisodeThresholdMinutesBeforeEnd(minutes: Float) {
        playerSettingsDataStore.setNextEpisodeThresholdMinutesBeforeEnd(minutes)
    }

    suspend fun setStreamReuseLastLinkEnabled(enabled: Boolean) {
        playerSettingsDataStore.setStreamReuseLastLinkEnabled(enabled)
    }

    suspend fun setBestMatchPreviewEnabled(enabled: Boolean) {
        playerSettingsDataStore.setBestMatchPreviewEnabled(enabled)
    }

    suspend fun setReadyCheckEnabled(enabled: Boolean) {
        playerSettingsDataStore.setReadyCheckEnabled(enabled)
    }

    suspend fun setStreamAutoPlayStartEarly(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayStartEarly(enabled)
    }

    suspend fun setStreamAutoPlayNextSourceOnFailure(enabled: Boolean) {
        playerSettingsDataStore.setStreamAutoPlayNextSourceOnFailure(enabled)
    }

    suspend fun setStreamReuseLastLinkCacheHours(hours: Int) {
        playerSettingsDataStore.setStreamReuseLastLinkCacheHours(hours)
    }

    suspend fun setVodCacheSizeMode(mode: VodCacheSizeMode) {
        playerSettingsDataStore.setVodCacheSizeMode(mode)
    }

    suspend fun setVodCacheSizeMb(mb: Int) {
        playerSettingsDataStore.setVodCacheSizeMb(mb)
    }

    suspend fun setFetchPerformanceModeEnabled(enabled: Boolean) {
        playerSettingsDataStore.setFetchPerformanceModeEnabled(enabled)
    }
}
