package com.fetch.tv.kit

import com.fetch.tv.data.history.DevicePositions
import com.fetch.tv.data.history.ResumeChoice
import com.fetch.tv.data.website.device.DeviceFiles
import kotlinx.serialization.json.Json

/**
 * "Resume from where?": this Apple TV stopped the video at [deviceSeconds], and a newer position
 * from elsewhere is at [otherSeconds]. [origin] is where that came from, in English ("Trakt",
 * "Media server", "Another device").
 */
class ResumeChoiceSummary(val deviceSeconds: Double, val otherSeconds: Double, val origin: String)

internal fun ResumeChoice.toSummary() = ResumeChoiceSummary(deviceMs / 1_000.0, otherMs / 1_000.0, resumeOriginName(source))

/** The Android TV's names for where a position came from (`ResumeOrigin`). */
internal fun resumeOriginName(source: String): String = when (source) {
    "trakt" -> "Trakt"
    "simkl" -> "Simkl"
    "mdblist" -> "MDBList"
    "jellyfin", "emby", "plex" -> "Media server"
    else -> "Another device"
}

/**
 * Where this Apple TV itself stopped each video ([DevicePositions]), one file per profile. Beside
 * progress.json, never part of it: Continue Watching and everything synced read only that one.
 */
internal class DevicePositionStore(private val files: DeviceFiles, private val path: String) {
    private val json = Json { ignoreUnknownKeys = true }

    var positions: DevicePositions = files.read(path)
        ?.let { text -> runCatching { json.decodeFromString(DevicePositions.serializer(), text) }.getOrNull() }
        ?: DevicePositions()
        private set

    fun update(change: (DevicePositions) -> DevicePositions) {
        val changed = change(positions)
        if (changed == positions) return
        positions = changed
        files.write(path, json.encodeToString(DevicePositions.serializer(), changed))
    }
}

internal const val DEVICE_POSITIONS_FILE = "device-positions.json"
