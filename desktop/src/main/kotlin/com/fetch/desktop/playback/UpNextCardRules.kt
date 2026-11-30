package com.fetch.desktop.playback

/**
 * The next-episode card in the built-in player (#764). As on TV it shows whether autoplay is on or
 * off: with autoplay it counts down to the next episode starting by itself; without, it only
 * offers it (Play, or the Next button and N key), and nothing advances on its own.
 */
object UpNextCardRules {
    /** The card on screen: [secondsLeft] in the file, and whether it counts down to an automatic start. */
    data class Card(val secondsLeft: Int, val countsDown: Boolean)

    /**
     * The card at ([positionSec], [durationSec]), or null. [hasNext]: an aired next episode;
     * [dismissed]: the viewer closed the card for this episode; [thresholdReached]: the
     * next-episode threshold (Settings › Up Next, the credits); [advancesAutomatically]: see
     * [advancesAutomatically].
     */
    fun card(
        hasNext: Boolean,
        dismissed: Boolean,
        thresholdReached: Boolean,
        advancesAutomatically: Boolean,
        positionSec: Double,
        durationSec: Double
    ): Card? {
        if (!hasNext || dismissed || !thresholdReached) return null
        return Card((durationSec - positionSec).toInt().coerceAtLeast(0), countsDown = advancesAutomatically)
    }

    /**
     * Whether the next episode starts by itself: autoplay is on and the sleep timer isn't set to
     * stop at the end of this title.
     */
    fun advancesAutomatically(autoplay: Boolean, sleepTimerStopsAtEnd: Boolean): Boolean = autoplay && !sleepTimerStopsAtEnd
}

/** Live streams in the built-in player (#764): no seek bar of length zero. */
object LivePlayback {
    /**
     * Whether what plays is live: a channel, or a stream that has started and still has no
     * length. Before it starts the length isn't known yet, so it isn't called live.
     */
    fun isLive(durationSec: Double, started: Boolean, contentType: String?): Boolean =
        contentType.equals("channel", ignoreCase = true) || (started && durationSec <= 0.0)

    /** The seek bar and ±10 s show for a file with a length that mpv can seek in. */
    fun canSeek(isLive: Boolean, seekable: Boolean, durationSec: Double): Boolean = seekable && (!isLive || durationSec > 0.0)
}

/**
 * Held ←/→ scrub faster the longer they're held, as the TV's `PlayerScrubRates` (#764): a tap
 * and the first repeats move [baseStepSec]; a held key ramps to 20, 30, then 60 seconds a step.
 * The desktop gets no repeat count with its key events, so a press that comes within
 * [repeatGapMs] of the last one the same way counts as a repeat.
 */
class ScrubRamp(private val baseStepSec: Double = 10.0, private val repeatGapMs: Long = REPEAT_GAP_MS) {
    private var lastForward: Boolean? = null
    private var lastAtMs = 0L
    private var repeats = 0

    /** The signed seconds one press at [nowMs] seeks. */
    fun press(forward: Boolean, nowMs: Long): Double {
        repeats = if (lastForward == forward && nowMs - lastAtMs in 0..repeatGapMs) repeats + 1 else 0
        lastForward = forward
        lastAtMs = nowMs
        val step = stepSec(repeats, baseStepSec)
        return if (forward) step else -step
    }

    /** The key was let go: the next press starts from the base step. */
    fun release() {
        lastForward = null
        repeats = 0
    }

    companion object {
        /** Auto-repeat runs at 25 to 40 ms; a tap rarely comes within this of the last. */
        const val REPEAT_GAP_MS = 150L

        /** The step after [repeatCount] repeats: the TV's thresholds (3, 8, 15), never below [baseStepSec]. */
        fun stepSec(repeatCount: Int, baseStepSec: Double = 10.0): Double {
            val ramp = when {
                repeatCount >= 15 -> 60.0
                repeatCount >= 8 -> 30.0
                repeatCount >= 3 -> 20.0
                else -> return baseStepSec
            }
            return maxOf(baseStepSec, ramp)
        }
    }
}
