package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.NextEpisodeThresholdMode
import com.fetch.tv.data.repository.SkipInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostPlayRecommendationTimingTest {

    private val durationMs = 6_000_000L // 100 minutes

    private fun credits(startSec: Double, endSec: Double) =
        SkipInterval(startTime = startSec, endTime = endSec, type = "movie-credits", provider = "introdb")

    private fun scene(startSec: Double, endSec: Double) =
        SkipInterval(startTime = startSec, endTime = endSec, type = "post-credits", provider = "introdb")

    private fun showMovie(
        positionMs: Long,
        skipIntervals: List<SkipInterval> = emptyList(),
        movieThresholdPercent: Int = 90,
        durationMs: Long = this.durationMs,
        mode: NextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
        percent: Float = 99f,
        minutes: Float = 2f,
        contentType: String? = "movie",
    ) = shouldShowPostPlayRecommendation(
        contentType = contentType,
        positionMs = positionMs,
        durationMs = durationMs,
        skipIntervals = skipIntervals,
        movieThresholdPercent = movieThresholdPercent,
        episodeThresholdMode = mode,
        episodeThresholdPercent = percent,
        episodeThresholdMinutesBeforeEnd = minutes,
    )

    /** Asserts the movie card appears at [triggerMs] and not one millisecond earlier. */
    private fun assertMovieTrigger(
        triggerMs: Long,
        skipIntervals: List<SkipInterval>,
        mode: NextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
        percent: Float = 99f,
        minutes: Float = 2f,
    ) {
        assertFalse(
            "shown before $triggerMs",
            showMovie(triggerMs - 1L, skipIntervals, mode = mode, percent = percent, minutes = minutes)
        )
        assertTrue(
            "not shown at $triggerMs",
            showMovie(triggerMs, skipIntervals, mode = mode, percent = percent, minutes = minutes)
        )
    }

    // ── shouldShowPostPlayRecommendation: movies ──

    @Test
    fun `without markers a movie shows the card at its threshold percent`() {
        assertFalse(showMovie(positionMs = 5_390_000L))
        assertTrue(showMovie(positionMs = 5_410_000L))
    }

    @Test
    fun `the movie threshold is clamped to the allowed range`() {
        // 10 percent is raised to the 80 percent minimum.
        assertFalse(showMovie(positionMs = 4_790_000L, movieThresholdPercent = 10))
        assertTrue(showMovie(positionMs = 4_810_000L, movieThresholdPercent = 10))
        // 150 percent is lowered to 100 percent, the very end.
        assertFalse(showMovie(positionMs = durationMs - 1L, movieThresholdPercent = 150))
        assertTrue(showMovie(positionMs = durationMs, movieThresholdPercent = 150))
    }

    @Test
    fun `film is treated as a movie and content type case is ignored`() {
        assertTrue(showMovie(positionMs = 5_410_000L, contentType = "Film"))
        assertTrue(showMovie(positionMs = 5_410_000L, contentType = " MOVIE "))
    }

    @Test
    fun `an unknown duration never shows the movie card`() {
        assertFalse(showMovie(positionMs = 5_000_000L, durationMs = 0L))
        assertFalse(showMovie(positionMs = 5_000_000L, durationMs = -1L))
    }

    @Test
    fun `a position past the end still counts as the end`() {
        assertTrue(showMovie(positionMs = durationMs + 60_000L))
    }

    @Test
    fun `credits that run to the end show the card when the credits start`() {
        // Credits end 5 s before the file does, well inside the 1 percent tail.
        assertMovieTrigger(5_500_000L, listOf(credits(5_500.0, 5_995.0)))
    }

    @Test
    fun `the earliest credits start wins when several credit segments are known`() {
        assertMovieTrigger(5_400_000L, listOf(credits(5_700.0, 5_995.0), credits(5_400.0, 5_600.0)))
    }

    @Test
    fun `a long tail after the credits waits for the episode percent threshold`() {
        // 500 s of unexplained tail may hold a scene; 99 percent leaves 60 s before the end.
        assertMovieTrigger(5_940_000L, listOf(credits(5_000.0, 5_500.0)))
    }

    @Test
    fun `the episode percent threshold is clamped to at least 97 percent`() {
        // 50 percent becomes 97 percent: 180 s before the end.
        assertMovieTrigger(5_820_000L, listOf(credits(5_000.0, 5_500.0)), percent = 50f)
    }

    @Test
    fun `a long tail after the credits can use the minutes before end threshold`() {
        assertMovieTrigger(
            5_880_000L,
            listOf(credits(5_000.0, 5_500.0)),
            mode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            minutes = 2f,
        )
    }

    @Test
    fun `the minutes before end threshold is capped at three and a half minutes`() {
        assertMovieTrigger(
            5_790_000L,
            listOf(credits(5_000.0, 5_500.0)),
            mode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            minutes = 10f,
        )
    }

    @Test
    fun `a tail shorter than the minutes threshold shows the card at the credits start`() {
        // 200 s of tail after the credits is inside the 3.5 minute window.
        assertMovieTrigger(
            5_000_000L,
            listOf(credits(5_000.0, 5_800.0)),
            mode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            minutes = 3.5f,
        )
    }

    @Test
    fun `a post-credits scene holds the card until the scene ends`() {
        assertMovieTrigger(5_950_000L, listOf(credits(5_500.0, 5_900.0), scene(5_900.0, 5_950.0)))
    }

    @Test
    fun `a post-credits scene is used even without credits`() {
        assertMovieTrigger(5_950_000L, listOf(scene(5_900.0, 5_950.0)))
    }

    @Test
    fun `the latest post-credits scene end is used`() {
        assertMovieTrigger(
            5_980_000L,
            listOf(credits(5_500.0, 5_800.0), scene(5_850.0, 5_900.0), scene(5_950.0, 5_980.0))
        )
    }

    @Test
    fun `a post-credits scene that ends past the runtime is clamped to the end`() {
        assertMovieTrigger(durationMs, listOf(scene(5_990.0, 6_100.0)))
    }

    @Test
    fun `a post-credits scene before the credits is ignored`() {
        assertMovieTrigger(5_500_000L, listOf(scene(5_000.0, 5_050.0), credits(5_500.0, 5_995.0)))
    }

    @Test
    fun `credits ending well past the runtime are ignored`() {
        // Ends 5 s past the end, beyond the one second tolerance: falls back to the 90 percent threshold.
        val markers = listOf(credits(5_500.0, 6_005.0))
        assertFalse(showMovie(positionMs = 5_390_000L, skipIntervals = markers))
        assertTrue(showMovie(positionMs = 5_410_000L, skipIntervals = markers))
    }

    @Test
    fun `credits ending within the end tolerance are kept`() {
        assertMovieTrigger(5_500_000L, listOf(credits(5_500.0, 6_000.5)))
    }

    @Test
    fun `malformed markers fall back to the movie threshold`() {
        val markers = listOf(
            credits(Double.NaN, 5_990.0),
            credits(5_500.0, Double.POSITIVE_INFINITY),
            credits(-10.0, 5_990.0),
            credits(5_900.0, 5_800.0),
            credits(6_000.0, 6_000.5),
            scene(6_010.0, 6_020.0),
        )
        assertFalse(showMovie(positionMs = 5_390_000L, skipIntervals = markers))
        assertTrue(showMovie(positionMs = 5_410_000L, skipIntervals = markers))
    }

    @Test
    fun `unrecognised segment types do not move the movie trigger`() {
        val markers = listOf(SkipInterval(5_000.0, 5_100.0, "outro", "introdb"))
        assertFalse(showMovie(positionMs = 5_390_000L, skipIntervals = markers))
        assertTrue(showMovie(positionMs = 5_410_000L, skipIntervals = markers))
    }

    // ── shouldShowPostPlayRecommendation: other content ──

    @Test
    fun `unknown content types never show the card`() {
        assertFalse(showMovie(positionMs = durationMs, contentType = null))
        assertFalse(showMovie(positionMs = durationMs, contentType = "channel"))
    }

    @Test
    fun `series follow the next episode card rules`() {
        val markers = listOf(SkipInterval(2_500.0, 2_580.0, "outro", "introdb"))
        val seriesDurationMs = 2_640_000L
        for (positionMs in listOf(0L, 1_000_000L, 2_499_000L, 2_500_000L, 2_590_000L, 2_639_000L, seriesDurationMs)) {
            for (contentType in listOf("series", "tv", "show")) {
                assertEquals(
                    "$contentType at $positionMs",
                    PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                        positionMs = positionMs,
                        durationMs = seriesDurationMs,
                        skipIntervals = markers,
                        thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                        thresholdPercent = 99f,
                        thresholdMinutesBeforeEnd = 2f,
                    ),
                    showMovie(
                        positionMs = positionMs,
                        skipIntervals = markers,
                        durationMs = seriesDurationMs,
                        contentType = contentType,
                    )
                )
            }
        }
    }

    @Test
    fun `series ignore the movie threshold`() {
        assertFalse(showMovie(positionMs = 5_410_000L, contentType = "series", movieThresholdPercent = 80))
    }

    // ── postPlayRecommendationPrefetchProgress ──

    @Test
    fun `non-movies prefetch at the fixed progress`() {
        assertEquals(
            POST_PLAY_RECOMMENDATION_PREFETCH_PROGRESS,
            postPlayRecommendationPrefetchProgress(contentType = "series", movieThresholdPercent = 90),
            0f
        )
        assertEquals(
            POST_PLAY_RECOMMENDATION_PREFETCH_PROGRESS,
            postPlayRecommendationPrefetchProgress(contentType = null, movieThresholdPercent = 90),
            0f
        )
    }

    @Test
    fun `without a duration a movie prefetches five percent before its threshold`() {
        assertEquals(0.85f, postPlayRecommendationPrefetchProgress("movie", movieThresholdPercent = 90), 1e-5f)
    }

    @Test
    fun `the prefetch threshold is clamped to the allowed range`() {
        assertEquals(0.75f, postPlayRecommendationPrefetchProgress("movie", movieThresholdPercent = 10), 1e-5f)
        assertEquals(0.95f, postPlayRecommendationPrefetchProgress("movie", movieThresholdPercent = 150), 1e-5f)
    }

    @Test
    fun `with a duration the prefetch leads the marker based trigger`() {
        val progress = postPlayRecommendationPrefetchProgress(
            contentType = "movie",
            movieThresholdPercent = 90,
            durationMs = durationMs,
            skipIntervals = listOf(credits(5_500.0, 5_900.0), scene(5_900.0, 5_950.0)),
        )
        assertEquals(5_950_000f / durationMs - 0.05f, progress, 1e-5f)
    }

    @Test
    fun `the prefetch uses the same tail threshold as the card`() {
        val progress = postPlayRecommendationPrefetchProgress(
            contentType = "movie",
            movieThresholdPercent = 90,
            durationMs = durationMs,
            skipIntervals = listOf(credits(5_000.0, 5_500.0)),
            episodeThresholdMode = NextEpisodeThresholdMode.MINUTES_BEFORE_END,
            episodeThresholdMinutesBeforeEnd = 2f,
        )
        assertEquals(5_880_000f / durationMs - 0.05f, progress, 1e-5f)
    }

    @Test
    fun `prefetch progress never goes below zero`() {
        // A scene ending one second in puts the trigger at the very start.
        val progress = postPlayRecommendationPrefetchProgress(
            contentType = "movie",
            movieThresholdPercent = 90,
            durationMs = durationMs,
            skipIntervals = listOf(scene(0.0, 1.0)),
        )
        assertEquals(0f, progress, 0f)
    }
}
