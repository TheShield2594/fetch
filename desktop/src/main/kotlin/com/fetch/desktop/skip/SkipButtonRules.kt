package com.fetch.desktop.skip

import com.fetch.tv.core.player.PostCreditsTarget
import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.player.SkipSegmentRules
import com.fetch.tv.core.player.SkipSpan

/**
 * The TV's Skip button rules (SkipIntroButton, SkipIntroVisibilityRules): which segment it's
 * for, what it says, where it goes and how long it stays up.
 */
object SkipButtonRules {
    // The rules themselves are shared with the TV (`:shared`'s SkipSegmentRules, #1446); these
    // read a Segment into the shared kinds and keep the desktop's wording.

    /** The button's shortest time on screen when left alone, in ms. */
    const val AUTO_HIDE_MS = SkipSegmentRules.AUTO_HIDE_MS

    /** Its longest: long credits must not keep it up for minutes. */
    const val MAX_AUTO_HIDE_MS = SkipSegmentRules.MAX_AUTO_HIDE_MS

    /** More than this after an episode's credits counts as a scene after them. */
    const val POST_OUTRO_GAP_SEC = SkipSegmentRules.POST_CREDITS_GAP_SEC

    private fun Segment.span(): SkipSpan = SkipSpan(
        kind = when (type) {
            SegmentType.INTRO -> SkipSegmentKind.INTRO
            SegmentType.RECAP -> SkipSegmentKind.RECAP
            SegmentType.OUTRO -> SkipSegmentKind.OUTRO
            SegmentType.MOVIE_CREDITS -> SkipSegmentKind.MOVIE_CREDITS
            SegmentType.POST_CREDITS -> SkipSegmentKind.POST_CREDITS
        },
        startSec = startSec,
        endSec = endSec,
    )

    /** The segment playing at [position] that the button is for: never a post-credits scene. */
    fun active(segments: List<Segment>, position: Double): Segment? =
        SkipSegmentRules.active(segments, position) { it.span() }

    /**
     * The post-credits scene skipping [segment] (credits) lands on: IntroDB's own after it, or,
     * when the file goes on more than five seconds after the credits, what's left. Null otherwise.
     */
    fun followingPostCredits(segment: Segment, segments: List<Segment>, duration: Double): Segment? =
        when (val scene = SkipSegmentRules.followingPostCredits(segment, segments, duration) { it.span() }) {
            is PostCreditsTarget.Reported -> scene.segment
            is PostCreditsTarget.Guessed ->
                Segment(SegmentType.POST_CREDITS, scene.startSec, scene.endSec, provider = "heuristic")
            null -> null
        }

    /** Where Skip goes: the post-credits scene's start when there is one, else the segment's end. */
    fun target(segment: Segment, segments: List<Segment>, duration: Double): Double {
        val scene = followingPostCredits(segment, segments, duration)
        val to = scene?.startSec ?: segment.targetSec
        return if (duration > 0) to.coerceAtMost(duration) else to
    }

    /** The TV's wording: Skip Intro, Skip Recap, Skip Ending, Skip Credits, Skip to Post-Credits. */
    fun label(segment: Segment, targetsPostCredits: Boolean): String {
        segment.label?.let { return "Skip $it" }
        return when (segment.type) {
            SegmentType.INTRO -> "Skip Intro"
            SegmentType.RECAP -> "Skip Recap"
            SegmentType.OUTRO -> if (targetsPostCredits) "Skip to Post-Credits" else "Skip Ending"
            SegmentType.MOVIE_CREDITS -> if (targetsPostCredits) "Skip to Post-Credits" else "Skip Credits"
            SegmentType.POST_CREDITS -> "Skip"
        }
    }

    /**
     * Shown while a segment plays, unless dismissed (then only with the controls), and after its
     * countdown ran out only while the controls are up.
     */
    fun visible(hasActive: Boolean, dismissed: Boolean, controlsVisible: Boolean, autoHidden: Boolean): Boolean =
        SkipSegmentRules.visible(hasActive, dismissed, controlsVisible, autoHidden)

    /** How long the button stays up when left alone: the segment's length, between 10 s and 2 minutes. */
    fun autoHideMs(segment: Segment?): Int = SkipSegmentRules.autoHideMs(segment?.span())
}
