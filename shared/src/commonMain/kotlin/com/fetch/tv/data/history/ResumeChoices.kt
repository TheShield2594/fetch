package com.fetch.tv.data.history

import com.fetch.tv.domain.model.WatchProgress
import kotlin.math.abs
import kotlinx.serialization.Serializable

/** Where this device itself last stopped a video, kept when a newer position from elsewhere takes its place. */
@Serializable
data class DevicePosition(
    val contentId: String,
    val videoId: String,
    val positionMs: Long,
    val durationMs: Long,
    val at: Long
)

/** This device's own positions, the newest [MAX_KEPT] of them, for "Resume from where?". */
@Serializable
data class DevicePositions(val positions: List<DevicePosition> = emptyList()) {

    operator fun get(videoId: String): DevicePosition? = positions.firstOrNull { it.videoId == videoId }

    /** With playback here at [position]; one that finished the video is forgotten instead. */
    fun with(position: DevicePosition): DevicePositions {
        if (position.positionMs <= 0 || position.durationMs <= 0) return this
        val others = positions.filter { it.videoId != position.videoId }
        if (WatchProgress.isFinishedAt(position.positionMs, position.durationMs)) return DevicePositions(others)
        return DevicePositions((listOf(position) + others).take(MAX_KEPT))
    }

    /** Without [videoIds] (marked watched or unwatched by hand). */
    fun without(videoIds: Collection<String>): DevicePositions = DevicePositions(positions.filter { it.videoId !in videoIds })

    /** Without any of [contentId]'s (removed from Continue Watching). */
    fun withoutTitle(contentId: String): DevicePositions = DevicePositions(positions.filter { it.contentId != contentId })

    companion object {
        const val MAX_KEPT = 200
    }
}

/**
 * Two places to resume from, far enough apart to ask about: this device's own, and the newer one
 * from [source] ("trakt", "fetch_website", "plex", …) that resuming would use. The other one is in
 * [otherMs], placed with this device's length when its source only gave a percentage.
 */
data class ResumeChoice(val deviceMs: Long, val otherMs: Long, val source: String)

/**
 * When to ask which position to resume from (#937, the Android TV's `ResumeConflictPolicy`). The
 * newest position wins, as always; this only says when the two differ enough to offer both.
 */
object ResumeChoices {
    /** Positions this close together aren't worth a question. */
    const val MIN_DIFFERENCE_MS = 2L * 60_000L

    fun differ(deviceMs: Long, otherMs: Long): Boolean = abs(deviceMs - otherMs) > MIN_DIFFERENCE_MS

    /** The choice for [videoId], or null when there's nothing to ask: its position is this device's, or they agree. */
    fun choice(file: ProgressFile, positions: DevicePositions, videoId: String): ResumeChoice? {
        val entry = file.entries.firstOrNull { it.videoId == videoId && !it.upNext } ?: return null
        val source = entry.source ?: return null
        val device = positions[videoId] ?: return null
        val seconds = WatchHistory.resumeSeconds(file, videoId)
        val otherMs = when {
            seconds != null -> seconds * 1_000
            else -> {
                val percent = WatchHistory.resumeStart(file, videoId)?.removeSuffix("%")?.toDoubleOrNull() ?: return null
                (device.durationMs * percent / 100).toLong()
            }
        }
        if (!differ(device.positionMs, otherMs)) return null
        return ResumeChoice(device.positionMs, otherMs, source)
    }
}
