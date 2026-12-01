package com.fetch.tv.ui.components

import com.fetch.tv.domain.model.WatchProgress
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** What is left to watch, or null when the duration isn't known. */
internal fun continueWatchingRemainingMs(progress: WatchProgress): Long? {
    val duration = progress.duration
    if (duration <= 0L) return null
    return (duration - effectivePosition(progress)).coerceAtLeast(0L)
}

private fun effectivePosition(progress: WatchProgress): Long = if (progress.position > 0L) {
    progress.position
} else if (progress.duration > 0L && progress.progressPercent != null) {
    // Trakt provides only a percentage without position/duration from playback.
    // Derive position from the explicit percent so remaining time is correct.
    (progress.duration * ((progress.progressPercent ?: 0f) / 100f)).toLong()
} else {
    0L
}

internal fun formatContinueWatchingProgressLabel(
    progress: WatchProgress,
    resumeLabel: String,
    percentWatchedLabel: String,
    hoursMinLeftLabel: String,
    minLeftLabel: String
): String {
    val effectiveDuration = progress.duration
    val effectivePosition = effectivePosition(progress)

    if (effectiveDuration <= 0L) {
        val percentWatched = (progress.progressPercentage * 100f)
            .roundToInt()
            .coerceIn(0, 100)
        return if (percentWatched > 0) {
            percentWatchedLabel.format(percentWatched)
        } else {
            resumeLabel
        }
    }

    val remainingMs = (effectiveDuration - effectivePosition).coerceAtLeast(0)
    val totalMinutes = TimeUnit.MILLISECONDS.toMinutes(remainingMs)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60

    return when {
        hours > 0 -> hoursMinLeftLabel.format(hours, minutes)
        else -> minLeftLabel.format(totalMinutes.coerceAtLeast(1))
    }
}
