package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.player.FrameRateUtils
import kotlin.math.abs

/** What a pre-resolved next-episode pick was made for (#944). */
internal data class NextEpisodePickKey(
    val videoId: String,
    val inputs: NextEpisodeSelectionInputs,
)

/**
 * Holds the one next-episode pick resolved ahead of time. A lookup only returns it for the same
 * episode and the same [NextEpisodeSelectionInputs] (settings, installed addons, the playing
 * release) and while it is younger than [ttlMs]: debrid links and the addons' answers go stale.
 * Anything else drops it, so [playNextEpisode] searches again as it always has.
 */
internal class NextEpisodePickCache<T : Any>(
    private val nowMs: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private class Entry<T>(val key: NextEpisodePickKey, val value: T, val createdAtMs: Long)

    private var entry: Entry<T>? = null

    fun put(key: NextEpisodePickKey, value: T) {
        entry = Entry(key, value, nowMs())
    }

    /** The held value when it is still for [key] and fresh. */
    fun peek(key: NextEpisodePickKey): T? {
        val held = entry ?: return null
        if (held.key != key || nowMs() - held.createdAtMs > ttlMs) {
            entry = null
            return null
        }
        return held.value
    }

    /** [peek], and the pick is spent: a second start of the same episode searches again. */
    fun take(key: NextEpisodePickKey): T? = peek(key).also { entry = null }

    /** Whatever is held, for cancelling it, and forgets it. */
    fun clear(): T? = entry?.value.also { entry = null }

    companion object {
        /** Shorter than the stream search cache's 15 minutes, so a pick never outlives its list. */
        const val DEFAULT_TTL_MS = 10 * 60 * 1_000L
    }
}

/** The display mode the playing episode's preflight left the TV in, kept for the next one. */
internal data class DisplayModeHandoff(
    /** The next episode's playback url; the handoff applies to its preflight only. */
    val forUrl: String,
    /** The probe of the episode that is ending. */
    val outgoing: FrameRateUtils.FrameRateDetection,
    val appliedMode: DisplayModeInfo,
    /** Whether resolution matching was on when [appliedMode] was chosen. */
    val appliedWithResolutionMatching: Boolean,
)

internal data class ActiveDisplayMode(val width: Int, val height: Int, val refreshRate: Float)

internal object NextEpisodeDisplayModeReuse {
    private const val REFRESH_TOLERANCE_HZ = 0.01f
    private const val FPS_TOLERANCE = 0.001f

    /**
     * Whether the next episode can keep the display mode the ending one chose, skipping its
     * refresh-rate preflight. Only from what probes of both files measured: the same snapped
     * frame rate (and the same side of the 23.976/24 bias), the same known size, the same
     * resolution-matching setting, and a display still in the mode that was applied and matched.
     * Anything unknown runs the preflight as before. HDR and Dolby Vision play no part in which
     * mode is picked here, and their handling in [initializePlayer] still runs for every episode.
     */
    fun canReuse(
        handoff: DisplayModeHandoff?,
        next: FrameRateUtils.FrameRateDetection?,
        resolutionMatchingEnabled: Boolean,
        activeMode: ActiveDisplayMode?,
    ): Boolean {
        if (handoff == null || next == null || activeMode == null) return false
        val outgoing = handoff.outgoing
        val applied = handoff.appliedMode
        if (!applied.refreshMatched) return false
        if (handoff.appliedWithResolutionMatching != resolutionMatchingEnabled) return false
        // Something else (the system, another app, the user) changed the mode since.
        if (activeMode.width != applied.width || activeMode.height != applied.height) return false
        if (abs(activeMode.refreshRate - applied.refreshRate) > REFRESH_TOLERANCE_HZ) return false
        if (outgoing.snapped <= 0f || next.snapped <= 0f) return false
        if (abs(outgoing.snapped - next.snapped) > FPS_TOLERANCE) return false
        if (prefers23976(outgoing.raw) != prefers23976(next.raw)) return false
        val outgoingWidth = outgoing.videoWidth ?: return false
        val outgoingHeight = outgoing.videoHeight ?: return false
        val nextWidth = next.videoWidth ?: return false
        val nextHeight = next.videoHeight ?: return false
        if (outgoingWidth <= 0 || outgoingHeight <= 0) return false
        return outgoingWidth == nextWidth && outgoingHeight == nextHeight
    }

    /** The same bias the preflight applies before it picks a mode. */
    private fun prefers23976(raw: Float): Boolean = raw in 23.95f..23.999f
}
