package com.fetch.tv.kit

import com.fetch.tv.core.player.SubtitleLanguages
import com.fetch.tv.core.player.autosync.AutoSyncAligner
import com.fetch.tv.core.player.autosync.AutoSyncCandidate
import com.fetch.tv.core.player.autosync.AutoSyncLiveRun
import com.fetch.tv.core.player.autosync.SubtitleRetimeWriter
import com.fetch.tv.core.player.autosync.TimeMap

/** A subtitle track inside the video, as mpv lists it, for Auto Sync to compare with. */
class AutoSyncTrack(val id: Int, val codec: String?, val language: String?, val forced: Boolean)

/** What Auto Sync does with the subtitle showing. */
class AutoSyncOutcome internal constructor(
    /** Nothing matched: the subtitle stays as it is. */
    val failed: Boolean,
    /** The subtitle to show: the one chosen, or another in its language that fits ([switched]). */
    val url: String,
    val switched: Boolean,
    /** How much later it shows, in milliseconds; 0 with [retimed]. */
    val delayMs: Long,
    /** The subtitle's text with every line moved, when one delay can't fix it; "" otherwise. */
    val retimed: String,
    /** The file name's extension for [retimed]: "srt", "vtt" or "ass". */
    val retimedExtension: String,
    /** "+1.25 s", or "" when the timing already matched. */
    val label: String
)

/**
 * One subtitle's Auto Sync in mpv (shared [AutoSyncLiveRun]): the player reads what mpv's hidden
 * second subtitle shows every [pollMs], hands it to [observe], and asks [compare] when told to.
 */
class AutoSyncSession internal constructor(
    private val run: AutoSyncLiveRun,
    private val toleranceMs: Int,
    private val ask: (suspend () -> AutoSyncOutcome?, (AutoSyncOutcome?) -> Unit) -> FetchRequest
) {
    val pollMs: Int get() = AutoSyncLiveRun.POLL_MS

    /** Nothing more to compare: the player can stop reading. */
    val finished: Boolean get() = run.finished

    /** Playback is at [positionSec]; mpv's `secondary-sub-start`, `-end` and `-text` as it gave them ("" for none). */
    fun observe(positionSec: Double, start: String, end: String, text: String): Boolean =
        run.observe((positionSec * 1_000).toLong(), start.toDoubleOrNull(), end.toDoubleOrNull(), text)

    /** Compares what was seen; null when there's nothing to change yet. */
    fun compare(completion: (AutoSyncOutcome?) -> Unit): FetchRequest = ask({
        when (val step = run.compare()) {
            null -> null
            AutoSyncLiveRun.Step.Failed -> AutoSyncOutcome(true, "", false, 0, "", "", "")
            is AutoSyncLiveRun.Step.Apply -> outcome(step.candidate, step.map, step.switched, toleranceMs)
        }
    }, completion)
}

/** [candidate] moved by [map]: left alone within [toleranceMs], a plain delay when one will do, else re-timed. */
internal fun outcome(candidate: AutoSyncCandidate, map: TimeMap, switched: Boolean, toleranceMs: Int): AutoSyncOutcome? {
    val first = candidate.cues.first().startMs
    val last = candidate.cues.last().endMs
    val small = toleranceMs > 0 && map.maxShift(first, last) <= toleranceMs
    val shift = map.offsetMs.toLong()
    if (small || (map.isConstantShift && shift == 0L)) return AutoSyncOutcome(false, candidate.url, switched, 0, "", "", "")
    if (map.isConstantShift) return AutoSyncOutcome(false, candidate.url, switched, shift, "", "", AutoSyncAligner.label(shift))
    val text = SubtitleRetimeWriter.retime(candidate.raw, map) ?: return null
    val extension = when {
        text.trimStart().startsWith("WEBVTT") -> "vtt"
        text.contains("[Events]", ignoreCase = true) || text.contains("\nDialogue:") -> "ass"
        else -> "srt"
    }
    val from = AutoSyncAligner.label(map.shiftAt(first))
    val to = AutoSyncAligner.label(map.shiftAt(last))
    return AutoSyncOutcome(false, candidate.url, switched, 0, text, extension, if (from == to) from else "$from … $to")
}

object AutoSyncs {
    /** The Android TV's tolerances, in milliseconds: a smaller correction than this isn't made; 0 is Off. */
    val tolerancesMs: List<Int> = listOf(0, 100, 200, 300, 400, 500)

    /** How many other subtitles in the language are tried when the one chosen matches nothing. */
    internal const val MAX_ALTERNATIVES = 8

    /** Text subtitles mpv can show as its hidden second track; image ones (PGS, VobSub) have no lines to read. */
    private val textCodecs = setOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt", "mov_text", "text", "microdvd")

    /**
     * Which of the video's own [tracks] to compare a subtitle in [language] with: a text one,
     * unforced and in that language first, then unforced, then any; its id, or -1 for none.
     */
    fun referenceTrack(tracks: List<AutoSyncTrack>, language: String): Int {
        val usable = tracks.filter { it.codec?.lowercase() in textCodecs }
        val full = usable.filter { !it.forced }
        return (full.firstOrNull { SubtitleLanguages.matches(it.language, language) } ?: full.firstOrNull() ?: usable.firstOrNull())?.id ?: -1
    }

    /** The other subtitles in the language of [selected], in the addons' order. */
    internal fun alternatives(selected: AddonSubtitleSummary?, offered: List<AddonSubtitleSummary>): List<AddonSubtitleSummary> {
        val language = selected?.language?.takeIf { it.isNotBlank() } ?: return emptyList()
        return offered.distinctBy { it.url }
            .filter { it.url != selected.url && SubtitleLanguages.matches(it.language, language) }
            .take(MAX_ALTERNATIVES)
    }
}
