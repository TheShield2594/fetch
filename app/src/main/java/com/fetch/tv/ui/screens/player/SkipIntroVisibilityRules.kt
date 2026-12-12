package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.player.PostCreditsTarget
import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.player.SkipSegmentRules
import com.fetch.tv.core.player.SkipSpan
import com.fetch.tv.data.repository.SkipInterval

// The rules themselves are shared with the desktop player (`:shared`'s SkipSegmentRules, #1446);
// these read a SkipInterval's string type into the shared kinds.

internal const val SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS = SkipSegmentRules.AUTO_HIDE_MS

/** The kind the shared Skip rules see for this interval's provider type. */
internal fun SkipInterval.toSkipSpan(): SkipSpan = SkipSpan(
    kind = when (type) {
        "intro", "op" -> SkipSegmentKind.INTRO
        "recap" -> SkipSegmentKind.RECAP
        in PlayerNextEpisodeRules.OUTRO_SEGMENT_TYPES -> SkipSegmentKind.OUTRO
        "movie-credits" -> SkipSegmentKind.MOVIE_CREDITS
        "post-credits" -> SkipSegmentKind.POST_CREDITS
        else -> SkipSegmentKind.OTHER
    },
    startSec = startTime,
    endSec = endTime,
)

internal fun findActiveSkipInterval(
    intervals: List<SkipInterval>,
    positionMs: Long,
): SkipInterval? = SkipSegmentRules.active(intervals, positionMs / 1000.0) { it.toSkipSpan() }

internal fun nextActiveSkipInterval(
    intervals: List<SkipInterval>,
    positionMs: Long,
): SkipInterval? = findActiveSkipInterval(intervals, positionMs)

internal fun SkipInterval.followingPostCreditsScene(
    intervals: List<SkipInterval>,
    durationMs: Long,
): SkipInterval? =
    when (val scene = SkipSegmentRules.followingPostCredits(this, intervals, durationMs / 1000.0) { it.toSkipSpan() }) {
        is PostCreditsTarget.Reported -> scene.segment
        // Significant content after the credits or outro suggests a post-credits scene.
        is PostCreditsTarget.Guessed -> SkipInterval(
            startTime = scene.startSec,
            endTime = scene.endSec,
            type = "post-credits",
            provider = "heuristic"
        )
        null -> null
    }

internal fun isSkipIntroButtonVisible(
    hasActiveInterval: Boolean,
    dismissed: Boolean,
    controlsVisible: Boolean,
    autoHidden: Boolean,
): Boolean = SkipSegmentRules.visible(hasActiveInterval, dismissed, controlsVisible, autoHidden)

/**
 * Whether the Skip Intro button may accept D-pad focus.
 *
 * While the subtitle selection overlay is open, Skip Intro stays on screen but
 * must not be focusable — otherwise DPAD_DOWN past the last language/track card
 * escapes the overlay onto Skip Intro (#2874).
 */
internal fun isSkipIntroCanFocus(
    subtitleOverlayVisible: Boolean,
): Boolean = !subtitleOverlayVisible

/**
 * How long the button stays up when left alone: the whole segment, or the default for
 * segments shorter than that or with no known end.
 */
internal fun skipIntroAutoHideTimeoutMs(interval: SkipInterval?): Int =
    SkipSegmentRules.autoHideMs(interval?.toSkipSpan())

/** Caps the countdown so long credit segments do not keep the button up for many minutes. */
internal const val MAX_SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS = SkipSegmentRules.MAX_AUTO_HIDE_MS

internal fun skipIntroAutoHideRemainingMs(
    progress: Float,
    totalTimeoutMs: Int = SKIP_INTRO_AUTO_HIDE_TIMEOUT_MS,
): Int = ((1f - progress.coerceIn(0f, 1f)) * totalTimeoutMs).toInt().coerceAtLeast(1)
