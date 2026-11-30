package com.fetch.tv.ui.screens.player

import com.fetch.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ResumeConflictPolicyTest {

    private fun progress(
        positionMs: Long,
        durationMs: Long = 60L * 60_000L,
        source: String = WatchProgress.SOURCE_LOCAL,
        percent: Float? = null
    ) = WatchProgress(
        contentId = "tt1",
        contentType = "movie",
        name = "Film",
        poster = null,
        backdrop = null,
        logo = null,
        videoId = "tt1",
        season = null,
        episode = null,
        episodeTitle = null,
        position = positionMs,
        duration = durationMs,
        lastWatched = 0L,
        progressPercent = percent,
        source = source
    )

    @Test
    fun farApartPositionsAreOffered() {
        val device = progress(positionMs = 20L * 60_000L)
        val trakt = progress(positionMs = 30L * 60_000L, source = WatchProgress.SOURCE_TRAKT_PLAYBACK)
        val prompt = ResumeConflictPolicy.prompt(device, trakt, ResumeOrigin.TRAKT)
        assertEquals(ResumeChoicePrompt(20L * 60_000L, 30L * 60_000L, ResumeOrigin.TRAKT), prompt)
    }

    @Test
    fun positionsWithinTwoMinutesAreNotAsked() {
        val device = progress(positionMs = 20L * 60_000L)
        val other = progress(positionMs = 21L * 60_000L, source = WatchProgress.SOURCE_TRAKT_PLAYBACK)
        assertNull(ResumeConflictPolicy.prompt(device, other, ResumeOrigin.TRAKT))
    }

    @Test
    fun aFinishedSideOrNoDevicePositionSkipsThePrompt() {
        val other = progress(positionMs = 30L * 60_000L, source = WatchProgress.SOURCE_SIMKL_PLAYBACK)
        assertNull(ResumeConflictPolicy.prompt(null, other, ResumeOrigin.SIMKL))
        val finishedHere = progress(positionMs = 59L * 60_000L)
        assertNull(ResumeConflictPolicy.prompt(finishedHere, other, ResumeOrigin.SIMKL))
        val finishedThere = progress(positionMs = 59L * 60_000L, source = WatchProgress.SOURCE_TRAKT_PLAYBACK)
        assertNull(ResumeConflictPolicy.prompt(progress(positionMs = 10L * 60_000L), finishedThere, ResumeOrigin.TRAKT))
    }

    @Test
    fun aPercentageOnlyPositionIsPlacedWithTheDeviceLength() {
        val device = progress(positionMs = 10L * 60_000L)
        val trakt = progress(positionMs = 0L, durationMs = 0L, source = WatchProgress.SOURCE_TRAKT_PLAYBACK, percent = 50f)
        val prompt = ResumeConflictPolicy.prompt(device, trakt, ResumeOrigin.TRAKT)
        assertEquals(30L * 60_000L, prompt?.otherPositionMs)
    }

    @Test
    fun aSavedPositionWinsOverAPlaceholderPercentage() {
        // Saved with an unknown length: the position is real, the percentage a placeholder.
        val device = progress(positionMs = 20L * 60_000L, durationMs = 0L, percent = 5f)
        assertEquals(20L * 60_000L, ResumeConflictPolicy.positionMs(device, fallbackDurationMs = 60L * 60_000L))
    }

    @Test
    fun anEarlyDevicePositionIsStillOffered() {
        // One minute into two hours is under the 2% "started" mark, yet far from the synced 30:00.
        val device = progress(positionMs = 60_000L, durationMs = 120L * 60_000L)
        val trakt = progress(positionMs = 30L * 60_000L, durationMs = 120L * 60_000L, source = WatchProgress.SOURCE_TRAKT_PLAYBACK)
        assertEquals(60_000L, ResumeConflictPolicy.prompt(device, trakt, ResumeOrigin.TRAKT)?.devicePositionMs)
    }

    @Test
    fun sourcesMapToTheirOrigin() {
        assertNull(ResumeConflictPolicy.originOf(WatchProgress.SOURCE_LOCAL))
        assertEquals(ResumeOrigin.TRAKT, ResumeConflictPolicy.originOf(WatchProgress.SOURCE_TRAKT_HISTORY))
        assertEquals(ResumeOrigin.SIMKL, ResumeConflictPolicy.originOf(WatchProgress.SOURCE_SIMKL_PLAYBACK))
        assertEquals(ResumeOrigin.OTHER, ResumeConflictPolicy.originOf(WatchProgress.SOURCE_REMOTE_PLAYBACK))
    }

    @Test
    fun theAnswerIsKeptPerTitle() {
        ResumeChoiceMemory.clearForTest()
        val episode = ResumeChoiceMemory.key(1, "tt2", 1, 3)
        assertNull(ResumeChoiceMemory.get(episode))
        ResumeChoiceMemory.remember(episode, chooseThisDevice = true)
        assertEquals(true, ResumeChoiceMemory.get(episode))
        assertNull(ResumeChoiceMemory.get(ResumeChoiceMemory.key(1, "tt2", 1, 4)))
        ResumeChoiceMemory.clearForTest()
    }
}
