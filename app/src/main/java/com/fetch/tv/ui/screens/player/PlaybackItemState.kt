@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

/** Which title, and which episode of it, a [PlaybackItemState] belongs to. */
internal data class PlaybackItemKey(
    val videoId: String?,
    val season: Int?,
    val episode: Int?
)

/**
 * State that belongs to one playback item, the episode or film on screen (#777). It is replaced
 * as a whole when the item changes, instead of field by field, so nothing from the last episode
 * can leak into the next and nothing a retry of the same item depends on is wiped by the retry.
 *
 * - [job] parents the item's own coroutines (see [PlayerRuntimeController.itemScope]); replacing
 *   the item cancels them, so a late result for the old episode never lands on the new one.
 * - The completion flags say whether this item has been marked watched. They outlive re-inits and
 *   source switches of the same item.
 * - [attempt] holds the retry budgets of one stream. Automatic retries of that stream reuse it,
 *   so a retry cannot refill the budget that allowed it; a different stream gets a fresh one.
 */
internal class PlaybackItemState(
    val key: PlaybackItemKey,
    /** Bumped for every new item; a save that captured an older value no longer owns the flags. */
    val generation: Long,
    parent: Job?
) {
    val job: Job = SupervisorJob(parent)

    /**
     * Bumped when the item is started over. A save that began before the restart still stores
     * the finished pass, but no longer owns the completion flags of the new one.
     */
    var passGeneration: Long = 0L

    var hasMarkedCompleted: Boolean = false
    /** The completion mark came from the natural end, so later in-progress saves are stale. */
    var completionIsFinal: Boolean = false

    var attempt: PlaybackAttemptState = PlaybackAttemptState(streamUrl = null)
        private set

    /** The retry budgets for [streamUrl]: the current ones for the same stream, fresh ones for another. */
    fun attemptFor(streamUrl: String?): PlaybackAttemptState {
        if (attempt.streamUrl != streamUrl) attempt = PlaybackAttemptState(streamUrl)
        return attempt
    }

    /** Budgets back to full for the same stream, for an explicit Retry or a stream the user picked again. */
    fun resetAttempt() {
        attempt = PlaybackAttemptState(attempt.streamUrl)
    }

    fun cancel() = job.cancel()
}

/** The retry budgets of one stream of a [PlaybackItemState]. */
internal class PlaybackAttemptState(val streamUrl: String?) {
    var timeoutRecoveryAttempts: Int = 0
    var hasRetriedAfter416: Boolean = false
    var hasRetriedAfterUnexpectedNpe: Boolean = false
    var hasRetriedAfterMediaPeriodHolderCrash: Boolean = false
    /** Jumps back to the live edge in a row; cleared once playback has been steady (#752). */
    var behindLiveWindowRecoveries: Int = 0
    /**
     * Reopenings of a live stream that ended or lost its connection, in a row; cleared once
     * playback has been steady.
     */
    var liveReconnects: Int = 0
}

/** A scope for work that belongs to [item] alone; it ends when the item is replaced. */
internal fun CoroutineScope.childScopeFor(item: PlaybackItemState): CoroutineScope =
    CoroutineScope(coroutineContext + item.job)

/**
 * State that belongs to one build of the player for a stream (#945), unlike [PlaybackAttemptState]
 * (retry budgets, kept across automatic retries) and [PlaybackItemState] (kept for the episode).
 * Each re-init starts a fresh one.
 */
internal class PlayerInitAttempt {
    var experimentalDv7ToDv81Active: Boolean = false
    var vc1TrackSelectionBypassActive: Boolean = false
    var safeAudioModeActive: Boolean = false
    var audioDisabled: Boolean = false
    var attemptedDv7ToDv81: Boolean = false
    var dv7ToDv81LastProbeReason: String? = null
    var initializationStartedAtMs: Long = 0L
    var hasVideoTrack: Boolean = false
    var videoTrackIsLikelyVc1: Boolean = false
    var videoTrackMimeType: String? = null
    var videoTrackCodecs: String? = null
    var videoTrackWidth: Int = 0
    var videoTrackHeight: Int = 0
    var videoTrackBitrate: Int = -1
    var videoTrackColorTransfer: Int? = null
    var videoTrackSelected: Boolean = false
    var videoTrackBestSupport: Int = C.FORMAT_UNSUPPORTED_TYPE
    var lastLoggedVideoTrackSignature: String? = null
}

/** One stream of one item, as [PlayerRuntimeController.initializePlayer] builds it (#945). */
internal data class PlayerInitKey(val itemGeneration: Long, val streamUrl: String) {
    /**
     * Whether a build for this key keeps the user's pause: only when the player was last built
     * for the same stream of the same item, i.e. this is a retry or re-init of what was on screen.
     */
    fun keepsUserPause(previous: PlayerInitKey?, userPausedManually: Boolean): Boolean =
        userPausedManually && previous == this
}
