package com.fetch.tv.ui.screens.player

import kotlin.math.abs

/**
 * Syncing subtitles to a line, as the Android TV's Sync Line does: Sync is pressed when a line is
 * heard ([captureMs], the video's time then), the file's lines around that moment are listed
 * ([selectAutoSyncVisibleCues]), and the line picked sets the delay ([subtitleDelayForLine]).
 * Moved from the Android TV for the Apple TV (same package).
 */
object SubtitleLineSync {
    /** How long a press takes after the line is heard, taken off the delay. */
    const val REACTION_COMPENSATION_MS = 300L

    /** The delay range both TVs allow: three minutes either way. */
    const val DELAY_MIN_MS = -180_000
    const val DELAY_MAX_MS = 180_000

    /**
     * The subtitle delay, in milliseconds, that shows the line starting at [cueStartTimeMs] when
     * the video was at [captureMs]: positive shows it later.
     */
    fun delayForLine(captureMs: Long, cueStartTimeMs: Long): Int =
        (captureMs - cueStartTimeMs - REACTION_COMPENSATION_MS).coerceIn(DELAY_MIN_MS.toLong(), DELAY_MAX_MS.toLong()).toInt()

    /** Where the file's own timeline was at [captureMs] with [currentDelayMs] applied: the list centres there. */
    fun anchorMs(captureMs: Long, currentDelayMs: Long): Long = (captureMs - currentDelayMs).coerceAtLeast(0L)
}

fun selectAutoSyncVisibleCues(
    cues: List<SubtitleSyncCue>,
    anchorTimeMs: Long,
    marginMs: Long = 180_000L,
    maxVisible: Int = 90
): List<SubtitleSyncCue> {
    if (cues.isEmpty()) return emptyList()
    val sorted = cues.sortedBy { it.startTimeMs }
    val lower = (anchorTimeMs - marginMs).coerceAtLeast(0L)
    val upper = anchorTimeMs + marginMs
    val inWindow = sorted.filter { cue -> cue.startTimeMs in lower..upper }
    if (inWindow.isNotEmpty()) {
        if (inWindow.size <= maxVisible) return inWindow
        val centerIndex = inWindow.indices.minByOrNull { index ->
            abs(inWindow[index].startTimeMs - anchorTimeMs)
        } ?: 0
        return takeCentered(inWindow, centerIndex, maxVisible)
    }

    val nearestIndex = sorted.indices.minByOrNull { index ->
        abs(sorted[index].startTimeMs - anchorTimeMs)
    } ?: 0
    return takeCentered(sorted, nearestIndex, maxVisible)
}

private fun takeCentered(
    items: List<SubtitleSyncCue>,
    centerIndex: Int,
    maxVisible: Int
): List<SubtitleSyncCue> {
    if (items.size <= maxVisible) return items
    val half = maxVisible / 2
    var start = (centerIndex - half).coerceAtLeast(0)
    val end = (start + maxVisible).coerceAtMost(items.size)
    if (end - start < maxVisible) {
        start = (end - maxVisible).coerceAtLeast(0)
    }
    return items.subList(start, end)
}
