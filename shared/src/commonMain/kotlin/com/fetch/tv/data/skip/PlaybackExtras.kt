package com.fetch.tv.data.skip

import com.fetch.tv.core.player.NextEpisodeCardRules
import com.fetch.tv.core.player.PlayerExtrasSettings
import com.fetch.tv.core.player.PostCreditsTarget
import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.player.SkipSegmentRules

/**
 * What the player does at a position, for a player that has no rules of its own (the Apple
 * TV's): skip a segment now, show the Skip button, show Up Next and let its countdown run. The
 * rules are the shared ones the TV and desktop use ([SkipSegmentRules], [NextEpisodeCardRules]).
 */
class PlaybackExtras(
    val segments: List<SkipSegment>,
    val settings: PlayerExtrasSettings,
    /** There is a next episode to go on to. */
    private val hasNext: Boolean,
) {
    private val planner = SkipPlanner(segments, settings.autoSkip)

    /** The Skip button, for [segment]. */
    data class Button(val segment: SkipSegment, val label: String, val targetSec: Double, val autoHideMs: Int)

    data class State(
        /** Seek here now: an auto-skipped segment began. */
        val autoSkipTo: Double?,
        /** The segment [autoSkipTo] skips. */
        val autoSkipped: SkipSegment?,
        val button: Button?,
        /** The Up Next card shows. */
        val upNext: Boolean,
        /** Its countdown may run (with autoplay on). */
        val countdownMayStart: Boolean,
    )

    fun at(positionSec: Double, durationSec: Double): State {
        val skipped = planner.at(positionSec)
        val skipTo = skipped?.let { target(it, durationSec) }?.takeIf { it > positionSec }
        val active = if (settings.skipButton) SkipSegmentRules.active(segments, positionSec) { it.span } else null
        val button = active?.let { segment ->
            val scene = SkipSegmentRules.followingPostCredits(segment, segments, durationSec) { it.span }
            Button(segment, label(segment, scene != null), target(segment, durationSec), SkipSegmentRules.autoHideMs(segment.span))
        }
        val (credits, scene) = creditsAndScene(durationSec)
        val upNext = hasNext && NextEpisodeCardRules.shouldShow(positionSec, durationSec, credits, scene, settings.threshold)
        val countdown = upNext && NextEpisodeCardRules.countdownMayStart(positionSec, durationSec, credits, scene, settings.threshold, settings.countdownSeconds)
        return State(skipTo, skipped.takeIf { skipTo != null }, button, upNext, countdown)
    }

    /** Where skipping [segment] goes: the post-credits scene's start when there is one, else its end. */
    fun target(segment: SkipSegment, durationSec: Double): Double {
        val to = when (val scene = SkipSegmentRules.followingPostCredits(segment, segments, durationSec) { it.span }) {
            is PostCreditsTarget.Reported -> scene.segment.startSec
            is PostCreditsTarget.Guessed -> scene.startSec
            null -> segment.targetSec
        }
        return if (durationSec > 0) to.coerceAtMost(durationSec) else to
    }

    private fun creditsAndScene(durationSec: Double): Pair<List<NextEpisodeCardRules.Credits>, NextEpisodeCardRules.PostCreditsScene?> {
        val credits = segments.filter { it.kind == SkipSegmentKind.OUTRO && it.endSec > it.startSec }
        val latest = credits.maxByOrNull { it.endSec }
        val scene = latest?.let { SkipSegmentRules.followingPostCredits(it, segments, durationSec) { s -> s.span } }?.let {
            when (it) {
                is PostCreditsTarget.Reported -> NextEpisodeCardRules.PostCreditsScene(it.segment.startSec, it.segment.endSec, guessed = false)
                is PostCreditsTarget.Guessed -> NextEpisodeCardRules.PostCreditsScene(it.startSec, it.endSec, guessed = true)
            }
        }
        return credits.map { NextEpisodeCardRules.Credits(it.startSec, it.endSec) } to scene
    }

    companion object {
        /** The TV's wording: Skip Intro, Skip Recap, Skip Ending, Skip Credits, Skip to Post-Credits. */
        fun label(segment: SkipSegment, targetsPostCredits: Boolean): String = when (segment.kind) {
            SkipSegmentKind.INTRO -> "Skip Intro"
            SkipSegmentKind.RECAP -> "Skip Recap"
            SkipSegmentKind.OUTRO -> if (targetsPostCredits) "Skip to Post-Credits" else "Skip Ending"
            SkipSegmentKind.MOVIE_CREDITS -> if (targetsPostCredits) "Skip to Post-Credits" else "Skip Credits"
            SkipSegmentKind.POST_CREDITS, SkipSegmentKind.OTHER -> "Skip"
        }
    }
}
