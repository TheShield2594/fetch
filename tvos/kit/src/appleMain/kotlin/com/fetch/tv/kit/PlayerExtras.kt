package com.fetch.tv.kit

import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.data.skip.PlaybackExtras

/** The profile's Up Next settings, synced from the website as on the Android TV app. */
class PlayerExtrasSummary(
    /** The next episode starts by itself when the Up Next countdown runs out. */
    val autoPlayNextEpisode: Boolean,
    /** How long the countdown runs, 3 to 15 seconds. */
    val countdownSeconds: Int,
)

/**
 * One playback's skip segments and Up Next timing. The player asks [at] every time the position
 * moves and does what it says.
 */
class PlaybackExtrasSession internal constructor(private val extras: PlaybackExtras) {
    /** How many skippable parts were found (0 when none of the providers knows the title). */
    val segmentCount: Int get() = extras.segments.size

    fun at(positionSec: Double, durationSec: Double): PlaybackMoment {
        val state = extras.at(positionSec, durationSec)
        val button = state.button
        return PlaybackMoment(
            autoSkip = state.autoSkipTo != null,
            autoSkipTarget = state.autoSkipTo ?: 0.0,
            autoSkipNote = state.autoSkipped?.let { "Skipped ${noun(it.kind)}" } ?: "",
            hasButton = button != null,
            buttonLabel = button?.label ?: "",
            buttonTarget = button?.targetSec ?: 0.0,
            buttonStart = button?.segment?.startSec ?: 0.0,
            buttonAutoHideMs = button?.autoHideMs ?: 0,
            upNext = state.upNext,
            countdownMayStart = state.countdownMayStart,
        )
    }

    private fun noun(kind: SkipSegmentKind): String = when (kind) {
        SkipSegmentKind.INTRO -> "intro"
        SkipSegmentKind.RECAP -> "recap"
        SkipSegmentKind.OUTRO -> "ending"
        SkipSegmentKind.MOVIE_CREDITS -> "credits"
        SkipSegmentKind.POST_CREDITS, SkipSegmentKind.OTHER -> "segment"
    }
}

/** What the player does at one position. */
class PlaybackMoment(
    /** Seek to [autoSkipTarget] now: a segment the profile skips automatically began. */
    val autoSkip: Boolean,
    val autoSkipTarget: Double,
    /** "Skipped intro", to show briefly. */
    val autoSkipNote: String,
    /** The Skip button shows (until it hides itself after [buttonAutoHideMs]). */
    val hasButton: Boolean,
    val buttonLabel: String,
    val buttonTarget: Double,
    /** Where its segment starts: a new value is a new segment, whose button shows afresh. */
    val buttonStart: Double,
    val buttonAutoHideMs: Int,
    /** The Up Next card shows. */
    val upNext: Boolean,
    /** Its countdown may run (with autoplay on). */
    val countdownMayStart: Boolean,
)
