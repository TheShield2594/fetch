package com.fetch.tv.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.runtime.AppRestarter
import com.fetch.tv.data.local.ContinueWatchingEnrichmentCache
import com.fetch.tv.data.local.AddonTimeoutPreferences
import com.fetch.tv.data.local.DeviceLocalPlayerPreferences
import com.fetch.tv.data.local.ImagePerformancePreferences
import com.fetch.tv.data.local.LayoutPreferenceDataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AdvancedSettingsUiState(
    val fastHorizontalNavigationEnabled: Boolean = false,
    val smoothBringIntoViewEnabled: Boolean = true,
    val playerStatsHudEnabled: Boolean = false,
    val rgb565Enabled: Boolean = true,
    val hardwareBitmapsEnabled: Boolean = false,
    val addonTimeoutSeconds: Int = AddonTimeoutPreferences.DEFAULT_TIMEOUT_SECONDS,
    val skipSlowAddons: Boolean = false,
    /** Kept here rather than in the row, so the "cleared" line survives scrolling away (#888). */
    val continueWatchingCacheCleared: Boolean = false
)

/** Where the stream speed test is: a flag for each step, not display text (#888). */
enum class StreamSpeedTestPhase {
    IDLE, BASELINE, PARALLEL_1, PARALLEL_4, PARALLEL_8, PARALLEL_16, DONE, ERROR;

    val isRunning: Boolean get() = this != IDLE && this != DONE && this != ERROR
}

data class StreamSpeedTestState(
    val phase: StreamSpeedTestPhase = StreamSpeedTestPhase.IDLE,
    val baselineMbps: Double? = null,
    val parallel1Mbps: Double? = null,
    val parallel4Mbps: Double? = null,
    val parallel8Mbps: Double? = null,
    val parallel16Mbps: Double? = null,
    /** The baseline read nothing: the server could not be reached. */
    val connectionFailed: Boolean = false,
    val errorMessage: String? = null
)

sealed class AdvancedSettingsEvent {
    data class SetFastHorizontalNavigationEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetSmoothBringIntoViewEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetPlayerStatsHudEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetRgb565Enabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetHardwareBitmapsEnabled(val enabled: Boolean) : AdvancedSettingsEvent()
    data class SetAddonTimeoutSeconds(val seconds: Int) : AdvancedSettingsEvent()
    data class SetSkipSlowAddons(val enabled: Boolean) : AdvancedSettingsEvent()
}

@HiltViewModel
class AdvancedSettingsViewModel @Inject constructor(
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val deviceLocalPlayerPreferences: DeviceLocalPlayerPreferences,
    private val imagePerformancePreferences: ImagePerformancePreferences,
    private val addonTimeoutPreferences: AddonTimeoutPreferences,
    private val appRestarter: AppRestarter,
    private val profileManager: ProfileManager,
    private val continueWatchingEnrichmentCache: ContinueWatchingEnrichmentCache
) : ViewModel() {
    private val _uiState = MutableStateFlow(AdvancedSettingsUiState())
    val uiState: StateFlow<AdvancedSettingsUiState> = _uiState.asStateFlow()

    // Kept here, not in the page's composition, so switching settings tab does not cancel it (#888).
    private val _streamSpeedTest = MutableStateFlow(StreamSpeedTestState())
    val streamSpeedTest: StateFlow<StreamSpeedTestState> = _streamSpeedTest.asStateFlow()
    private var streamSpeedTestJob: Job? = null

    init {
        _uiState.update {
            it.copy(
                rgb565Enabled = imagePerformancePreferences.rgb565Enabled,
                hardwareBitmapsEnabled = imagePerformancePreferences.hardwareBitmapsEnabled
            )
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.fastHorizontalNavigationEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(fastHorizontalNavigationEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            layoutPreferenceDataStore.smoothBringIntoViewEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(smoothBringIntoViewEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            deviceLocalPlayerPreferences.playerStatsHudEnabled.collectLatest { enabled ->
                _uiState.update { it.copy(playerStatsHudEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            addonTimeoutPreferences.timeoutSeconds.collectLatest { seconds ->
                _uiState.update { it.copy(addonTimeoutSeconds = seconds) }
            }
        }
        viewModelScope.launch {
            addonTimeoutPreferences.skipSlowAddons.collectLatest { enabled ->
                _uiState.update { it.copy(skipSlowAddons = enabled) }
            }
        }
    }

    fun onEvent(event: AdvancedSettingsEvent) {
        when (event) {
            is AdvancedSettingsEvent.SetFastHorizontalNavigationEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setFastHorizontalNavigationEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetSmoothBringIntoViewEnabled -> {
                viewModelScope.launch {
                    layoutPreferenceDataStore.setSmoothBringIntoViewEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetPlayerStatsHudEnabled -> {
                viewModelScope.launch {
                    deviceLocalPlayerPreferences.setPlayerStatsHudEnabled(event.enabled)
                }
            }
            is AdvancedSettingsEvent.SetRgb565Enabled -> {
                if (imagePerformancePreferences.setRgb565Enabled(event.enabled)) {
                    _uiState.update { it.copy(rgb565Enabled = event.enabled) }
                    appRestarter.restart()
                }
            }
            is AdvancedSettingsEvent.SetHardwareBitmapsEnabled -> {
                if (imagePerformancePreferences.setHardwareBitmapsEnabled(event.enabled)) {
                    _uiState.update { it.copy(hardwareBitmapsEnabled = event.enabled) }
                    appRestarter.restart()
                }
            }
            is AdvancedSettingsEvent.SetAddonTimeoutSeconds -> {
                addonTimeoutPreferences.setTimeoutSeconds(event.seconds)
            }
            is AdvancedSettingsEvent.SetSkipSlowAddons -> {
                addonTimeoutPreferences.setSkipSlowAddons(event.enabled)
            }
        }
    }

    val startupSplashEnabled: StateFlow<Boolean> = profileManager.startupSplashEnabled
    val confirmExitEnabled: StateFlow<Boolean> = profileManager.confirmExitEnabled

    fun setStartupSplashEnabled(enabled: Boolean) {
        viewModelScope.launch { profileManager.setStartupSplashEnabled(enabled) }
    }

    fun setConfirmExitEnabled(enabled: Boolean) {
        viewModelScope.launch { profileManager.setConfirmExitEnabled(enabled) }
    }

    /** Clears the active profile's Continue Watching artwork and metadata cache. */
    fun clearContinueWatchingCache() {
        viewModelScope.launch {
            continueWatchingEnrichmentCache.clearAll(profileManager.currentProfileId())
            _uiState.update { it.copy(continueWatchingCacheCleared = true) }
        }
    }

    /** Measures [url] alone and then over 1, 4, 8 and 16 parallel connections. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun runStreamSpeedTest(url: String, headers: Map<String, String>) {
        if (streamSpeedTestJob?.isActive == true) return
        _streamSpeedTest.value = StreamSpeedTestState(phase = StreamSpeedTestPhase.BASELINE)
        streamSpeedTestJob = viewModelScope.launch {
            val tester = com.fetch.tv.core.network.StreamSpeedTester
            try {
                val baseline = tester.runBaselineTest(url, headers)
                _streamSpeedTest.update { it.copy(baselineMbps = baseline) }
                if (baseline <= 0.0) {
                    _streamSpeedTest.update { it.copy(phase = StreamSpeedTestPhase.ERROR, connectionFailed = true) }
                    return@launch
                }
                val chunkBytes = com.fetch.tv.data.local.PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB.toLong() * 1024L
                suspend fun measure(connections: Int): Double =
                    tester.runParallelChunkTest(url, headers, chunkSizeBytes = chunkBytes, parallelConnections = connections).mbps

                _streamSpeedTest.update { it.copy(phase = StreamSpeedTestPhase.PARALLEL_1) }
                val p1 = measure(1)
                _streamSpeedTest.update { it.copy(parallel1Mbps = p1, phase = StreamSpeedTestPhase.PARALLEL_4) }
                val p4 = measure(4)
                _streamSpeedTest.update { it.copy(parallel4Mbps = p4, phase = StreamSpeedTestPhase.PARALLEL_8) }
                val p8 = measure(8)
                _streamSpeedTest.update { it.copy(parallel8Mbps = p8, phase = StreamSpeedTestPhase.PARALLEL_16) }
                val p16 = measure(16)
                _streamSpeedTest.update { it.copy(parallel16Mbps = p16, phase = StreamSpeedTestPhase.DONE) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _streamSpeedTest.update { it.copy(phase = StreamSpeedTestPhase.ERROR, errorMessage = e.localizedMessage) }
            }
        }
    }
}
