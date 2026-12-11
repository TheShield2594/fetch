package com.fetch.tv.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.local.YouTubeAuthDataStore
import com.fetch.tv.data.local.YouTubeAuthState
import com.fetch.tv.data.local.YouTubeSettingsDataStore
import com.fetch.tv.data.youtube.SponsorBlockCategory
import com.fetch.tv.data.youtube.SponsorBlockMode
import com.fetch.tv.data.youtube.YouTubeAccount
import com.fetch.tv.data.youtube.YouTubeFeedFilter
import com.fetch.tv.data.youtube.YouTubeService
import com.fetch.tv.data.youtube.YouTubeTokenPollResult
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class YouTubeConnectionMode {
    SIGNED_OUT,
    AWAITING_APPROVAL,
    SIGNED_IN
}

data class YouTubeSettingsUiState(
    val mode: YouTubeConnectionMode = YouTubeConnectionMode.SIGNED_OUT,
    val accountName: String? = null,
    val accountHandle: String? = null,
    val userCode: String? = null,
    val verificationUrl: String? = null,
    val codeExpiresAtMillis: Long? = null,
    val pollIntervalSeconds: Int = 5,
    val isLoading: Boolean = false,
    val isPolling: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val accounts: List<YouTubeAccount> = emptyList(),
    val isLoadingAccounts: Boolean = false,
    val selectedPageId: String? = null,
    val sponsorBlockEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_ENABLED,
    val watchHistoryEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_WATCH_HISTORY_ENABLED,
    val autoplayEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_AUTOPLAY_ENABLED,
    val feedFilter: YouTubeFeedFilter = YouTubeSettingsDataStore.DEFAULT_FEED_FILTER,
    val maxVideoHeight: Int = YouTubeSettingsDataStore.DEFAULT_MAX_VIDEO_HEIGHT,
    val sponsorBlockModes: Map<SponsorBlockCategory, SponsorBlockMode> = YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_MODES,
    val deArrowEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_DEARROW_ENABLED,
    val returnDislikeEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_RETURN_DISLIKE_ENABLED,
    val homeRowEnabled: Boolean = YouTubeSettingsDataStore.DEFAULT_HOME_ROW_ENABLED
)

/** Failed polls in a row (not counting network blips between good ones) before sign-in gives up. */
private const val MAX_POLL_FAILURES = 5

@HiltViewModel
class YouTubeSettingsViewModel @Inject constructor(
    private val youTubeService: YouTubeService,
    private val authDataStore: YouTubeAuthDataStore,
    private val settingsDataStore: YouTubeSettingsDataStore,
    @ApplicationContext private val context: Context
) : ViewModel() {
    private val _uiState = MutableStateFlow(YouTubeSettingsUiState())
    val uiState: StateFlow<YouTubeSettingsUiState> = _uiState.asStateFlow()

    /** Fires once each time a sign-in completes, so the screen can close its dialog. */
    private val _signedIn = MutableStateFlow(0)
    val signedIn: StateFlow<Int> = _signedIn.asStateFlow()

    private var connectJob: Job? = null
    private var pollJob: Job? = null

    init {
        viewModelScope.launch {
            authDataStore.state.collectLatest(::applyAuthState)
        }
        viewModelScope.launch {
            combine(
                settingsDataStore.sponsorBlockEnabled,
                settingsDataStore.watchHistoryEnabled,
                settingsDataStore.autoplayEnabled,
                ::Triple
            ).collectLatest { (sponsorBlock, history, autoplay) ->
                _uiState.update {
                    it.copy(sponsorBlockEnabled = sponsorBlock, watchHistoryEnabled = history, autoplayEnabled = autoplay)
                }
            }
        }
        viewModelScope.launch {
            settingsDataStore.feedFilter.collectLatest { filter -> _uiState.update { it.copy(feedFilter = filter) } }
        }
        viewModelScope.launch {
            settingsDataStore.maxVideoHeight.collectLatest { height -> _uiState.update { it.copy(maxVideoHeight = height) } }
        }
        viewModelScope.launch {
            settingsDataStore.sponsorBlockModes.collectLatest { modes -> _uiState.update { it.copy(sponsorBlockModes = modes) } }
        }
        viewModelScope.launch {
            combine(
                settingsDataStore.deArrowEnabled,
                settingsDataStore.returnDislikeEnabled,
                settingsDataStore.homeRowEnabled,
                ::Triple
            ).collectLatest { (deArrow, returnDislike, homeRow) ->
                _uiState.update {
                    it.copy(deArrowEnabled = deArrow, returnDislikeEnabled = returnDislike, homeRowEnabled = homeRow)
                }
            }
        }
    }

    /** Steps the quality cap up, wrapping from the highest back to the lowest. */
    fun onQualityClick() {
        viewModelScope.launch { settingsDataStore.stepMaxVideoHeight(::nextVideoHeight) }
    }

    /** Steps [category] through skip, ask, show on the seek bar, and off. */
    fun onSponsorBlockModeClick(category: SponsorBlockCategory) {
        viewModelScope.launch { settingsDataStore.stepSponsorBlockMode(category, ::nextSponsorBlockMode) }
    }

    fun onDeArrowToggle() {
        viewModelScope.launch { settingsDataStore.setDeArrowEnabled(!_uiState.value.deArrowEnabled) }
    }

    fun onReturnDislikeToggle() {
        viewModelScope.launch { settingsDataStore.setReturnDislikeEnabled(!_uiState.value.returnDislikeEnabled) }
    }

    fun onHomeRowToggle() {
        viewModelScope.launch { settingsDataStore.setHomeRowEnabled(!_uiState.value.homeRowEnabled) }
    }

    fun onShowShortsToggle() {
        viewModelScope.launch { settingsDataStore.setShowShorts(!_uiState.value.feedFilter.showShorts) }
    }

    fun onShowLiveToggle() {
        viewModelScope.launch { settingsDataStore.setShowLive(!_uiState.value.feedFilter.showLive) }
    }

    fun onHideWatchedToggle() {
        viewModelScope.launch { settingsDataStore.setHideWatched(!_uiState.value.feedFilter.hideWatched) }
    }

    fun onSponsorBlockToggle() {
        viewModelScope.launch { settingsDataStore.setSponsorBlockEnabled(!_uiState.value.sponsorBlockEnabled) }
    }

    fun onAutoplayToggle() {
        viewModelScope.launch { settingsDataStore.setAutoplayEnabled(!_uiState.value.autoplayEnabled) }
    }

    fun onWatchHistoryToggle() {
        viewModelScope.launch { settingsDataStore.setWatchHistoryEnabled(!_uiState.value.watchHistoryEnabled) }
    }

    /** Lists the account's channels for the picker. */
    fun loadAccounts() {
        if (_uiState.value.isLoadingAccounts) return
        _uiState.update { it.copy(isLoadingAccounts = true) }
        viewModelScope.launch {
            val accounts = runSuspendCatching { youTubeService.listAccounts() }.getOrDefault(emptyList())
            _uiState.update { it.copy(accounts = accounts, isLoadingAccounts = false) }
        }
    }

    fun onAccountSelected(account: YouTubeAccount) {
        viewModelScope.launch { youTubeService.selectAccount(account) }
    }

    fun onSignInClick() {
        if (connectJob?.isActive == true || _uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }
        connectJob = viewModelScope.launch {
            try {
                val result = youTubeService.startDeviceAuth()
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        errorMessage = if (result.isFailure) context.getString(R.string.youtube_error_start_failed) else null
                    )
                }
            } finally {
                connectJob = null
                _uiState.update { if (it.isLoading) it.copy(isLoading = false) else it }
            }
        }
    }

    fun onRetryPolling() = startPollingIfNeeded(force = true)

    fun onCancelSignIn() {
        connectJob?.cancel()
        connectJob = null
        pollJob?.cancel()
        pollJob = null
        viewModelScope.launch {
            youTubeService.cancelDeviceAuth()
            _uiState.update {
                it.copy(isLoading = false, isPolling = false, statusMessage = null, errorMessage = null)
            }
        }
    }

    fun onSignOutClick() {
        pollJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                youTubeService.signOut()
                _uiState.update { it.copy(statusMessage = context.getString(R.string.youtube_signed_out_status)) }
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun applyAuthState(state: YouTubeAuthState) {
        val mode = when {
            state.isSignedIn -> YouTubeConnectionMode.SIGNED_IN
            !state.deviceCode.isNullOrBlank() -> YouTubeConnectionMode.AWAITING_APPROVAL
            else -> YouTubeConnectionMode.SIGNED_OUT
        }
        _uiState.update {
            it.copy(
                mode = mode,
                accountName = state.accountName,
                accountHandle = state.accountHandle,
                selectedPageId = state.pageId,
                userCode = state.userCode,
                verificationUrl = state.verificationUrl,
                codeExpiresAtMillis = state.deviceCodeExpiresAt,
                pollIntervalSeconds = state.pollInterval ?: 5,
                isPolling = if (mode == YouTubeConnectionMode.AWAITING_APPROVAL) it.isPolling else false
            )
        }
        // The poll loop ends itself once the code is used up, so it can report why.
        if (mode == YouTubeConnectionMode.AWAITING_APPROVAL) startPollingIfNeeded(force = false)
        if (mode == YouTubeConnectionMode.SIGNED_IN && state.accountName.isNullOrBlank()) {
            viewModelScope.launch { youTubeService.refreshAccount() }
        }
    }

    private fun startPollingIfNeeded(force: Boolean) {
        if (pollJob?.isActive == true && !force) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isPolling = true,
                    errorMessage = null,
                    statusMessage = context.getString(R.string.youtube_waiting_approval)
                )
            }
            var failures = 0
            while (true) {
                val expiresAt = _uiState.value.codeExpiresAtMillis
                if (expiresAt != null && System.currentTimeMillis() >= expiresAt) {
                    youTubeService.cancelDeviceAuth()
                    stopPolling(error = context.getString(R.string.youtube_error_code_expired))
                    break
                }
                delay(_uiState.value.pollIntervalSeconds.coerceAtLeast(1) * 1000L)
                val poll = youTubeService.pollDeviceToken()
                if (poll !is YouTubeTokenPollResult.Failed) failures = 0
                when (poll) {
                    YouTubeTokenPollResult.Pending -> Unit
                    is YouTubeTokenPollResult.SlowDown -> _uiState.update {
                        it.copy(pollIntervalSeconds = poll.intervalSeconds)
                    }
                    YouTubeTokenPollResult.Expired -> {
                        stopPolling(error = context.getString(R.string.youtube_error_code_expired))
                        break
                    }
                    YouTubeTokenPollResult.Denied -> {
                        stopPolling(error = context.getString(R.string.youtube_error_denied))
                        break
                    }
                    is YouTubeTokenPollResult.Failed -> {
                        // A network blip while waiting: the code is still good, so keep polling.
                        // Only a run of failures (Google itself refusing) ends it.
                        failures++
                        if (failures >= MAX_POLL_FAILURES) {
                            stopPolling(error = poll.reason)
                            break
                        }
                    }
                    is YouTubeTokenPollResult.Approved -> {
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                errorMessage = null,
                                statusMessage = context.getString(
                                    R.string.youtube_signed_in_as,
                                    poll.accountName ?: context.getString(R.string.youtube_account_fallback)
                                )
                            )
                        }
                        _signedIn.update { it + 1 }
                        break
                    }
                }
            }
        }
    }

    private fun stopPolling(error: String) {
        _uiState.update { it.copy(isPolling = false, statusMessage = null, errorMessage = error) }
    }
}

internal fun nextVideoHeight(current: Int): Int {
    val options = YouTubeSettingsDataStore.VIDEO_HEIGHT_OPTIONS
    val index = options.indexOf(current)
    return options[(index + 1).mod(options.size)]
}

internal fun nextSponsorBlockMode(current: SponsorBlockMode): SponsorBlockMode =
    SponsorBlockMode.entries[(current.ordinal + 1) % SponsorBlockMode.entries.size]
