package com.fetch.tv.ui.screens.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.R
import com.fetch.tv.data.local.TraktAuthDataStore
import com.fetch.tv.data.local.TraktAuthState
import com.fetch.tv.data.local.TraktSettingsDataStore
import com.fetch.tv.data.local.MoreLikeThisSourcePreference
import com.fetch.tv.data.repository.TraktAuthService
import com.fetch.tv.data.repository.TraktProgressService
import com.fetch.tv.data.repository.TraktTokenPollResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Network errors in a row (between good polls) before Trakt sign-in stops waiting. */
private const val MAX_POLL_NETWORK_FAILURES = 5

/**
 * How many expired codes in a row the open sign-in dialog replaces on its own (#952). Trakt's
 * codes last about ten minutes, so this keeps a dialog left open usable for about half an hour
 * without asking Trakt for codes forever on a screen nobody is looking at.
 */
internal const val MAX_AUTO_CODE_RENEWALS = 3

enum class TraktConnectionMode {
    DISCONNECTED,
    AWAITING_APPROVAL,
    CONNECTED
}

data class TraktUiState(
    val mode: TraktConnectionMode = TraktConnectionMode.DISCONNECTED,
    val credentialsConfigured: Boolean = true,
    val isLoading: Boolean = false,
    val isStatsLoading: Boolean = false,
    val isPolling: Boolean = false,
    val username: String? = null,
    /** Trakt rejected the grant; [username] names the account to reconnect. */
    val reconnectRequired: Boolean = false,
    val tokenExpiresAtMillis: Long? = null,
    val deviceUserCode: String? = null,
    val verificationUrl: String? = null,
    val pollIntervalSeconds: Int = 5,
    val deviceCodeExpiresAtMillis: Long? = null,
    val continueWatchingDaysCap: Int = TraktSettingsDataStore.DEFAULT_CONTINUE_WATCHING_DAYS_CAP,
    val showMetaComments: Boolean = TraktSettingsDataStore.DEFAULT_SHOW_META_COMMENTS,
    val connectedStats: TraktProgressService.TraktCachedStats? = null,
    /** When Fetch last fetched this account's numbers from Trakt (#900). */
    val lastSyncedAtMillis: Long? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val moreLikeThisSource: MoreLikeThisSourcePreference = TraktSettingsDataStore.DEFAULT_MORE_LIKE_THIS_SOURCE
)

@HiltViewModel
class TraktViewModel @Inject constructor(
    private val traktAuthService: TraktAuthService,
    private val traktAuthDataStore: TraktAuthDataStore,
    private val traktProgressService: TraktProgressService,
    private val traktSettingsDataStore: TraktSettingsDataStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context
) : ViewModel() {
    private val _uiState = MutableStateFlow(TraktUiState())
    val uiState: StateFlow<TraktUiState> = _uiState.asStateFlow()

    private var connectJob: Job? = null
    private var pollJob: Job? = null
    private var lastMode: TraktConnectionMode? = null
    private var lastAutoSyncAtMs: Long = 0L
    private var signInDialogVisible = false
    private var autoCodeRenewals = 0

    init {
        _uiState.update {
            it.copy(credentialsConfigured = traktAuthService.hasRequiredCredentials())
        }
        observeSettings()
        observeAuthState()
    }

    fun onContinueWatchingDaysCapSelected(days: Int) {
        viewModelScope.launch {
            traktSettingsDataStore.setContinueWatchingDaysCap(days)
            traktProgressService.refreshNow()
            // The row shows the new value; a status line here would surface later, stale, in the
            // account dialog (#888).
            _uiState.update { it.copy(continueWatchingDaysCap = days) }
        }
    }

    fun onShowMetaCommentsChanged(enabled: Boolean) {
        viewModelScope.launch {
            traktSettingsDataStore.setShowMetaComments(enabled)
            _uiState.update { it.copy(showMetaComments = enabled) }
        }
    }

    fun onMoreLikeThisSourceSelected(source: MoreLikeThisSourcePreference) {
        viewModelScope.launch {
            traktSettingsDataStore.setMoreLikeThisSource(source)
            _uiState.update { it.copy(moreLikeThisSource = source) }
        }
    }

    fun onConnectClick() {
        if (!traktAuthService.hasRequiredCredentials()) {
            _uiState.update {
                it.copy(
                    errorMessage = context.getString(R.string.trakt_missing_credentials),
                    credentialsConfigured = false
                )
            }
            return
        }

        // Guard against rapid re-entry — each double-tap would otherwise fire a
        // fresh /oauth/device/code request and can trip Trakt's rate limiter (#1197).
        // Flip isLoading synchronously here, before the launch, so two main-thread
        // clicks can't both observe isLoading == false and start parallel
        // coroutines (thanks Copilot).
        if (connectJob?.isActive == true || _uiState.value.isLoading) return
        _uiState.update { it.copy(isLoading = true, errorMessage = null, statusMessage = null) }

        connectJob = viewModelScope.launch {
            try {
                val result = traktAuthService.startDeviceAuth()
                _uiState.update { state ->
                    if (result.isSuccess) {
                        state.copy(
                            isLoading = false,
                            statusMessage = context.getString(R.string.trakt_status_enter_activation_code)
                        )
                    } else {
                        state.copy(
                            isLoading = false,
                            errorMessage = result.exceptionOrNull()?.message
                                ?: context.getString(R.string.trakt_error_failed_start)
                        )
                    }
                }
            } finally {
                connectJob = null
                _uiState.update { state ->
                    if (state.isLoading) state.copy(isLoading = false) else state
                }
            }
        }
    }

    /**
     * Whether the Trakt sign-in dialog is on screen. Only while it is does an expired code get
     * replaced on its own (#952): with the dialog closed, a fresh code would be asked for in the
     * background for nobody to type.
     */
    fun onSignInDialogVisible(visible: Boolean) {
        signInDialogVisible = visible
        if (!visible) autoCodeRenewals = 0
    }

    /**
     * Replaces an expired device code with a new one while the dialog shows it. Answers whether
     * it did; when it didn't, the caller reports the expiry as before.
     */
    private suspend fun renewExpiredCode(): Boolean {
        if (!signInDialogVisible || autoCodeRenewals >= MAX_AUTO_CODE_RENEWALS) return false
        // A Connect pressed in the dialog is already fetching a code: let it, rather than clearing
        // the flow it is about to save.
        if (connectJob?.isActive == true) return true
        autoCodeRenewals++
        // Held as loading while it runs, so Connect in the dialog can't start a second request
        // whose code a failed renewal would then clear.
        _uiState.update { it.copy(isLoading = true) }
        val result = try {
            // Cleared first: startDeviceAuth reuses a stored code it still thinks is good, and the
            // device clock can disagree with Trakt's about when this one ran out.
            traktAuthDataStore.clearDeviceFlow()
            traktAuthService.startDeviceAuth()
        } finally {
            _uiState.update { it.copy(isLoading = false) }
        }
        if (result.isFailure) return false
        _uiState.update {
            it.copy(
                isPolling = true,
                errorMessage = null,
                statusMessage = context.getString(R.string.trakt_status_code_renewed)
            )
        }
        return true
    }

    fun onRetryPolling() {
        startPollingIfNeeded(force = true)
    }

    fun onCancelDeviceFlow() {
        connectJob?.cancel()
        connectJob = null
        viewModelScope.launch {
            pollJob?.cancel()
            traktAuthDataStore.clearDeviceFlow()
            _uiState.update {
                it.copy(
                    mode = TraktConnectionMode.DISCONNECTED,
                    isLoading = false,
                    isPolling = false,
                    statusMessage = null,
                    errorMessage = null
                )
            }
        }
    }

    fun onDisconnectClick() {
        viewModelScope.launch {
            pollJob?.cancel()
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                traktAuthService.revokeAndLogout()
                _uiState.update {
                    it.copy(
                        mode = TraktConnectionMode.DISCONNECTED,
                        isPolling = false,
                        isStatsLoading = false,
                        connectedStats = null,
                        lastSyncedAtMillis = null,
                        statusMessage = context.getString(R.string.trakt_status_disconnected)
                    )
                }
            } finally {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun onSyncNow() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    errorMessage = null,
                    statusMessage = context.getString(R.string.trakt_status_syncing)
                )
            }
            try {
                traktProgressService.refreshNow()
                traktAuthService.fetchUserSettings()
                val stats = traktProgressService.getCachedStats(forceRefresh = true)
                _uiState.update {
                    it.copy(
                        connectedStats = stats ?: it.connectedStats,
                        lastSyncedAtMillis = traktProgressService.cachedStatsUpdatedAtMs() ?: it.lastSyncedAtMillis,
                        // With the time, so a message left from an earlier sync reads as such (#888).
                        statusMessage = context.getString(
                            R.string.trakt_status_sync_completed_at,
                            formatStatusTime(context)
                        )
                    )
                }
            } finally {
                _uiState.update { it.copy(isLoading = false, isStatsLoading = false) }
            }
        }
    }

    private fun observeAuthState() {
        viewModelScope.launch {
            traktAuthDataStore.state.collectLatest { authState ->
                applyAuthState(authState)
            }
        }
    }

    private fun observeSettings() {
        viewModelScope.launch {
            combine(
                traktSettingsDataStore.continueWatchingDaysCap,
                traktSettingsDataStore.showMetaComments,
                traktSettingsDataStore.moreLikeThisSource
            ) { daysCap, showMetaComments, moreLikeThisSource ->
                SettingsSnapshot(
                    continueWatchingDaysCap = daysCap,
                    showMetaComments = showMetaComments,
                    moreLikeThisSource = moreLikeThisSource
                )
            }.collectLatest { snapshot ->
                _uiState.update {
                    it.copy(
                        continueWatchingDaysCap = snapshot.continueWatchingDaysCap,
                        showMetaComments = snapshot.showMetaComments,
                        moreLikeThisSource = snapshot.moreLikeThisSource
                    )
                }
            }
        }
    }

    private data class SettingsSnapshot(
        val continueWatchingDaysCap: Int,
        val showMetaComments: Boolean,
        val moreLikeThisSource: MoreLikeThisSourcePreference
    )

    private fun applyAuthState(authState: TraktAuthState) {
        val expiresAtSeconds = (authState.createdAt ?: 0L) + (authState.expiresIn ?: 0)
        val tokenExpiresAtMillis = if (expiresAtSeconds > 0L) expiresAtSeconds * 1000L else null

        val mode = when {
            authState.isAuthenticated -> TraktConnectionMode.CONNECTED
            !authState.deviceCode.isNullOrBlank() -> TraktConnectionMode.AWAITING_APPROVAL
            else -> TraktConnectionMode.DISCONNECTED
        }

        val previousState = _uiState.value
        val connectedIdentityChanged = mode == TraktConnectionMode.CONNECTED &&
            previousState.mode == TraktConnectionMode.CONNECTED &&
            previousState.username != authState.username

        _uiState.update { current ->
            current.copy(
                mode = mode,
                username = authState.username,
                reconnectRequired = mode == TraktConnectionMode.DISCONNECTED && authState.isReconnectRequired,
                tokenExpiresAtMillis = tokenExpiresAtMillis,
                deviceUserCode = authState.userCode,
                verificationUrl = authState.verificationUrl,
                pollIntervalSeconds = authState.pollInterval ?: 5,
                deviceCodeExpiresAtMillis = authState.expiresAt,
                credentialsConfigured = traktAuthService.hasRequiredCredentials(),
                isPolling = if (mode == TraktConnectionMode.CONNECTED) false else current.isPolling,
                connectedStats = if (mode == TraktConnectionMode.CONNECTED && !connectedIdentityChanged) {
                    current.connectedStats
                } else {
                    null
                },
                lastSyncedAtMillis = current.lastSyncedAtMillis.takeIf {
                    mode == TraktConnectionMode.CONNECTED && !connectedIdentityChanged
                },
                isStatsLoading = if (mode == TraktConnectionMode.CONNECTED && !connectedIdentityChanged) {
                    current.isStatsLoading
                } else {
                    false
                }
            )
        }

        if (mode == TraktConnectionMode.CONNECTED && connectedIdentityChanged) {
            loadConnectedStats(forceRefresh = true)
        } else if (mode == TraktConnectionMode.CONNECTED && lastMode == null) {
            loadConnectedStats(forceRefresh = false)
        } else if (mode == TraktConnectionMode.CONNECTED &&
            (lastMode != TraktConnectionMode.CONNECTED || shouldAutoSyncNow())
        ) {
            autoSyncAfterConnected()
        } else if (mode == TraktConnectionMode.CONNECTED && _uiState.value.connectedStats == null) {
            loadConnectedStats(forceRefresh = false)
        }
        lastMode = mode

        // The poll loop ends itself: pollDeviceToken writes the store (token saved, device flow
        // cleared) before it returns, so cancelling here lost the approved, denied or expired
        // result it was about to report (#882). Cancel and Disconnect cancel the job directly.
        if (mode == TraktConnectionMode.AWAITING_APPROVAL) {
            startPollingIfNeeded(force = false)
        }
    }

    private fun shouldAutoSyncNow(): Boolean {
        val now = System.currentTimeMillis()
        return now - lastAutoSyncAtMs >= 15_000L
    }

    private fun autoSyncAfterConnected() {
        lastAutoSyncAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, isStatsLoading = true, errorMessage = null, statusMessage = null) }
            try {
                traktProgressService.refreshNow()
                traktAuthService.fetchUserSettings()
                val stats = traktProgressService.getCachedStats(forceRefresh = true)
                _uiState.update {
                    it.copy(
                        connectedStats = stats ?: it.connectedStats,
                        lastSyncedAtMillis = traktProgressService.cachedStatsUpdatedAtMs() ?: it.lastSyncedAtMillis,
                        statusMessage = null
                    )
                }
            } finally {
                _uiState.update { it.copy(isLoading = false, isStatsLoading = false) }
            }
        }
    }

    private fun loadConnectedStats(forceRefresh: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(isStatsLoading = true) }
            try {
                val stats = traktProgressService.getCachedStats(forceRefresh = forceRefresh)
                _uiState.update { current -> current.copy(
                    connectedStats = stats ?: current.connectedStats,
                    lastSyncedAtMillis = traktProgressService.cachedStatsUpdatedAtMs() ?: current.lastSyncedAtMillis
                ) }
            } finally {
                _uiState.update { it.copy(isStatsLoading = false) }
            }
        }
    }

    private fun startPollingIfNeeded(force: Boolean) {
        if (pollJob?.isActive == true && !force) return
        pollJob?.cancel()
        pollJob = viewModelScope.launch {
            _uiState.update { it.copy(isPolling = true, errorMessage = null) }
            var networkFailures = 0

            while (true) {
                val state = traktAuthService.getCurrentAuthState()
                if (state.deviceCode.isNullOrBlank()) {
                    // Ended elsewhere (connected from the phone hub, cancelled, signed out).
                    _uiState.update { it.copy(isPolling = false) }
                    break
                }
                val expiresAt = state.expiresAt
                if (expiresAt != null && System.currentTimeMillis() >= expiresAt) {
                    if (renewExpiredCode()) {
                        delay(_uiState.value.pollIntervalSeconds.coerceAtLeast(1) * 1000L)
                        continue
                    }
                    _uiState.update {
                        it.copy(
                            isPolling = false,
                            errorMessage = context.getString(R.string.trakt_error_code_expired),
                            statusMessage = null
                        )
                    }
                    traktAuthDataStore.clearDeviceFlow()
                    break
                }

                val poll = traktAuthService.pollDeviceToken()
                if (poll !is TraktTokenPollResult.NetworkError) networkFailures = 0
                when (poll) {
                    TraktTokenPollResult.Pending -> {
                        _uiState.update {
                            it.copy(
                                isPolling = true,
                                statusMessage = context.getString(R.string.trakt_waiting_approval)
                            )
                        }
                    }

                    TraktTokenPollResult.AlreadyUsed -> {
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                errorMessage = context.getString(R.string.trakt_error_code_used),
                                statusMessage = null
                            )
                        }
                        break
                    }

                    TraktTokenPollResult.Expired -> {
                        if (renewExpiredCode()) {
                            delay(_uiState.value.pollIntervalSeconds.coerceAtLeast(1) * 1000L)
                            continue
                        }
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                errorMessage = context.getString(R.string.trakt_error_code_expired),
                                statusMessage = null
                            )
                        }
                        break
                    }

                    TraktTokenPollResult.Denied -> {
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                errorMessage = context.getString(R.string.trakt_error_denied),
                                statusMessage = null
                            )
                        }
                        break
                    }

                    is TraktTokenPollResult.SlowDown -> {
                        _uiState.update {
                            it.copy(
                                isPolling = true,
                                pollIntervalSeconds = poll.pollIntervalSeconds,
                                statusMessage = context.getString(R.string.trakt_status_rate_limited_slowing_polling)
                            )
                        }
                    }

                    is TraktTokenPollResult.Approved -> {
                        autoCodeRenewals = 0
                        traktProgressService.refreshNow()
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                statusMessage = context.getString(
                                    R.string.trakt_connected_as,
                                    poll.username ?: context.getString(R.string.trakt_user_fallback)
                                ),
                                errorMessage = null
                            )
                        }
                        break
                    }

                    is TraktTokenPollResult.NetworkError -> {
                        // A network blip: the code is still good, so keep polling, as the
                        // message promises. Only a run of them ends the wait.
                        networkFailures++
                        if (networkFailures >= MAX_POLL_NETWORK_FAILURES) {
                            _uiState.update {
                                it.copy(
                                    isPolling = false,
                                    errorMessage = context.getString(R.string.trakt_error_network_retry),
                                    statusMessage = null
                                )
                            }
                            break
                        }
                        _uiState.update { it.copy(isPolling = true, statusMessage = poll.reason) }
                    }

                    is TraktTokenPollResult.Failed -> {
                        _uiState.update {
                            it.copy(
                                isPolling = false,
                                errorMessage = poll.reason,
                                statusMessage = null
                            )
                        }
                        break
                    }
                }

                val delaySeconds = (_uiState.value.pollIntervalSeconds).coerceAtLeast(1)
                delay(delaySeconds * 1000L)
            }
        }
    }
}

/** The time of day for a status line, in the device's 12/24-hour format. */
internal fun formatStatusTime(context: Context, atMillis: Long = System.currentTimeMillis()): String =
    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(atMillis))
