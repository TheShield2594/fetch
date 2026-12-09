package com.fetch.tv.ui.screens.settings

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fetch.tv.core.help.HelpSessionController
import com.fetch.tv.core.help.HelpState
import com.fetch.tv.core.streams.AddonHealthStatus
import com.fetch.tv.core.streams.AddonHealthTracker
import com.fetch.tv.data.website.FetchWebsiteTvMappings
import com.fetch.tv.data.website.WebsiteHelpReport
import com.fetch.tv.data.website.WebsiteHelpReportAddon
import com.fetch.tv.core.util.findCause
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.website.FetchWebsiteStore
import com.fetch.tv.data.website.FetchWebsiteSyncService
import com.fetch.tv.domain.repository.AddonRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Settings → Check everything (sources, website sync, storage and the clock; updates come from
 * the activity's UpdateViewModel). Everything is checked when the page opens, and again on a
 * row's "Try again".
 */
@HiltViewModel
class CheckEverythingViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    addonRepository: AddonRepository,
    addonHealthTracker: AddonHealthTracker,
    private val websiteStore: FetchWebsiteStore,
    private val websiteSync: FetchWebsiteSyncService,
    private val helpSession: HelpSessionController,
    okHttpClient: OkHttpClient
) : ViewModel() {

    // The answer must be the server's own, never a cached one with an old Date.
    private val clockClient: OkHttpClient = okHttpClient.newBuilder().cache(null).build()

    internal val sources: StateFlow<SourcesCheck?> = combine(
        addonRepository.getInstalledAddons(),
        addonHealthTracker.health
    ) { addons, health ->
        sourcesCheck(addons.filter { it.enabled }.map { it.displayName }, health)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Each turned-on or off addon and how it is answering, for a helper's page. */
    internal val helpAddons: StateFlow<List<WebsiteHelpReportAddon>> = combine(
        addonRepository.getInstalledAddons(),
        addonHealthTracker.health
    ) { addons, health ->
        // Health is kept by name; two addons sharing one can't be told apart, so neither claims it.
        val nameCounts = addons.groupingBy { it.displayName }.eachCount()
        addons.map { addon ->
            val status = if ((nameCounts[addon.displayName] ?: 0) > 1) null else health[addon.displayName]?.status
            WebsiteHelpReportAddon(
                name = addon.displayName,
                enabled = addon.enabled,
                status = when (status) {
                    AddonHealthStatus.HEALTHY -> "ok"
                    AddonHealthStatus.SLOW -> "slow"
                    AddonHealthStatus.FAILING -> "failing"
                    else -> "unknown"
                },
                manifestUrl = FetchWebsiteTvMappings.toManifestUrl(addon.baseUrl)
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Ask a helper; see [HelpSessionController]. */
    internal val help: StateFlow<HelpState> = helpSession.state

    /** Get help needs a paired Fetch website. */
    internal val helpAvailable: Boolean get() = helpSession.isAvailable

    fun startHelp(report: WebsiteHelpReport) = helpSession.start(report)

    fun stopHelp() = helpSession.stop()

    fun dismissHelpFailure() = helpSession.dismissFailure()

    fun updateHelpReport(report: WebsiteHelpReport) = helpSession.updateReport(report)

    private val syncPass = MutableStateFlow<SyncCheck?>(null)

    internal val sync: StateFlow<SyncCheck> = combine(
        websiteStore.session,
        websiteStore.signedOutByWebsite,
        websiteStore.versionMismatch,
        syncPass
    ) { session, signedOut, mismatch, pass ->
        when {
            signedOut -> SyncCheck.SIGNED_OUT
            session == null -> SyncCheck.NOT_SET_UP
            mismatch != null -> SyncCheck.VERSION_MISMATCH
            else -> pass ?: SyncCheck.CHECKING
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SyncCheck.CHECKING)

    private val _storage = MutableStateFlow<StorageCheck?>(null)
    internal val storage: StateFlow<StorageCheck?> = _storage.asStateFlow()

    private val _clock = MutableStateFlow<ClockCheck>(ClockCheck.Checking)
    internal val clock: StateFlow<ClockCheck> = _clock.asStateFlow()

    // Storage and the clock are checked each time the page resumes (CheckEverythingContent).
    init {
        checkSync()
    }

    fun checkSync() {
        if (!websiteStore.isPaired) return
        syncPass.value = SyncCheck.CHECKING
        viewModelScope.launch {
            val result = websiteSync.syncNow()
            syncPass.value = if (result.isSuccess) SyncCheck.IN_SYNC else SyncCheck.UNREACHABLE
        }
    }

    fun checkStorage() {
        viewModelScope.launch {
            _storage.value = withContext(Dispatchers.IO) {
                runSuspendCatching { StorageCheck(context.filesDir.usableSpace) }.getOrNull()
            }
        }
    }

    /** Compares the TV's clock with the Date of a server Fetch already talks to (the updater's). */
    private var clockJob: Job? = null

    fun checkClock() {
        // A newer check (the page resumed, or Try again) replaces one still waiting on the server.
        clockJob?.cancel()
        _clock.value = ClockCheck.Checking
        clockJob = viewModelScope.launch {
            _clock.value = withContext(Dispatchers.IO) { readClock() }
        }
    }

    private fun readClock(): ClockCheck {
        val request = Request.Builder()
            .url(CLOCK_URL)
            .head()
            .cacheControl(CacheControl.FORCE_NETWORK)
            .build()
        val started = SystemClock.elapsedRealtime()
        val result = runSuspendCatching {
            clockClient.newCall(request).execute().use { response -> response.headers.getDate("Date")?.time }
        }
        val roundTrip = SystemClock.elapsedRealtime() - started
        result.exceptionOrNull()?.let { error ->
            // A certificate "not valid yet" or "expired" is how a far-out clock shows up first.
            if (error.findCause<CertificateNotYetValidException>() != null ||
                error.findCause<CertificateExpiredException>() != null
            ) {
                return ClockCheck.FarOut
            }
            Log.i(TAG, "Clock check failed: ${error.message}")
            return ClockCheck.Unreachable
        }
        val serverDate = result.getOrNull() ?: return ClockCheck.Unreachable
        return clockCheck(System.currentTimeMillis(), serverDate, roundTrip)
    }

    private companion object {
        const val TAG = "CheckEverything"
        const val CLOCK_URL = "https://api.github.com/"
    }
}
