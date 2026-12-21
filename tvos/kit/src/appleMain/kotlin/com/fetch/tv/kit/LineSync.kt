package com.fetch.tv.kit

import com.fetch.tv.ui.screens.player.SubtitleLineSync
import com.fetch.tv.ui.screens.player.SubtitleSyncCue
import com.fetch.tv.ui.screens.player.selectAutoSyncVisibleCues

/**
 * The player's Sync Line, by the Android TV's rules (shared [SubtitleLineSync]): the lines listed
 * around the moment Sync was pressed, and the delay the line picked sets.
 */
object LineSyncs {
    /** Where the file's own timeline was at [captureMs] with [currentDelayMs] applied. */
    fun anchorMs(captureMs: Long, currentDelayMs: Long): Long = SubtitleLineSync.anchorMs(captureMs, currentDelayMs)

    /** The lines within three minutes of [anchorMs], at most 90, nearest first when there are more. */
    fun visibleLines(lines: List<SubtitleSyncCue>, anchorMs: Long): List<SubtitleSyncCue> = selectAutoSyncVisibleCues(lines, anchorMs)

    /** The subtitle delay in milliseconds that shows the line starting at [cueStartTimeMs] at [captureMs]. */
    fun delayForLine(captureMs: Long, cueStartTimeMs: Long): Int = SubtitleLineSync.delayForLine(captureMs, cueStartTimeMs)
}
