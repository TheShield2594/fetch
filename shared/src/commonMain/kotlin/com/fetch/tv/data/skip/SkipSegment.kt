package com.fetch.tv.data.skip

import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.core.player.SkipSpan

/**
 * One skippable part of a title, as IntroDB, AniSkip or Anime-Skip report it: an episode's intro
 * (anime openings too), recap or credits, a movie's end credits or its post-credits scene. The
 * Apple TV's model; the desktop has its own `Segment` with the same rules.
 */
data class SkipSegment(
    val kind: SkipSegmentKind,
    val startSec: Double,
    val endSec: Double,
    /** Where the times came from: [IntroDbSegments.PROVIDER], [AniSkipSegments.PROVIDER] or [AnimeSkipSegments.PROVIDER]. */
    val provider: String,
    /** Where skipping it lands when not at its end: the start of a post-credits scene after a gap. */
    val skipToSec: Double? = null,
    /** The provider's id for it (AniSkip's skipId). */
    val sourceId: String? = null,
) {
    val span: SkipSpan get() = SkipSpan(kind, startSec, endSec)

    /** Where skipping it seeks to. An open-ended Anime-Skip segment (to the end) is capped; the player stops at the end. */
    val targetSec: Double get() = (skipToSec ?: endSec).coerceAtMost(MAX_SEEK_SEC)

    /** Whether it's skipped automatically when [enabled] are the auto-skipped kinds. A post-credits scene never is. */
    fun skipsAutomatically(enabled: Set<SkipSegmentKind>): Boolean = kind != SkipSegmentKind.POST_CREDITS && kind in enabled

    companion object {
        /** An Anime-Skip segment that runs to the end of the episode has no known end. */
        const val OPEN_END = SkipSpan.OPEN_END
        private const val MAX_SEEK_SEC = 10_000_000.0

        /**
         * The anime names AniSkip and Anime-Skip use, as skip kinds: openings are intros, endings
         * are credits ("mixed" ones play over the episode and are skipped the same).
         */
        fun kindOf(type: String): SkipSegmentKind? = when (type.trim().lowercase()) {
            "intro", "op", "opening", "mixed-op" -> SkipSegmentKind.INTRO
            "recap" -> SkipSegmentKind.RECAP
            "outro", "ed", "ending", "mixed-ed", "credits" -> SkipSegmentKind.OUTRO
            "movie-credits" -> SkipSegmentKind.MOVIE_CREDITS
            "post-credits" -> SkipSegmentKind.POST_CREDITS
            else -> null
        }

        /**
         * The TV's best-of merge: each of intro, credits and recap comes from the first provider in
         * [providerResults] (IntroDB, then Anime-Skip, then AniSkip) that has it, so a partial
         * answer from one never hides a complete one from another. Only those three kinds are kept.
         */
        fun mergeByPriority(vararg providerResults: List<SkipSegment>): List<SkipSegment> {
            val chosen = LinkedHashMap<SkipSegmentKind, SkipSegment>()
            providerResults.forEach { result ->
                result.forEach { segment ->
                    if (segment.kind in MERGED) chosen.getOrPut(segment.kind) { segment }
                }
            }
            return chosen.values.toList()
        }

        private val MERGED = setOf(SkipSegmentKind.INTRO, SkipSegmentKind.OUTRO, SkipSegmentKind.RECAP)

        /**
         * A movie's credits and post-credits scene, as the TV reads them: skipping the credits must
         * not also skip the scene, so credits overlapping it end where it starts, and credits that
         * end before it jump to its start.
         */
        fun movieSegments(credits: SkipSegment?, scene: SkipSegment?): List<SkipSegment> {
            if (credits == null || scene == null) return listOfNotNull(credits, scene)
            val safe = when {
                scene.startSec < credits.endSec && scene.endSec > credits.startSec ->
                    credits.copy(endSec = scene.startSec).takeIf { it.endSec > it.startSec }
                scene.startSec >= credits.endSec -> credits.copy(skipToSec = scene.startSec)
                else -> credits
            }
            return listOfNotNull(safe, scene)
        }
    }
}

/**
 * Decides when to jump: once playback is inside a segment the user auto-skips, seek to its end
 * (or the post-credits scene after it). Each segment is skipped once, so seeking back into an
 * intro lets you watch it.
 */
class SkipPlanner(segments: List<SkipSegment>, enabled: Set<SkipSegmentKind>) {
    private val pending = segments.filter { it.skipsAutomatically(enabled) }.sortedBy { it.startSec }.toMutableList()

    val isEmpty: Boolean get() = pending.isEmpty()

    /** The segment to skip at [positionSec], if any; it won't be offered again. */
    fun at(positionSec: Double): SkipSegment? {
        // A second's grace at the end: landing right on the end shouldn't loop.
        val hit = pending.firstOrNull { positionSec >= it.startSec && positionSec < it.endSec - 1.0 } ?: return null
        pending.remove(hit)
        return hit
    }
}
