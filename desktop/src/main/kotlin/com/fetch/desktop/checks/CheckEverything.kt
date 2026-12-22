package com.fetch.desktop.checks

import androidx.compose.runtime.mutableStateMapOf
import com.fetch.desktop.SettingsPage
import com.fetch.desktop.i18n.tr
import com.fetch.tv.domain.checks.DeviceChecks
import com.fetch.tv.domain.checks.SkewUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.cert.CertificateExpiredException
import java.security.cert.CertificateNotYetValidException
import java.util.concurrent.TimeUnit

enum class CheckTone { GOOD, ATTENTION, CHECKING }

/** What is checked, in page order. */
enum class CheckKind { SOURCES, SYNC, SERVERS, TRACKERS, STORAGE, CLOCK }

/** One row's answer, a plain sentence; [fix] is the Settings page that puts an amber one right. */
data class CheckResult(val tone: CheckTone, val detail: String, val fix: SettingsPage? = null)

/** Something asked whether it still works, by its name on screen. */
data class ProbeAnswer(val name: String, val ok: Boolean)

enum class SyncProbe { NOT_SET_UP, IN_SYNC, UNREACHABLE, SIGNED_OUT }

enum class TrackerProbe { OK, SIGNED_OUT, UNREACHABLE }

sealed interface ClockProbe {
    /** 0 within the tolerance, else how far ahead (positive) or behind the clock is. */
    data class Read(val skewMs: Long) : ClockProbe
    /** A secure connection was refused for a certificate not valid "now": the clock is far out. */
    data object FarOut : ClockProbe
    data object Unreachable : ClockProbe
}

/** Asks the things themselves; [CheckEverythingState] says what the answers mean. */
interface CheckProbes {
    /** Every addon that is turned on. */
    suspend fun sources(): List<ProbeAnswer>
    suspend fun sync(): SyncProbe
    /** Every media server that is turned on. */
    suspend fun servers(): List<ProbeAnswer>
    /** Every tracker this profile is signed in to. */
    suspend fun trackers(): List<Pair<String, TrackerProbe>>
    /** Free space where Fetch keeps its files, or null when it can't be read. */
    suspend fun freeBytes(): Long?
    suspend fun clock(): ClockProbe
}

/**
 * Settings › Check everything, as on the TV apps: one row for each thing that can quietly stop
 * Fetch working, green when it's fine and amber when it needs you.
 */
class CheckEverythingState(private val scope: CoroutineScope, private val probes: CheckProbes) {
    private val results = mutableStateMapOf<CheckKind, CheckResult>()
    private val jobs = mutableMapOf<CheckKind, Job>()

    /** A kind's answer; null when there is nothing of that kind to check, or it wasn't asked yet. */
    operator fun get(kind: CheckKind): CheckResult? = results[kind]

    val checking: Boolean get() = results.values.any { it.tone == CheckTone.CHECKING }

    fun checkAll() = CheckKind.entries.forEach(::check)

    /** Checks [kind] again; a check of it still running is dropped for this one. */
    fun check(kind: CheckKind) {
        jobs[kind]?.cancel()
        results[kind] = CheckResult(CheckTone.CHECKING, tr("Checking…"))
        jobs[kind] = scope.launch {
            val result = when (kind) {
                CheckKind.SOURCES -> sources(probes.sources())
                CheckKind.SYNC -> sync(probes.sync())
                CheckKind.SERVERS -> servers(probes.servers())
                CheckKind.TRACKERS -> trackers(probes.trackers())
                CheckKind.STORAGE -> storage(probes.freeBytes())
                CheckKind.CLOCK -> clock(probes.clock())
            }
            if (result == null) results.remove(kind) else results[kind] = result
        }
    }

    companion object {
        private fun good(detail: String) = CheckResult(CheckTone.GOOD, detail)
        private fun attention(detail: String, fix: SettingsPage? = null) = CheckResult(CheckTone.ATTENTION, detail, fix)
        private fun notAnswering(answers: List<ProbeAnswer>): String? =
            answers.filter { !it.ok }.takeIf { it.isNotEmpty() }?.joinToString(" ") { tr("%1\$s isn’t answering.", it.name) }

        fun sources(answers: List<ProbeAnswer>): CheckResult = when {
            answers.isEmpty() -> attention(tr("No sources are turned on. Add one, or turn one on in Addons."), SettingsPage.ADDONS)
            else -> notAnswering(answers)?.let { attention(it, SettingsPage.ADDONS) } ?: good(tr("Your sources are answering."))
        }

        fun sync(answer: SyncProbe): CheckResult = when (answer) {
            SyncProbe.NOT_SET_UP -> good(tr("Not set up on this computer."))
            SyncProbe.IN_SYNC -> good(tr("Up to date with your Fetch website."))
            SyncProbe.UNREACHABLE -> attention(tr("Fetch couldn’t reach your website."), SettingsPage.ACCOUNT)
            SyncProbe.SIGNED_OUT -> attention(tr("Your website signed this computer out."), SettingsPage.ACCOUNT)
        }

        /** Null with no media server turned on: the row is left out. */
        fun servers(answers: List<ProbeAnswer>): CheckResult? = when {
            answers.isEmpty() -> null
            else -> notAnswering(answers)?.let { attention(it, SettingsPage.MEDIA_SERVERS) } ?: good(tr("Your media servers are answering."))
        }

        /** Null with no tracker connected: the row is left out. */
        fun trackers(answers: List<Pair<String, TrackerProbe>>): CheckResult? {
            if (answers.isEmpty()) return null
            val problems = answers.mapNotNull { (name, answer) ->
                when (answer) {
                    TrackerProbe.OK -> null
                    TrackerProbe.SIGNED_OUT -> tr("%1\$s signed this computer out. Connect it again.", name)
                    TrackerProbe.UNREACHABLE -> tr("Fetch couldn’t reach %1\$s.", name)
                }
            }
            if (problems.isEmpty()) return good(tr("Your trackers are answering."))
            // MDBList is connected on its own page, the others on Tracking.
            val onlyMdbList = answers.all { (name, answer) -> answer == TrackerProbe.OK || name == MDBLIST }
            return attention(problems.joinToString(" "), if (onlyMdbList) SettingsPage.MDBLIST else SettingsPage.TRACKING)
        }

        fun storage(freeBytes: Long?): CheckResult {
            if (freeBytes == null) return attention(tr("Fetch couldn’t read the free space."))
            val gigabytes = freeBytes / 1_000_000_000.0
            val amount = if (gigabytes >= 1) "%.1f GB".format(gigabytes) else "${freeBytes / 1_000_000} MB"
            return if (DeviceChecks.isStorageLow(freeBytes)) {
                attention(tr("Your disk is nearly full: %1\$s free. Settings and progress may not save.", amount))
            } else good(tr("%1\$s free.", amount))
        }

        fun clock(answer: ClockProbe): CheckResult = when (answer) {
            ClockProbe.FarOut -> attention(tr("The computer’s clock looks badly wrong, so secure sites won’t open."))
            ClockProbe.Unreachable -> attention(tr("Fetch couldn’t check the clock. Your internet may be down."))
            is ClockProbe.Read -> if (answer.skewMs == 0L) {
                good(tr("The computer’s clock is right."))
            } else {
                val skew = DeviceChecks.skewAmount(answer.skewMs)
                val one = skew.value == 1
                val amount = when (skew.unit) {
                    SkewUnit.MINUTES -> if (one) tr("1 minute") else tr("%1\$s minutes", skew.value)
                    SkewUnit.HOURS -> if (one) tr("1 hour") else tr("%1\$s hours", skew.value)
                    SkewUnit.DAYS -> if (one) tr("1 day") else tr("%1\$s days", skew.value)
                }
                attention(
                    if (answer.skewMs > 0) tr("The computer’s clock is %1\$s fast. Sources and sign-ins can fail when it’s wrong.", amount)
                    else tr("The computer’s clock is %1\$s slow. Sources and sign-ins can fail when it’s wrong.", amount)
                )
            }
        }

        const val MDBLIST = "MDBList"
    }
}

/** Asks each of [items] at once, each for up to ten seconds; one that fails or takes longer isn't answering. */
suspend fun <T> probeEach(items: List<T>, name: (T) -> String, ask: suspend (T) -> Unit): List<ProbeAnswer> = coroutineScope {
    items.map { item -> async { ProbeAnswer(name(item), answers { ask(item) }) } }.awaitAll()
}

private suspend fun answers(ask: suspend () -> Unit): Boolean = try {
    withTimeoutOrNull(PROBE_TIMEOUT_MS) { ask(); true } ?: false
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

/** How long one thing is given to answer. */
const val PROBE_TIMEOUT_MS = 10_000L

/** Compares the computer's clock with the Date of a server Fetch already talks to (the updater's). */
class ClockReader(
    http: OkHttpClient = OkHttpClient(),
    private val url: String = "https://api.github.com/",
    private val now: () -> Long = System::currentTimeMillis
) {
    private val http = http.newBuilder().cache(null).callTimeout(15, TimeUnit.SECONDS).build()

    suspend fun read(): ClockProbe = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).head().cacheControl(CacheControl.FORCE_NETWORK).build()
        val started = System.nanoTime()
        try {
            http.newCall(request).execute().use { response ->
                val roundTripMs = (System.nanoTime() - started) / 1_000_000
                val date = response.headers.getDate("Date") ?: return@withContext ClockProbe.Unreachable
                ClockProbe.Read(DeviceChecks.clockSkewMs(now(), date.time, roundTripMs))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A certificate "not valid yet" or "expired" is how a far-out clock shows up first.
            val causes = generateSequence<Throwable>(e) { it.cause }.take(10)
            if (causes.any { it is CertificateNotYetValidException || it is CertificateExpiredException }) ClockProbe.FarOut else ClockProbe.Unreachable
        }
    }
}
