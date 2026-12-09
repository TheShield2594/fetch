package com.fetch.tv.core.help

import android.util.Log
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.util.runSuspendCatching
import com.fetch.tv.data.website.FetchWebsiteClient
import com.fetch.tv.data.website.FetchWebsiteStore
import com.fetch.tv.data.website.FetchWebsiteSyncService
import com.fetch.tv.data.website.WebsiteHelpReport
import com.fetch.tv.data.website.WebsiteHelpSession
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Ask a helper, on the TV. Get help (Settings → Check everything) asks the paired Fetch website
 * for a short code; whoever types it there sees this TV's Check everything report and may change
 * the active profile's settings and addons for up to an hour. Only this TV starts it, and Stop
 * ends it at once.
 *
 * While a session is open this asks the website every few seconds who is helping and whether
 * they changed anything; a change is pulled straight away, so the helper sees it take effect.
 */
@Singleton
class HelpSessionController internal constructor(
    private val client: FetchWebsiteClient,
    private val store: FetchWebsiteStore,
    private val sync: FetchWebsiteSyncService,
    private val profileManager: ProfileManager,
    private val scope: CoroutineScope,
    private val clock: () -> Long
) {
    @Inject
    constructor(
        client: FetchWebsiteClient,
        store: FetchWebsiteStore,
        sync: FetchWebsiteSyncService,
        profileManager: ProfileManager
    ) : this(client, store, sync, profileManager, CoroutineScope(SupervisorJob() + Dispatchers.IO), System::currentTimeMillis)

    private val _state = MutableStateFlow<HelpState>(HelpState.Off)
    val state: StateFlow<HelpState> = _state.asStateFlow()

    /** Get help needs a paired website: hidden otherwise. */
    val isAvailable: Boolean get() = store.isPaired

    private var pollJob: Job? = null
    private var lastChangedAt: String? = null

    /**
     * Every call to the website goes through this one at a time, in the order asked: a Stop
     * reaches it before the Get help pressed after it, and an older report can't land after a
     * newer one.
     */
    private val website = Mutex()

    /** The newest Check everything report, and the one the website has. */
    @Volatile private var latestReport: WebsiteHelpReport? = null
    @Volatile private var sentReport: WebsiteHelpReport? = null

    /** Asks the website for a code for the active profile, sending [report] with it. */
    fun start(report: WebsiteHelpReport?) {
        val current = _state.value
        if (current is HelpState.Starting || current is HelpState.Stopping || current.isOpen) return
        latestReport = report
        _state.value = HelpState.Starting
        scope.launch {
            website.withLock {
                // Stop pressed before the code was asked for: nothing to ask.
                if (_state.value !is HelpState.Starting) return@withLock
                val slot = profileManager.activeProfileId.value
                // A profile with a PIN needs the token its PIN gave, or the website won't let
                // anyone in to it.
                val token = runSuspendCatching { sync.remoteFor(slot) }.getOrNull()?.let { sync.profileToken(it.id) }
                runSuspendCatching { client.startHelp(slot, report, token) }
                    .onSuccess { started ->
                        // Stop pressed while the code was on its way: Stop ends it on the website
                        // next, as it waits its turn behind this.
                        if (_state.value !is HelpState.Starting) return@onSuccess
                        lastChangedAt = null
                        sentReport = report
                        _state.value = HelpState.Waiting(
                            code = started.code,
                            helpUrl = started.helpUrl,
                            expiresAtMs = parseTime(started.expiresAt)
                        )
                        // A check that finished while the code was on its way.
                        sendReportLocked()
                        poll(started.pollIntervalSec)
                    }
                    .onFailure { error ->
                        Log.w(TAG, "Couldn't start a help session", error)
                        _state.update { if (it is HelpState.Starting) HelpState.Failed else it }
                    }
            }
        }
    }

    /**
     * Stop: the helper can't change anything from now on. It shows as ending until the website
     * says so, trying again while it can't be reached, since the helper keeps their way in until
     * then; the hour running out ends it there too.
     */
    fun stop() {
        val current = _state.value
        if (current is HelpState.Stopping || current == HelpState.Off || current == HelpState.Failed) return
        pollJob?.cancel()
        pollJob = null
        val endsAtMs = current.expiresAtMs.takeIf { it > 0 } ?: (clock() + DEFAULT_TTL_MS)
        _state.value = HelpState.Stopping
        scope.launch {
            var wait = STOP_RETRY_MS
            while (true) {
                val ended = website.withLock { runSuspendCatching { client.stopHelp() } }
                if (ended.isSuccess) break
                Log.w(TAG, "Couldn't end the help session; trying again", ended.exceptionOrNull())
                if (clock() >= endsAtMs) break
                delay(wait)
                wait = (wait * 2).coerceAtMost(MAX_STOP_RETRY_MS)
            }
            _state.update { if (it is HelpState.Stopping) HelpState.Off else it }
        }
    }

    /** Back to Off after a failure, so Get help can be pressed again. */
    fun dismissFailure() {
        _state.update { if (it is HelpState.Failed) HelpState.Off else it }
    }

    /** The Check everything screen changed: the helper sees it next time their page asks. */
    fun updateReport(report: WebsiteHelpReport) {
        if (report == latestReport) return
        latestReport = report
        if (!_state.value.isOpen) return
        scope.launch { website.withLock { sendReportLocked() } }
    }

    /** Sends the newest report if the website hasn't got it; one that fails goes at the next check. */
    private suspend fun sendReportLocked() {
        val report = latestReport ?: return
        if (report == sentReport || !_state.value.isOpen) return
        runSuspendCatching { client.putHelpReport(report) }
            .onSuccess { sentReport = report }
            .onFailure { Log.i(TAG, "Couldn't send the report", it) }
    }

    private fun poll(intervalSec: Int) {
        pollJob?.cancel()
        pollJob = scope.launch {
            val interval = intervalSec.coerceIn(MIN_POLL_SEC, MAX_POLL_SEC) * 1000L
            while (true) {
                delay(interval)
                val current = _state.value
                if (!current.isOpen) break
                if (current.expiresAtMs <= clock()) {
                    _state.value = HelpState.Off
                    break
                }
                val result = runSuspendCatching { client.helpSession() }
                // A failed check is tried again next time; the hour still ends it.
                if (result.isFailure) continue
                val session = result.getOrNull()
                if (session == null) {
                    _state.value = HelpState.Off
                    break
                }
                apply(session)
                website.withLock { sendReportLocked() }
            }
        }
    }

    private suspend fun apply(session: WebsiteHelpSession) {
        val expiresAtMs = parseTime(session.expiresAt)
        val helper = session.helper
        // Stop may have been pressed while the website was answering: that wins.
        _state.update { current ->
            when {
                !current.isOpen -> current
                helper != null -> HelpState.Connected(helperName = helper.name, expiresAtMs = expiresAtMs)
                current is HelpState.Waiting -> current.copy(expiresAtMs = expiresAtMs)
                else -> current
            }
        }
        if (!_state.value.isOpen) return
        val changedAt = session.changedAt
        if (changedAt != null && changedAt != lastChangedAt) {
            // Pull what the helper changed now, not at the next periodic sync. A pull that fails
            // is tried again at the next check.
            sync.syncNow()
                .onSuccess { lastChangedAt = changedAt }
                .onFailure { Log.i(TAG, "Couldn't pull the helper's change", it) }
        }
    }

    private fun parseTime(iso: String): Long =
        runCatching { Instant.parse(iso).toEpochMilli() }.getOrElse { clock() + DEFAULT_TTL_MS }

    private companion object {
        const val TAG = "AskHelper"
        const val MIN_POLL_SEC = 2
        const val MAX_POLL_SEC = 30
        const val DEFAULT_TTL_MS = 60L * 60 * 1000
        const val STOP_RETRY_MS = 2_000L
        const val MAX_STOP_RETRY_MS = 30_000L
    }
}

/** Where Ask a helper is on this TV. */
sealed interface HelpState {
    /** Not asked, stopped, or the hour is up. */
    data object Off : HelpState

    data object Starting : HelpState

    /** Stop pressed: waiting for the website to end it. */
    data object Stopping : HelpState

    /** Couldn't reach the website for a code. */
    data object Failed : HelpState

    /** The code is on screen; nobody has typed it yet. */
    data class Waiting(val code: String, val helpUrl: String?, override val expiresAtMs: Long) : HelpState

    /** [helperName] typed the code: the banner shows until Stop or the hour. */
    data class Connected(val helperName: String, override val expiresAtMs: Long) : HelpState

    val expiresAtMs: Long get() = 0L

    val isOpen: Boolean get() = this is Waiting || this is Connected
}
