package com.fetch.tv.core.player

/** What a skippable segment is, as the Skip button's rules tell them apart. */
enum class SkipSegmentKind {
    INTRO,
    RECAP,

    /** An episode's ending credits. */
    OUTRO,

    /** A movie's end credits. */
    MOVIE_CREDITS,

    /** A scene after the credits: never what the button is for, it's where skipping the credits lands. */
    POST_CREDITS,

    /** Anything else a provider reports; only its times matter. */
    OTHER,
}

/**
 * One segment as the Skip rules see it, whichever app's model it came from: the TV's
 * `SkipInterval` and the desktop's `Segment` both map to this at their edge (#1446).
 */
data class SkipSpan(
    val kind: SkipSegmentKind,
    val startSec: Double,
    val endSec: Double,
) {
    /** A segment that runs to the end of the file, with no known end (Anime-Skip's). */
    val openEnded: Boolean get() = endSec == OPEN_END

    companion object {
        const val OPEN_END = Double.MAX_VALUE
    }
}

/** The post-credits scene skipping the credits lands on: a provider's own, or one guessed from the gap. */
sealed interface PostCreditsTarget<out T> {
    data class Reported<T>(val segment: T) : PostCreditsTarget<T>

    /** More of the file after the credits than a fade-out: taken to be a scene, to the end. */
    data class Guessed(val startSec: Double, val endSec: Double) : PostCreditsTarget<Nothing>
}

/**
 * The Skip button's rules, for the TV and desktop players alike (#1446): which segment it's for,
 * where it goes and how long it stays up. Generic over each app's segment model, read through [span].
 */
object SkipSegmentRules {
    /** The button's shortest time on screen when left alone, in ms. */
    const val AUTO_HIDE_MS = 10_000

    /** Its longest: long credits must not keep it up for minutes. */
    const val MAX_AUTO_HIDE_MS = 120_000

    /** More than this after the credits counts as a scene after them. */
    const val POST_CREDITS_GAP_SEC = 5.0

    /** The segment playing at [positionSec] that the button is for: never a post-credits scene. */
    fun <T> active(segments: List<T>, positionSec: Double, span: (T) -> SkipSpan): T? =
        segments.firstOrNull {
            val s = span(it)
            s.kind != SkipSegmentKind.POST_CREDITS && positionSec >= s.startSec && positionSec < s.endSec
        }

    /**
     * The post-credits scene skipping [segment] (credits) lands on: a reported one after it, or,
     * when the file goes on more than [POST_CREDITS_GAP_SEC] after the credits, what's left.
     * Null for any other segment, or when there is neither.
     */
    fun <T> followingPostCredits(
        segment: T,
        segments: List<T>,
        durationSec: Double,
        span: (T) -> SkipSpan,
    ): PostCreditsTarget<T>? {
        val credits = span(segment)
        if (credits.kind != SkipSegmentKind.MOVIE_CREDITS && credits.kind != SkipSegmentKind.OUTRO) return null
        val reported = segments.filter {
            val scene = span(it)
            scene.kind == SkipSegmentKind.POST_CREDITS && scene.startSec.isFinite() && scene.endSec.isFinite() &&
                scene.startSec >= credits.endSec && scene.endSec > scene.startSec &&
                // A different release can end before the submitted scene does; its start is still playable.
                (durationSec <= 0.0 || scene.startSec < durationSec)
        }.minByOrNull { span(it).startSec }
        if (reported != null) return PostCreditsTarget.Reported(reported)
        if (durationSec > 0.0 && !credits.openEnded && durationSec - credits.endSec > POST_CREDITS_GAP_SEC) {
            return PostCreditsTarget.Guessed(credits.endSec, durationSec)
        }
        return null
    }

    /**
     * Shown while a segment plays, unless dismissed (then only with the controls), and after its
     * countdown ran out only while the controls are up.
     */
    fun visible(hasActive: Boolean, dismissed: Boolean, controlsVisible: Boolean, autoHidden: Boolean): Boolean =
        hasActive && (!dismissed || controlsVisible) && (!autoHidden || controlsVisible)

    /** How long the button stays up when left alone: the segment's length, between 10 s and 2 minutes. */
    fun autoHideMs(segment: SkipSpan?): Int {
        if (segment == null) return AUTO_HIDE_MS
        val length = segment.endSec - segment.startSec
        if (!length.isFinite() || length <= 0.0 || segment.openEnded) return AUTO_HIDE_MS
        return (length * 1000.0).coerceAtMost(MAX_AUTO_HIDE_MS.toDouble()).toInt().coerceAtLeast(AUTO_HIDE_MS)
    }
}
