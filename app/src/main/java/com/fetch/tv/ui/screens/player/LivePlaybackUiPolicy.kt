package com.fetch.tv.ui.screens.player

/**
 * Live TV and VOD both commonly use HLS (.m3u8). The URL is not a reliable
 * discriminator. Use the player's live-window signal (ExoPlayer
 * [androidx.media3.common.Player.isCurrentMediaItemLive], or MPV unseekable)
 * plus the Stremio catalog type `channel`.
 *
 * Do not treat `tv` as live: in this app it is also the internal series synonym (TMDB's
 * name for shows), so a type check would mark every TMDB episode live. Stremio live-TV
 * addons declare `tv`; their streams are caught by the player's live signal instead
 * (TheShield2594/fetch#634).
 */
object LivePlaybackUiPolicy {
    fun isLiveContentType(contentType: String?): Boolean {
        return contentType.equals("channel", ignoreCase = true)
    }

    /**
     * [isLiveContentType], or a channel opened from the Live TV guide (#660): those are live
     * whatever type their addon gave them, even before the player has said so, so they never
     * resume behind the live edge or land in Continue Watching.
     */
    fun isLiveContent(contentType: String?, contentId: String?): Boolean {
        return isLiveContentType(contentType) || com.fetch.tv.core.livetv.LiveTvChannels.isLiveChannel(contentId)
    }

    fun nextLiveLatch(playerReportsLive: Boolean, previouslyLatched: Boolean): Boolean {
        return previouslyLatched || playerReportsLive
    }

    /**
     * Live streams with a DVR window (HLS/DASH timeshift, many M3U and sports feeds) can seek
     * within that window, so only a live stream the player reports as unseekable blocks seeking.
     */
    fun blocksSeeking(isLive: Boolean, playerSeekable: Boolean): Boolean {
        return isLive && !playerSeekable
    }

    /** Closer to the live edge than this counts as live: Go live hides and the label says Live (#714). */
    const val LIVE_EDGE_TOLERANCE_MS = 10_000L

    /** How far [positionMs] is behind [liveEdgeMs], or 0 when the edge isn't known. */
    fun behindLiveMs(positionMs: Long, liveEdgeMs: Long): Long =
        if (liveEdgeMs <= 0L) 0L else (liveEdgeMs - positionMs).coerceAtLeast(0L)

    /**
     * Go live does something only on a live stream with a seekable window, and only when playback
     * is behind its edge; otherwise it would be a silent no-op (#714).
     */
    fun showsGoLive(isLive: Boolean, isLiveSeekable: Boolean, behindLiveMs: Long): Boolean =
        isLive && isLiveSeekable && behindLiveMs > LIVE_EDGE_TOLERANCE_MS

    fun isLivePlayback(
        playerReportsLive: Boolean,
        contentType: String?,
        latchedLive: Boolean = false,
        contentId: String? = null
    ): Boolean {
        return latchedLive ||
            playerReportsLive ||
            isLiveContent(contentType, contentId)
    }
}

/**
 * Where the live edge of a DVR window is, in the player's position scale (#714).
 *
 * Neither engine plays at the very end of a live window: ExoPlayer holds a target offset behind
 * it and mpv stays a few segments back. So the gap between position and duration is measured over
 * the first few playing ticks after the stream starts, or after Go live, and that gap is the
 * edge; anything further back is "behind live".
 */
class LiveEdgeTracker(private val settleTicks: Int = DEFAULT_SETTLE_TICKS) {
    private var edgeGapMs: Long? = null
    private var ticksLeft = settleTicks

    /** Forget the edge: a new stream, or a jump to the edge whose gap should be measured again. */
    fun reset() {
        edgeGapMs = null
        ticksLeft = settleTicks
    }

    /**
     * The live edge for a window [durationMs] long, or 0 while it isn't known. [measure] is false
     * while a seek preview stands in for the real position, so the preview never moves the edge.
     */
    fun liveEdgeMs(positionMs: Long, durationMs: Long, isPlaying: Boolean, measure: Boolean = true): Long {
        if (durationMs <= 0L) return 0L
        if (measure && isPlaying && ticksLeft > 0) {
            val gap = (durationMs - positionMs).coerceAtLeast(0L)
            edgeGapMs = edgeGapMs?.let { minOf(it, gap) } ?: gap
            ticksLeft--
        }
        val gap = edgeGapMs ?: return 0L
        return (durationMs - gap).coerceAtLeast(0L)
    }

    private companion object {
        const val DEFAULT_SETTLE_TICKS = 4
    }
}

/** Accumulates wall-clock time spent actually playing a live stream. */
class LivePlaybackWatchClock {
    private var accumulatedMs = 0L
    private var segmentStartedAtElapsedMs: Long? = null

    fun reset() {
        accumulatedMs = 0L
        segmentStartedAtElapsedMs = null
    }

    fun watchedDurationMs(
        isLive: Boolean,
        isPlaying: Boolean,
        nowElapsedMs: Long
    ): Long {
        if (!isLive) {
            if (accumulatedMs != 0L || segmentStartedAtElapsedMs != null) {
                reset()
            }
            return 0L
        }
        if (isPlaying) {
            if (segmentStartedAtElapsedMs == null) {
                segmentStartedAtElapsedMs = nowElapsedMs
            }
        } else {
            val started = segmentStartedAtElapsedMs
            if (started != null) {
                accumulatedMs += (nowElapsedMs - started).coerceAtLeast(0L)
                segmentStartedAtElapsedMs = null
            }
        }
        val running = segmentStartedAtElapsedMs
            ?.let { (nowElapsedMs - it).coerceAtLeast(0L) }
            ?: 0L
        return accumulatedMs + running
    }
}
