package com.fetch.desktop.player

import com.fetch.desktop.player.autosync.Cue
import kotlin.math.abs

/**
 * Manual subtitle timing (#764), the TV's "Sync to a line": pause where a line is spoken, pick
 * that line, and the delay becomes the gap between the two.
 */
object SubtitleLineSync {
    /** A press comes a moment after the line starts; the TV allows the same. */
    const val REACTION_MS = 300L

    /** The TV's delay limits, ±3 minutes. */
    const val MAX_DELAY_MS = 180_000L

    /**
     * The delay, in seconds, that puts [cueStartMs] at [capturedVideoMs]: positive shows the
     * subtitles later, as mpv's sub-delay does.
     */
    fun delayFor(capturedVideoMs: Long, cueStartMs: Long): Double {
        val ms = (capturedVideoMs - cueStartMs - REACTION_MS).coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS)
        return ms / 1000.0
    }

    /**
     * The lines to offer: those around where the subtitles stand now ([capturedVideoMs] less the
     * current delay), [before] earlier and [after] later than the nearest one. The nearest comes
     * back as the index to start the list at.
     */
    fun window(cues: List<Cue>, capturedVideoMs: Long, currentDelaySec: Double, before: Int = 10, after: Int = 15): Pair<List<Cue>, Int> {
        val sorted = cues.filter { it.text.isNotBlank() }.sortedBy { it.startMs }
        if (sorted.isEmpty()) return emptyList<Cue>() to 0
        val subtitleTime = capturedVideoMs - (currentDelaySec * 1000).toLong()
        val nearest = sorted.indices.minByOrNull { abs(sorted[it].startMs - subtitleTime) } ?: 0
        val from = (nearest - before).coerceAtLeast(0)
        val to = (nearest + after + 1).coerceAtMost(sorted.size)
        return sorted.subList(from, to) to (nearest - from)
    }

    /** A line as one row: tags and line breaks removed. */
    fun lineText(cue: Cue): String =
        cue.text.replace(Regex("<[^>]+>|\\{[^}]*\\}"), "").replace("\\N", " ").replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
}
