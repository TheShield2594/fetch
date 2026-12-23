package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonHealth
import com.fetch.tv.data.remote.addon.AddonHealthCodec
import com.fetch.tv.data.remote.addon.AddonHealthSample
import com.fetch.tv.data.remote.addon.AddonRequestKind
import com.fetch.tv.data.remote.addon.AddonRequestObserver
import com.fetch.tv.data.remote.addon.AddonRequestOutcome
import com.fetch.tv.data.website.device.DeviceFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An order for Addons › Addon health; pass [key] to [FetchKit.addonHealth]. [label] is the app's English. */
class AddonHealthOrder(val key: String, val label: String)

/** How one of the profile's addons answered its last requests, for Addons › Addon health. */
class AddonHealthSummary(
    val manifestUrl: String,
    val name: String,
    /** Requests in the window; 0: none yet, and the rest says nothing. */
    val requests: Int,
    /** Median response time of the requests that answered; -1 when none did. */
    val medianMs: Long,
    /** Share of the window that errored or timed out, 0 to 100. */
    val failurePercent: Int,
    /** When it last answered, in ms since the epoch; 0 when it hasn't. */
    val lastSuccessAtMs: Long,
    val lastError: String?,
    val failuresInARow: Int,
    /** It keeps failing and is on: offer to disable it. */
    val suggestDisabling: Boolean
)

/**
 * How each addon behaves (the Android TV's `AddonHealthTracker`), so a slow or broken one shows
 * in Addons › Addon health. One record for the Apple TV, kept across restarts in [FILE]; nothing
 * leaves the device. Saving waits a few seconds after the last request. Use from the main thread,
 * where the kit's addon requests report.
 */
internal class AddonHealthLog(
    private val files: DeviceFiles,
    private val scope: CoroutineScope,
    private val now: () -> Long
) : AddonRequestObserver {
    private var health: Map<String, AddonHealth> = files.read(FILE)?.let(AddonHealthCodec::decode).orEmpty()
    private var saving: Job? = null

    val isEmpty: Boolean get() = health.isEmpty()

    fun of(addonName: String): AddonHealth? = health[addonName]

    override fun onRequest(addonName: String, kind: AddonRequestKind, outcome: AddonRequestOutcome, latencyMs: Long, error: String?) {
        val previous = health[addonName] ?: AddonHealth(addonName)
        health = health + (addonName to previous.plus(AddonHealthSample(outcome, latencyMs, now(), kind), error))
        saving?.cancel()
        saving = scope.launch {
            delay(SAVE_DELAY_MS)
            files.write(FILE, AddonHealthCodec.encode(health))
        }
    }

    fun clear() {
        saving?.cancel()
        health = emptyMap()
        files.write(FILE, null)
    }

    companion object {
        const val FILE = "addon-health.json"
        const val SAVE_DELAY_MS = 3_000L
    }
}
