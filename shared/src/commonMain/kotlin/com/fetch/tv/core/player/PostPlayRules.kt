package com.fetch.tv.core.player

/**
 * The recommendation shown as a movie ends (or a show's last aired episode does), as the Android
 * TV decides it (PostPlayRecommendationState, PostPlayRecommendationTiming and
 * PostPlayRecommendationController): when it is looked up, when it shows, and which titles it
 * offers. Times are in seconds.
 */
object PostPlayRules {
    const val DEFAULT_MOVIE_THRESHOLD_PERCENT = 96
    const val MIN_MOVIE_THRESHOLD_PERCENT = 80
    const val MAX_MOVIE_THRESHOLD_PERCENT = 100

    /** How many titles the card steps through. */
    const val MAX_RECOMMENDATIONS = 4

    /** A show's recommendations are looked up from this share of the episode played... */
    const val PREFETCH_PROGRESS = 0.9

    /** ...or with this little left, whichever comes first. */
    const val PREFETCH_REMAINING_SEC = 600.0

    /** A movie's are looked up this share of it before the card is due. */
    private const val MOVIE_PREFETCH_LEAD = 0.05

    /** A skippable part, from the segment providers. */
    data class Span(val startSec: Double, val endSec: Double)

    /**
     * Whether this playback ends on a recommendation: a movie's does; a show's only when there is
     * no next episode out to go on to. Off when the profile turned it off.
     */
    fun uses(isMovie: Boolean, hasNextEpisode: Boolean, enabled: Boolean): Boolean =
        enabled && (isMovie || !hasNextEpisode)

    /**
     * Where a movie's card shows. With a post-credits scene, once the last one has played; with
     * credits, as they start, unless the file runs on well past them (a scene the providers
     * don't know of may be there), when the episode threshold's window before the end applies;
     * otherwise at [thresholdPercent] of the movie.
     */
    fun movieTriggerSec(
        durationSec: Double,
        thresholdPercent: Int,
        movieCredits: List<Span>,
        postCredits: List<Span>,
        episodeThreshold: NextEpisodeCardRules.Threshold,
    ): Double {
        val threshold = thresholdPercent.coerceIn(MIN_MOVIE_THRESHOLD_PERCENT, MAX_MOVIE_THRESHOLD_PERCENT)
        val fallback = kotlin.math.ceil(durationSec * threshold / 100.0)
        fun valid(span: Span) = span.startSec.isFinite() && span.endSec.isFinite() &&
            span.startSec >= 0.0 && span.endSec > span.startSec && span.startSec < durationSec
        val credits = movieCredits.filter { valid(it) && it.endSec <= durationSec + NextEpisodeCardRules.END_EPSILON_SEC }
        val firstCreditsStart = credits.minOfOrNull { it.startSec }
        val scenes = postCredits.filter { valid(it) && (firstCreditsStart == null || it.startSec >= firstCreditsStart) }
        // A scene's reported end can run past this release's runtime: it still plays.
        if (scenes.isNotEmpty()) return scenes.maxOf { it.endSec }.coerceAtMost(durationSec)
        if (credits.isEmpty()) return fallback
        val latestCreditsEnd = credits.maxOf { it.endSec }
        val window = when (episodeThreshold) {
            is NextEpisodeCardRules.Threshold.Percent ->
                (1.0 - episodeThreshold.percent.coerceIn(NextEpisodeCardRules.MIN_PERCENT, NextEpisodeCardRules.MAX_PERCENT) / 100.0) * durationSec
            is NextEpisodeCardRules.Threshold.MinutesBeforeEnd ->
                episodeThreshold.minutes.coerceIn(0f, NextEpisodeCardRules.MAX_MINUTES_BEFORE_END) * 60.0
        }
        return if (durationSec - latestCreditsEnd > window) {
            (durationSec - window).coerceAtLeast(latestCreditsEnd)
        } else {
            credits.minOf { it.startSec }
        }
    }

    /** Whether a movie's card shows at [positionSec], given [movieTriggerSec]'s answer. */
    fun movieShows(positionSec: Double, durationSec: Double, triggerSec: Double): Boolean =
        durationSec > 0.0 && positionSec.coerceIn(0.0, durationSec) >= triggerSec

    /**
     * Whether the recommendations are looked up at [positionSec]: ahead of the card, so it is
     * ready when it shows. For a movie, [movieTriggerSec] is where its card shows.
     */
    fun prefetches(positionSec: Double, durationSec: Double, movieTriggerSec: Double?): Boolean {
        if (durationSec <= 0.0) return false
        val position = positionSec.coerceIn(0.0, durationSec)
        val progress = if (movieTriggerSec != null) {
            (movieTriggerSec / durationSec - MOVIE_PREFETCH_LEAD).coerceAtLeast(0.0)
        } else {
            PREFETCH_PROGRESS
        }
        return position / durationSec >= progress.coerceIn(0.0, 1.0) || durationSec - position <= PREFETCH_REMAINING_SEC
    }

    /**
     * The titles the card offers, from [candidates] in their order: not the one just played, not
     * one already watched, each once, at most [MAX_RECOMMENDATIONS]. The first with a backdrop
     * leads, since the card shows it large. [key] is a title's type and id; [excluded] holds the
     * keys of the one playing and the watched ones (ids compared without case).
     */
    fun <T> choose(candidates: List<T>, key: (T) -> String, excluded: Set<String>, hasBackdrop: (T) -> Boolean): List<T> {
        val out = excluded.map { it.trim().lowercase() }.toSet()
        val kept = candidates.filter { key(it).trim().lowercase() !in out }.distinctBy { key(it).trim().lowercase() }
        val first = kept.firstOrNull(hasBackdrop) ?: kept.firstOrNull() ?: return emptyList()
        return listOf(first) + kept.filter { it !== first }.take(MAX_RECOMMENDATIONS - 1)
    }
}
