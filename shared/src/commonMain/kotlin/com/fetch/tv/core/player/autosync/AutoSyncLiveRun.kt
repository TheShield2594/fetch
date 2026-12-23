package com.fetch.tv.core.player.autosync

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One subtitle file Auto Sync can show: where it came from, its text and its lines. */
class AutoSyncCandidate(val url: String, val raw: String, val cues: List<Cue>)

/**
 * Auto Sync against a text subtitle track inside the video, as mpv shows it hidden: the caller
 * hands over what mpv says a few times a second ([observe]) and, when that says so, asks for a
 * comparison ([compare]). It goes as the desktop's Auto Sync does: the first confident timing is
 * used (with [thorough], once two in a row agree), a clearly better one found later replaces it,
 * and halfway to giving up the other subtitles in the language ([alternatives]) are tried.
 */
class AutoSyncLiveRun(
    private val target: AutoSyncCandidate,
    private val thorough: Boolean,
    private val alternatives: suspend () -> List<AutoSyncCandidate>,
    private val context: CoroutineContext = Dispatchers.Default
) {
    sealed interface Step {
        /** Show [candidate] with its times moved by [map]; [switched] when it isn't the subtitle chosen. */
        class Apply(val candidate: AutoSyncCandidate, val map: TimeMap, val switched: Boolean) : Step

        /** Nothing matched: the subtitle stays as it is. */
        data object Failed : Step
    }

    private val live = LiveReference()
    private var checkpoint = AutoSyncAligner.MIN_REFERENCE_CUES
    private var previous: RetimeResult? = null
    private var applied: TimeMap? = null
    private var reapplied = 0
    private var alternativesTried = false
    private var comparing = false

    /** Nothing more to compare: the caller can stop asking. */
    var finished = false
        private set

    /**
     * Playback is at [positionMs], and the video's own subtitle shows [text] from [startSec] to
     * [endSec] (null when none shows). True when enough was seen for a [compare].
     */
    fun observe(positionMs: Long, startSec: Double?, endSec: Double?, text: String?): Boolean {
        if (finished) return false
        live.tick(positionMs)
        live.observe(startSec, endSec, text)
        if (comparing || live.size < checkpoint) return false
        if (!AutoSyncAligner.enoughReference(live.cues())) {
            checkpoint = live.size + 1
            return false
        }
        return true
    }

    /** Compares what was seen so far; null when there's nothing to do yet. */
    suspend fun compare(): Step? {
        if (finished || comparing) return null
        comparing = true
        try {
            return step(live.cues(), live.spans(), live.size)
        } finally {
            comparing = false
        }
    }

    private suspend fun step(cues: List<Cue>, spans: List<Span>, seen: Int): Step? {
        val result = withContext(context) { AutoSyncRetimer.retime(cues, spans, target.cues) }
        val current = applied
        if (current != null) return improve(current, result, cues, spans, seen)

        val confident = result?.takeIf { it.confident }
        val accepted = if (thorough) confident?.takeIf { agrees(previous, it, cues, spans) } else confident
        previous = result
        if (accepted != null) {
            applied = accepted.map
            checkpoint = seen + WATCH_ON_CUES
            return Step.Apply(target, accepted.map, switched = false)
        }
        checkpoint = seen + RETRY_CUES
        if (seen >= ALTERNATIVES_CUES && !alternativesTried && confident == null) {
            alternativesTried = true
            bestAlternative(cues, spans)?.let {
                finished = true
                return it
            }
        }
        if (seen >= GIVE_UP_CUES) {
            finished = true
            return Step.Failed
        }
        return null
    }

    /** Watching on after a match: a clearly better timing for what's still to come replaces it. */
    private fun improve(current: TimeMap, result: RetimeResult?, cues: List<Cue>, spans: List<Span>, seen: Int): Step? {
        checkpoint = seen + WATCH_ON_CUES
        val from = (spans.lastOrNull()?.startMs ?: cues.first().startMs) - 60_000
        val to = target.cues.last().endMs
        val better = result?.takeIf { it.confident && it.map.maxDifference(current, from.coerceAtLeast(0), to) > BETTER_BY_MS }
        if (better != null) {
            applied = better.map
            reapplied++
        }
        if (seen >= WATCH_ON_MAX_CUES || reapplied >= MAX_REAPPLIED) finished = true
        return better?.let { Step.Apply(target, it.map, switched = false) }
    }

    private suspend fun bestAlternative(cues: List<Cue>, spans: List<Span>): Step.Apply? {
        val others = alternatives()
        return withContext(context) {
            others.mapNotNull { other -> AutoSyncRetimer.retime(cues, spans, other.cues)?.takeIf { it.confident }?.let { other to it } }
                .maxByOrNull { it.second.quality }
                ?.let { (other, result) -> Step.Apply(other, result.map, switched = true) }
        }
    }

    private fun agrees(a: RetimeResult?, b: RetimeResult, cues: List<Cue>, spans: List<Span>): Boolean {
        if (a == null || !a.confident) return false
        val from = spans.firstOrNull()?.startMs ?: cues.first().startMs
        val to = spans.lastOrNull()?.endMs ?: cues.last().endMs
        return a.map.maxDifference(b.map, from, to) <= AGREE_WITHIN_MS
    }

    companion object {
        /** How often mpv is asked what its hidden track shows. */
        const val POLL_MS = 250

        private const val RETRY_CUES = 15
        private const val WATCH_ON_CUES = 40
        private const val ALTERNATIVES_CUES = 60
        private const val GIVE_UP_CUES = 150
        private const val WATCH_ON_MAX_CUES = 600
        private const val MAX_REAPPLIED = 3
        private const val AGREE_WITHIN_MS = 150L
        private const val BETTER_BY_MS = 250L
    }
}
