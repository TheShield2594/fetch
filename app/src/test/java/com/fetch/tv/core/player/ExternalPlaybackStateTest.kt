package com.fetch.tv.core.player

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.fetch.tv.core.tracking.TrackingMediaKind
import com.fetch.tv.domain.model.WatchProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * What ExternalPlaybackTracker keeps and decides around an external playback (#580): the copy on
 * disk that lets a result still be saved after the player killed Fetch's process, where the
 * player starts, what is saved and scrobbled, and which next episode a refresh may replace.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class ExternalPlaybackStateTest {

    private lateinit var prefs: SharedPreferences

    private val episode = ExternalPlaybackMetadata(
        contentId = "tt0903747",
        contentType = "series",
        contentName = "Breaking Bad",
        poster = "https://img/poster.jpg",
        backdrop = null,
        logo = "https://img/logo.png",
        videoId = "tt0903747:2:5",
        season = 2,
        episode = 5,
        episodeTitle = "Breakage",
        year = "2008",
        profileId = 3
    )
    private val movie = episode.copy(
        contentId = "tt0137523",
        contentType = "movie",
        contentName = "Fight Club",
        videoId = "tt0137523",
        season = null,
        episode = null,
        episodeTitle = null,
        year = "1999"
    )

    @Before
    fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("external_playback_test", Context.MODE_PRIVATE)
        prefs.edit(commit = true) { clear() }
    }

    // ─── The copy on disk ───

    @Test
    fun aPendingPlaybackSurvivesOnDiskAsItWasLaunched() {
        assertNull(prefs.readExternalPlaybackMetadata())

        listOf(
            episode,
            movie,
            // Absolute-numbered anime: an episode without a season.
            episode.copy(season = null, episode = 1042, poster = null, logo = null, episodeTitle = null, year = null)
        ).forEach { launched ->
            prefs.edit(commit = true) { putExternalPlaybackMetadata(launched) }
            assertEquals(launched, prefs.readExternalPlaybackMetadata())
        }
    }

    @Test
    fun aCopyThatNamesNoProfileIsNotRecovered() {
        // Progress saved without its profile would land on the wrong one.
        prefs.edit(commit = true) { putString("contentId", "tt0137523") }
        assertNull(prefs.readExternalPlaybackMetadata())

        prefs.edit(commit = true) { putExternalPlaybackMetadata(movie.copy(profileId = 0)) }
        assertNull(prefs.readExternalPlaybackMetadata())
    }

    @Test
    fun theNextEpisodeAndAutoPlayChoiceSurviveOnDisk() {
        // Nothing saved yet: not known, rather than "no next episode" or "auto-play off".
        assertEquals(ExternalNextEpisodeSnapshot.Unknown, prefs.readExternalNextEpisodeSnapshot())
        assertNull(prefs.readExternalAutoNextEnabled())

        val next = ExternalNextEpisodeSnapshot(
            metadataResolved = true,
            nextVideoId = "tt0903747:2:6",
            nextSeason = 2,
            nextEpisode = 6
        )
        prefs.edit(commit = true) { putExternalAutoNextState(next, autoNextEnabled = false) }
        assertEquals(next, prefs.readExternalNextEpisodeSnapshot())
        assertEquals(false, prefs.readExternalAutoNextEnabled())

        // The setting not read yet stays unknown; a known finale stays known.
        prefs.edit(commit = true) { putExternalAutoNextState(ExternalNextEpisodeSnapshot.NoPlayableNextEpisode, autoNextEnabled = null) }
        assertNull(prefs.readExternalAutoNextEnabled())
        assertEquals(ExternalNextEpisodeSnapshot.NoPlayableNextEpisode, prefs.readExternalNextEpisodeSnapshot())
        assertEquals(false, prefs.readExternalNextEpisodeSnapshot().hasNextEpisode)

        val shuffled = ExternalNextEpisodeSnapshot(
            metadataResolved = true,
            nextVideoId = "tt0903747:4:2",
            nextEpisode = 2,
            shufflePlayback = true
        )
        prefs.edit(commit = true) { putExternalAutoNextState(shuffled, autoNextEnabled = true) }
        assertEquals(shuffled, prefs.readExternalNextEpisodeSnapshot())
        assertEquals(true, prefs.readExternalAutoNextEnabled())
    }

    // ─── Resume point ───

    private fun saved(position: Long, duration: Long, percent: Float? = null) =
        episode.toWatchProgress(position, duration, percent, nowMs = 1L)

    @Test
    fun thePlayerStartsFromTheSavedPointUnlessTheTitleWasFinished() {
        val hour = 60 * 60_000L
        assertEquals(0L, externalResumePositionMs(null))
        assertEquals(20 * 60_000L, externalResumePositionMs(saved(20 * 60_000L, hour)))
        // Finished: from the start, not a few seconds before the end.
        assertEquals(0L, externalResumePositionMs(saved(59 * 60_000L, hour)))
        assertEquals(0L, externalResumePositionMs(saved(0L, 0L, percent = 100f)))
        // A position the player gave without a length is still a resume point.
        assertEquals(90_000L, externalResumePositionMs(saved(90_000L, 0L)))
        // Only a percentage, as a tracker's playback gives it.
        assertEquals(hour / 4, externalResumePositionMs(saved(0L, hour, percent = 25f)))
    }

    // ─── What is saved and scrobbled ───

    @Test
    fun aCompletionIsSavedAsWatchedWhateverThePlayerReported() {
        // Just Player reports only that playback ended: no position, no duration.
        val ended = episode.toWatchProgress(0L, null, explicitPercent = 100f, nowMs = 42L)
        assertTrue(ended.isCompleted())
        assertEquals(0L, ended.duration)
        assertEquals(42L, ended.lastWatched)
        assertEquals(episode.videoId, ended.videoId)
        assertEquals(2 to 5, ended.season to ended.episode)

        val partial = episode.toWatchProgress(10 * 60_000L, 60 * 60_000L, explicitPercent = null, nowMs = 42L)
        assertTrue(partial.isInProgress())
        assertFalse(partial.isCompleted())
    }

    @Test
    fun onlyATitleATrackerCanIdentifyIsScrobbled() {
        assertEquals(TrackingMediaKind.MOVIE, externalScrobbleItem(movie)?.kind)
        val show = externalScrobbleItem(episode)
        assertEquals(TrackingMediaKind.SHOW, show?.kind)
        assertEquals(5, show?.episode?.number)
        assertEquals(2, show?.episode?.season)

        // A series without the episode would mark the whole show.
        assertNull(externalScrobbleItem(episode.copy(episode = null)))
        // Anime ids name the title on their own, the way an anime tracker counts it.
        assertEquals(TrackingMediaKind.ANIME, externalScrobbleItem(episode.copy(contentId = "kitsu:1376", videoId = "kitsu:1376", episode = null))?.kind)
        // No id a tracker knows and no title: nothing to name.
        assertNull(externalScrobbleItem(movie.copy(contentId = "local-file", videoId = "local-file", contentName = " ")))
    }

    // ─── Next episode ───

    @Test
    fun aRefreshWithoutASuccessorKeepsTheOneFromTheFullEpisodeList() {
        val loaded = ExternalNextEpisodeSnapshot(metadataResolved = true, nextVideoId = "e6", nextSeason = 2, nextEpisode = 6)
        val none = ExternalNextEpisodeSnapshot.NoPlayableNextEpisode
        val other = loaded.copy(nextVideoId = "e7", nextEpisode = 7)

        assertTrue(keepsLoadedSuccessor(current = loaded, refreshed = none))
        // A successor found by the refresh replaces it, and so does any shuffle pick.
        assertFalse(keepsLoadedSuccessor(current = loaded, refreshed = other))
        assertFalse(keepsLoadedSuccessor(current = loaded, refreshed = none.copy(shufflePlayback = true)))
        // Nothing loaded to keep.
        assertFalse(keepsLoadedSuccessor(current = ExternalNextEpisodeSnapshot.Unknown, refreshed = none))
        assertFalse(keepsLoadedSuccessor(current = none, refreshed = none))
    }
}
