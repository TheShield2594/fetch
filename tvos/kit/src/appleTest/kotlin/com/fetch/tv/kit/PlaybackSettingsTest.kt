package com.fetch.tv.kit

import com.fetch.tv.core.player.NextEpisodeCardRules
import com.fetch.tv.core.player.PlayerExtrasSettings
import com.fetch.tv.core.player.SkipSegmentKind
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaybackSettingsTest {

    @Test
    fun `the page shows the profile's switches and saving them keeps the rest`() {
        val synced = PlayerExtrasSettings(
            autoSkip = setOf(SkipSegmentKind.INTRO, SkipSegmentKind.MOVIE_CREDITS),
            threshold = NextEpisodeCardRules.Threshold.Percent(95f),
            animeSkipEnabled = true,
            postPlayMovieThresholdPercent = 90,
        )
        val shown = synced.toPlaybackSummary()
        assertEquals(true, shown.autoSkipIntro)
        assertEquals(false, shown.autoSkipRecap)
        assertEquals(true, shown.autoSkipMovieCredits)

        val changed = shown.copy(autoSkipIntro = false, autoSkipOutro = true, stillWatchingAfter = 5, readyCheck = false)
        val saved = synced.with(changed)
        assertEquals(setOf(SkipSegmentKind.OUTRO, SkipSegmentKind.MOVIE_CREDITS), saved.autoSkip)
        assertEquals(5, saved.stillWatchingAfter)
        assertEquals(false, saved.readyCheck)
        assertEquals(synced.threshold, saved.threshold)
        assertEquals(true, saved.animeSkipEnabled)
        assertEquals(90, saved.postPlayMovieThresholdPercent)
        assertEquals(changed, saved.toPlaybackSummary())
    }

    @Test
    fun `the page shows both Up Next thresholds and saves the chosen one with the movie timing`() {
        val synced = PlayerExtrasSettings(threshold = NextEpisodeCardRules.Threshold.Percent(98f))
        val shown = synced.toPlaybackSummary(
            NextEpisodeCardRules.Threshold.Percent(98f) to NextEpisodeCardRules.Threshold.MinutesBeforeEnd(3f)
        )
        assertEquals(true, shown.thresholdByPercent)
        assertEquals(98f, shown.thresholdPercent)
        assertEquals(3f, shown.thresholdMinutes)

        val saved = synced.with(shown.copy(thresholdByPercent = false, postPlayMovieThresholdPercent = 85))
        assertEquals(NextEpisodeCardRules.Threshold.MinutesBeforeEnd(3f), saved.threshold)
        assertEquals(85, saved.postPlayMovieThresholdPercent)
    }
}
