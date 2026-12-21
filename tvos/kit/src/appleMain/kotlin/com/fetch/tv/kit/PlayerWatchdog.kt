package com.fetch.tv.kit

import com.fetch.tv.core.player.MpvMidPlaybackStallPolicy
import com.fetch.tv.core.player.MpvStartupWatchdogPolicy

/**
 * The Android TV's startup and mid-playback stall watchdogs (shared [MpvStartupWatchdogPolicy]
 * and [MpvMidPlaybackStallPolicy]) for one source in one player: the player reads its state every
 * [pollIntervalMs] and passes it in; an answer that isn't null is why the source should be given
 * up on (reopened, or the next one tried). mpv passes its own properties; Apple's player passes
 * what it has buffered ahead as the cache.
 */
class PlayerWatchdog {
    val pollIntervalMs: Long = MpvStartupWatchdogPolicy.POLL_INTERVAL_MS

    private var counters = MpvStartupWatchdogPolicy.Counters()
    private var startupBaselineSec = 0.0
    private var earlyEofTicks = 0
    private var cacheStallTicks = 0
    private var midBaselineSec = 0.0

    /**
     * One poll before the first frame. [idleActive]: mpv has nothing loaded (it gave up on the
     * link). [cacheSec]: seconds buffered ahead, below 0 when it can't be read (the file isn't
     * open yet). [cacheIdle]: the buffer is full and reading stopped. [fileLoaded]: the file is
     * open. Null to keep waiting, else what went wrong: "idle", "stall" or "timeout".
     */
    fun startup(idleActive: Boolean, cacheSec: Double, cacheIdle: Boolean, fileLoaded: Boolean): String? {
        var open = fileLoaded
        var progressing = false
        if (!idleActive && cacheSec >= 0) {
            open = true
            progressing = MpvStartupWatchdogPolicy.cacheIsProgressing(startupBaselineSec, cacheSec)
            startupBaselineSec = MpvStartupWatchdogPolicy.nextCacheBaselineSec(startupBaselineSec, cacheSec)
        }
        val step = MpvStartupWatchdogPolicy.step(
            MpvStartupWatchdogPolicy.Input(
                enabled = true,
                waitingForSurface = false,
                idleActive = idleActive,
                cacheProgressing = progressing,
                counters = counters,
                demuxerOpen = open,
                cacheFull = open && !idleActive && cacheIdle,
            )
        )
        counters = step.counters
        return when (step.action) {
            MpvStartupWatchdogPolicy.Action.Continue -> null
            MpvStartupWatchdogPolicy.Action.IdleError -> "idle"
            MpvStartupWatchdogPolicy.Action.StallTimeout, MpvStartupWatchdogPolicy.Action.SurfaceTimeout -> "stall"
            MpvStartupWatchdogPolicy.Action.AbsoluteTimeout -> "timeout"
        }
    }

    /**
     * One poll after the first frame (not for a live channel). [userPaused]: paused by you, which
     * is never a stall. [pausedForCache]: waiting on the network. [eofReached]: at the end of the
     * file. [cacheSec] as for [startup]. Null to carry on; "early-end" for an end well short of the
     * length (a dropped connection), "stall" for a wait on the network that doesn't move.
     */
    fun midPlayback(
        userPaused: Boolean,
        pausedForCache: Boolean,
        eofReached: Boolean,
        cacheSec: Double,
        positionMs: Long,
        durationMs: Long,
    ): String? {
        var progressing = false
        if (pausedForCache && cacheSec >= 0) {
            progressing = MpvStartupWatchdogPolicy.cacheIsProgressing(midBaselineSec, cacheSec)
            midBaselineSec = MpvStartupWatchdogPolicy.nextCacheBaselineSec(midBaselineSec, cacheSec)
        }
        val step = MpvMidPlaybackStallPolicy.step(
            MpvMidPlaybackStallPolicy.Input(
                enabled = true,
                userPaused = userPaused,
                pausedForCache = pausedForCache,
                eofReached = eofReached,
                cacheProgressing = progressing,
                positionMs = positionMs,
                durationMs = durationMs,
                earlyEofTicks = earlyEofTicks,
                cacheStallTicks = cacheStallTicks,
            )
        )
        earlyEofTicks = step.earlyEofTicks
        cacheStallTicks = step.cacheStallTicks
        return when (step.action) {
            MpvMidPlaybackStallPolicy.Action.Continue -> null
            MpvMidPlaybackStallPolicy.Action.EarlyEof -> {
                midBaselineSec = 0.0
                "early-end"
            }
            MpvMidPlaybackStallPolicy.Action.CacheStall -> {
                midBaselineSec = 0.0
                "stall"
            }
        }
    }

    /**
     * The file ended at [positionMs] of [durationMs], well short of its length: a dropped
     * connection mpv reports as the end, not the end of the video ([midPlayback] reopens it).
     */
    fun isEarlyEnd(positionMs: Long, durationMs: Long): Boolean =
        MpvMidPlaybackStallPolicy.isEarlyEof(eofReached = true, positionMs = positionMs, durationMs = durationMs)

    /** Starts the clocks again: the source was reopened, or a seek landed elsewhere. */
    fun reset() {
        counters = MpvStartupWatchdogPolicy.Counters()
        startupBaselineSec = 0.0
        earlyEofTicks = 0
        cacheStallTicks = 0
        midBaselineSec = 0.0
    }
}
