@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.fetch.tv.ui.screens.player

import android.util.Log

/**
 * Gives back spare playback memory when the system reports TRIM_MEMORY_RUNNING_CRITICAL while
 * a title plays (#935). Nothing on screen or ahead of the playhead is dropped:
 * - idle chunks pooled by the parallel-range source for the next seek,
 * - ExoPlayer's back buffer (live on the custom load control, at the next rebuild otherwise),
 * - mpv's back demuxer cache.
 * The cost is that a seek back re-reads from the network.
 */
internal fun PlayerRuntimeController.trimPlaybackMemory() {
    if (isReleasingPlayer) return
    val firstTrim = !playbackMemoryTrimmed
    playbackMemoryTrimmed = true

    ParallelRangeDataSource.releaseIdleBuffers()

    currentBitrateAwareLoadControl?.let { loadControl ->
        if (effectiveBackBufferDurationMs != 0) {
            loadControl.setBackBufferDurationOverrideMs(0)
            effectiveBackBufferDurationMs = 0
        }
    }

    if (isUsingMpvEngine()) {
        mpvView?.applyDemuxerCacheLimits(mpvDemuxerCacheLimits())
    }

    if (firstTrim) {
        Log.i(
            PlayerRuntimeController.TAG,
            "MEMORY_TRIM: running critical; dropped idle chunks and back buffer " +
                "(customLoadControl=${currentBitrateAwareLoadControl != null} mpv=${isUsingMpvEngine()})"
        )
    }
}
