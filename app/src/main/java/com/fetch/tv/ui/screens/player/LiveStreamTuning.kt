package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException

/**
 * How ExoPlayer plays a live stream (#752): how close to the edge it sits, how it catches up, and
 * what it does when it falls out of the live window.
 */
object LiveStreamTuning {
    /**
     * Speed range ExoPlayer may use to hold the target offset. A percent either way is inaudible and
     * keeps a stream that drifted (a rebuffer, a slow link) near the edge instead of drifting further
     * behind until it falls out of the window.
     */
    const val MIN_PLAYBACK_SPEED = 0.97f
    const val MAX_PLAYBACK_SPEED = 1.03f

    /**
     * Falling behind the window is recovered by jumping back to the edge, this many times in a row
     * before the stream counts as failed. The count starts again once playback has been steady.
     */
    const val MAX_BEHIND_LIVE_WINDOW_RECOVERIES = 3

    /**
     * Set on every item: ExoPlayer ignores it unless the timeline says the item is live, and a guide
     * channel and a live sports stream from an addon both use the same HLS URLs as VOD, so the item
     * can't be told apart until it loads. The target offset is left to the manifest
     * (`EXT-X-SERVER-CONTROL` / `ServiceDescription`), which knows its own segment length; a fixed
     * offset shorter than three segments rebuffers.
     */
    fun liveConfiguration(): MediaItem.LiveConfiguration =
        MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(C.TIME_UNSET)
            .setMinPlaybackSpeed(MIN_PLAYBACK_SPEED)
            .setMaxPlaybackSpeed(MAX_PLAYBACK_SPEED)
            .build()

    /**
     * Whether [errorCode] is a live stream that fell behind its window and should jump back to the
     * edge and re-prepare, rather than go through the format probe or the failover chain.
     */
    fun recoversBehindLiveWindow(errorCode: Int, recoveriesSoFar: Int): Boolean =
        errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
            recoveriesSoFar < MAX_BEHIND_LIVE_WINDOW_RECOVERIES

    /**
     * A live channel that reaches its end (a plain MPEG-TS feed that drops, an HLS playlist that
     * stops updating) didn't finish: a live stream has no end to watch to. It is opened again at the
     * live edge this many times in a row, waiting a little longer each time, before it fails over to
     * another source or shows the error. The count starts again once playback has been steady.
     */
    const val MAX_LIVE_END_RECONNECTS = 3

    /** Whether a live stream that ended after [reconnectsSoFar] reconnects in a row is opened again. */
    fun reconnectsEndedLiveStream(reconnectsSoFar: Int): Boolean = reconnectsSoFar < MAX_LIVE_END_RECONNECTS

    /** How long to wait before reconnect [reconnectsSoFar] + 1: 1 s, then 2 s, then 4 s. */
    fun liveEndReconnectDelayMs(reconnectsSoFar: Int): Long =
        LIVE_END_RECONNECT_BASE_DELAY_MS shl reconnectsSoFar.coerceIn(0, MAX_LIVE_END_RECONNECTS)

    private const val LIVE_END_RECONNECT_BASE_DELAY_MS = 1_000L
}
