package com.fetch.desktop.addons

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.fetch.desktop.data.AppDirs
import com.fetch.tv.data.remote.addon.AddonHealthCodec
import com.fetch.tv.data.remote.addon.AddonRequestObserver
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Timer
import kotlin.concurrent.schedule

// Defined in :shared, where the addon client that reports them lives; named here as before.
typealias AddonRequestOutcome = com.fetch.tv.data.remote.addon.AddonRequestOutcome

typealias AddonRequestKind = com.fetch.tv.data.remote.addon.AddonRequestKind

typealias AddonHealthStatus = com.fetch.tv.data.remote.addon.AddonHealthStatus

typealias AddonHealthSample = com.fetch.tv.data.remote.addon.AddonHealthSample

typealias AddonHealth = com.fetch.tv.data.remote.addon.AddonHealth

typealias AddonHealthSort = com.fetch.tv.data.remote.addon.AddonHealthSort

/**
 * How each addon behaves (the TV's `AddonHealthTracker`), so a dead or slow one shows in Addons ›
 * Addon health. Kept in `addon-health.json` across restarts, for the whole app; nothing leaves the
 * computer. Saving waits a few seconds after the last request, as on TV.
 */
class AddonHealthTracker(private val file: File?, private val saveDelayMs: Long = 3_000L) : AddonRequestObserver {
    var health: Map<String, AddonHealth> by mutableStateOf(load())
        private set

    private val lock = Any()
    private var timer: Timer? = null

    fun record(addonName: String, outcome: AddonRequestOutcome, latencyMs: Long, error: String? = null, kind: AddonRequestKind = AddonRequestKind.STREAM, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val previous = health[addonName] ?: AddonHealth(addonName)
            health = health + (addonName to previous.plus(AddonHealthSample(outcome, latencyMs, nowMs, kind), error))
        }
        scheduleSave()
    }

    override fun onRequest(addonName: String, kind: AddonRequestKind, outcome: AddonRequestOutcome, latencyMs: Long, error: String?) =
        record(addonName, outcome, latencyMs, error, kind)

    fun clear() {
        synchronized(lock) { health = emptyMap() }
        scheduleSave()
    }

    private fun scheduleSave() {
        val target = file ?: return
        synchronized(lock) {
            timer?.cancel()
            timer = Timer("addon-health", true).also { it.schedule(saveDelayMs) { save(target) } }
        }
    }

    /** Writes now (also used by tests). */
    fun save(target: File? = file) {
        if (target == null) return
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(AddonHealthCodec.encode(health))
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private fun load(): Map<String, AddonHealth> = file?.takeIf { it.exists() }?.let { runCatching { AddonHealthCodec.decode(it.readText()) }.getOrNull() }.orEmpty()

    companion object {
        /** One record for the whole app, as the TV keeps one per device. */
        val shared: AddonHealthTracker by lazy { AddonHealthTracker(File(AppDirs.config, "addon-health.json")) }
    }
}
