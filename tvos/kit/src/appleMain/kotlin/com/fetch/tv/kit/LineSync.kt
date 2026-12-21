package com.fetch.tv.kit

import com.fetch.tv.ui.screens.player.SubtitleLineSync
import com.fetch.tv.ui.screens.player.SubtitleSyncCue
import com.fetch.tv.ui.screens.player.selectAutoSyncVisibleCues

/** A line of a subtitle file, for the player's Sync Line. */
class SubtitleLineSummary(val startTimeMs: Long, val endTimeMs: Long, val text: String)

internal fun SubtitleSyncCue.toSummary() = SubtitleLineSummary(startTimeMs, endTimeMs, text)

/**
 * The player's Sync Line, by the Android TV's rules (shared [SubtitleLineSync]): the lines listed
 * around the moment Sync was pressed, and the delay the line picked sets.
 */
object LineSyncs {
    /** Where the file's own timeline was at [captureMs] with [currentDelayMs] applied. */
    fun anchorMs(captureMs: Long, currentDelayMs: Long): Long = SubtitleLineSync.anchorMs(captureMs, currentDelayMs)

    /** The lines within three minutes of [anchorMs], at most 90, nearest first when there are more. */
    fun visibleLines(lines: List<SubtitleLineSummary>, anchorMs: Long): List<SubtitleLineSummary> {
        val cues = lines.map { SubtitleSyncCue(it.startTimeMs, it.endTimeMs, it.text) }
        val kept = selectAutoSyncVisibleCues(cues, anchorMs).toSet()
        // The same lines, as the app passed them.
        return lines.filterIndexed { index, _ -> cues[index] in kept }
    }

    /** The subtitle delay in milliseconds that shows the line starting at [cueStartTimeMs] at [captureMs]. */
    fun delayForLine(captureMs: Long, cueStartTimeMs: Long): Int = SubtitleLineSync.delayForLine(captureMs, cueStartTimeMs)
}
