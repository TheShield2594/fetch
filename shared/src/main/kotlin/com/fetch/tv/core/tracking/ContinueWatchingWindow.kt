package com.fetch.tv.core.tracking

import com.fetch.tv.domain.model.WatchProgress

/**
 * Whether a next-up card belongs inside the Continue Watching window.
 *
 * [cutoffEpochMs] is the active tracking provider's cutoff (null means no window: "All time",
 * or a provider without one). A card is inside when its sort timestamp (the release time for a
 * release alert, the last-watched time otherwise) is at or after the cutoff. Release alerts are
 * always kept: a new episode of an older show is news, whatever the window.
 */
fun isNextUpWithinContinueWatchingWindow(
    sortTimestamp: Long,
    isReleaseAlert: Boolean,
    cutoffEpochMs: Long?
): Boolean = cutoffEpochMs == null || isReleaseAlert || sortTimestamp >= cutoffEpochMs

/**
 * The progress rows Continue Watching works from: those inside the window ([cutoffEpochMs]),
 * newest first.
 *
 * Rows [isInProgress] accepts (paused playback) and the other rows (completed history, used as
 * next-up seeds) are capped separately, at [maxInProgressItems] and [maxOtherItems], newest
 * kept: a burst of completed history rows can't push a genuinely paused item out, and the total
 * stays bounded.
 */
fun selectRecentContinueWatchingProgress(
    items: List<WatchProgress>,
    cutoffEpochMs: Long?,
    maxOtherItems: Int,
    maxInProgressItems: Int = maxOtherItems,
    isInProgress: (WatchProgress) -> Boolean
): List<WatchProgress> {
    val otherLimit = maxOtherItems.coerceAtLeast(0)
    val inProgressLimit = maxInProgressItems.coerceAtLeast(0)
    var othersKept = 0
    var inProgressKept = 0
    return items
        .asSequence()
        .filter { progress -> cutoffEpochMs == null || progress.lastWatched >= cutoffEpochMs }
        .sortedByDescending { it.lastWatched }
        .filter { progress ->
            when {
                isInProgress(progress) -> if (inProgressKept < inProgressLimit) {
                    inProgressKept++
                    true
                } else {
                    false
                }
                othersKept < otherLimit -> {
                    othersKept++
                    true
                }
                else -> false
            }
        }
        .toList()
}
