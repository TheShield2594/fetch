package com.fetch.tv.ui.screens.youtube

import androidx.lifecycle.ViewModelStore
import com.fetch.tv.core.parental.ParentalControls
import com.fetch.tv.core.parental.ScreenTimeManager
import com.fetch.tv.core.parental.ScreenTimeStatus
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.YouTubeAuthDataStore
import com.fetch.tv.data.local.YouTubeResumeStore
import com.fetch.tv.data.local.YouTubeSettingsDataStore
import com.fetch.tv.data.trailer.InAppYouTubeExtractor
import com.fetch.tv.data.trailer.TrailerPlaybackSource
import com.fetch.tv.data.trailer.YouTubeExtractionFailure
import com.fetch.tv.data.trailer.YouTubeExtractionResult
import com.fetch.tv.data.youtube.YouTubePlayRequests
import com.fetch.tv.data.youtube.YouTubeQueueStore
import com.fetch.tv.data.youtube.YouTubeService
import com.fetch.tv.data.youtube.YouTubeVideo
import com.fetch.tv.unrestrictedParentalControls
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The YouTube player and a kids profile's screen time, bedtime and autoplay cap (#1257). */
@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeViewModelScreenTimeTest {

    private val dispatcher = StandardTestDispatcher()
    private val viewModelStore = ViewModelStore()
    private val screenTime = mockk<ScreenTimeManager>(relaxed = true)
    private val extractor = mockk<InAppYouTubeExtractor>()
    private val youTubeService = mockk<YouTubeService>(relaxed = true)
    private var nowMs = 0L

    private fun video(id: String) = YouTubeVideo(videoId = id, title = id, thumbnailUrl = "")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { screenTime.status() } returns ScreenTimeStatus.Allowed(null)
        every { screenTime.hardStop() } returns false
        // No stream: the rest of the start (Up Next, still watching) still runs.
        coEvery { extractor.extractPlaybackSourceResult(any(), any(), any()) } returns
            YouTubeExtractionResult.Failure(YouTubeExtractionFailure.FAILED)
        coEvery { youTubeService.loadPlayerInfo(any()) } returns null
        coEvery { youTubeService.loadWatchNext(any(), any(), any()) } throws IllegalStateException("offline")
        coEvery { youTubeService.loadChapters(any()) } returns emptyList()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    private fun viewModel(parentalControls: ParentalControls = unrestrictedParentalControls()): YouTubeViewModel {
        val settings = mockk<YouTubeSettingsDataStore>(relaxed = true) {
            every { feedFilter } returns emptyFlow()
            every { deArrowEnabled } returns emptyFlow()
            every { recentSearches } returns emptyFlow()
            every { autoplayEnabled } returns flowOf(true)
            every { sponsorBlockModes } returns flowOf(YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_MODES)
            every { maxVideoHeight } returns flowOf(YouTubeSettingsDataStore.DEFAULT_MAX_VIDEO_HEIGHT)
            every { returnDislikeEnabled } returns flowOf(false)
            coEvery { isSponsorBlockEnabled() } returns false
            coEvery { isWatchHistoryEnabled() } returns false
        }
        // The player's own "Are you still watching?" is off.
        val playerSettingsStore = mockk<PlayerSettingsDataStore>(relaxed = true) {
            every { playerSettings } returns flowOf(PlayerSettings(stillWatchingEnabled = false))
        }
        val resumeStore = mockk<YouTubeResumeStore>(relaxed = true)
        // Qualified: inside the matcher block a bare `get(…)` resolves to MockK's dynamic-call `get`.
        coEvery { resumeStore.get(any()) } returns null
        val queueStore = mockk<YouTubeQueueStore>(relaxed = true) {
            every { get() } returns emptyList()
        }
        val authDataStore = mockk<YouTubeAuthDataStore>(relaxed = true) {
            every { state } returns emptyFlow()
        }
        val viewModel = YouTubeViewModel(
            youTubeService = youTubeService,
            extractor = extractor,
            sponsorBlock = mockk(relaxed = true),
            settings = settings,
            captionService = mockk(relaxed = true),
            playerSettings = playerSettingsStore,
            resumeStore = resumeStore,
            deArrow = mockk(relaxed = true),
            returnDislike = mockk(relaxed = true),
            playRequests = YouTubePlayRequests(),
            queueStore = queueStore,
            screenTime = screenTime,
            parentalControls = parentalControls,
            authDataStore = authDataStore
        )
        viewModel.elapsedRealtimeMs = { nowMs }
        viewModelStore.put("youtube", viewModel)
        dispatcher.scheduler.advanceUntilIdle()
        return viewModel
    }

    private fun YouTubeViewModel.playback(): YouTubePlaybackState = requireNotNull(uiState.value.playback)

    /** Lets [ms] of playing time pass, as the player's 5 s tick sees it. */
    private fun play(ms: Long) {
        nowMs += ms
        dispatcher.scheduler.advanceTimeBy(ms)
        dispatcher.scheduler.runCurrent()
    }

    @Test
    fun `a kids profile at its daily limit can't start a video, and starts it once a parent adds time`() {
        every { screenTime.status() } returns ScreenTimeStatus.DailyLimitReached
        val viewModel = viewModel()

        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(ScreenTimeStatus.DailyLimitReached, viewModel.playback().screenTimeBlock)
        assertEquals("a", viewModel.playback().video.videoId)
        coVerify(exactly = 0) { extractor.extractPlaybackSourceResult(any(), any(), any()) }

        every { screenTime.status() } returns ScreenTimeStatus.Allowed(15 * 60_000L)
        viewModel.onScreenTimeGranted()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.playback().screenTimeBlock)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    @Test
    fun `bedtime that comes while the stream is found keeps the video from starting until a parent adds time`() {
        val url = "https://example.test/a.mp4"
        coEvery { extractor.extractPlaybackSourceResult(any(), any(), any()) } returns
            YouTubeExtractionResult.Success(TrailerPlaybackSource(videoUrl = url))
        // Allowed when Play is pressed; bedtime by the time the stream is ready.
        every { screenTime.status() } returnsMany listOf(ScreenTimeStatus.Allowed(null), ScreenTimeStatus.Bedtime)
        val viewModel = viewModel()

        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(ScreenTimeStatus.Bedtime, viewModel.playback().screenTimeBlock)
        assertEquals("a", viewModel.playback().video.videoId)
        // The player never got the stream.
        assertNull(viewModel.playback().videoUrl)
        assertFalse(viewModel.playback().isLoading)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }

        every { screenTime.status() } returns ScreenTimeStatus.Allowed(15 * 60_000L)
        viewModel.onScreenTimeGranted()
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.playback().screenTimeBlock)
        assertEquals(url, viewModel.playback().videoUrl)
        coVerify(exactly = 2) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    @Test
    fun `playing time since the last tick counts when Up Next is picked mid-video`() {
        val limitMs = YouTubeViewModel.SCREEN_TIME_TICK_MS + 4_000L
        var recordedMs = 0L
        every { screenTime.recordPlayback(any()) } answers { recordedMs += firstArg<Long>() }
        every { screenTime.status() } answers {
            if (recordedMs >= limitMs) ScreenTimeStatus.DailyLimitReached else ScreenTimeStatus.Allowed(limitMs - recordedMs)
        }
        val viewModel = viewModel()
        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onPlayingChanged(true)
        play(YouTubeViewModel.SCREEN_TIME_TICK_MS)

        // Four more seconds play, then MEDIA_NEXT, before the player reports it stopped.
        nowMs += 4_000L
        viewModel.playNext(video("b"))
        dispatcher.scheduler.runCurrent()

        assertEquals(ScreenTimeStatus.DailyLimitReached, viewModel.playback().screenTimeBlock)
        assertEquals("a", viewModel.playback().video.videoId)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
        viewModel.onPlayingChanged(false)
    }

    @Test
    fun `at bedtime the next autoplayed video doesn't start and leaving closes the player`() {
        val viewModel = viewModel()
        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()

        every { screenTime.status() } returns ScreenTimeStatus.Bedtime
        viewModel.autoplayNext(video("b"))
        dispatcher.scheduler.advanceUntilIdle()

        // The end card of the video that played stays under the dialog; "b" never starts.
        assertEquals(ScreenTimeStatus.Bedtime, viewModel.playback().screenTimeBlock)
        assertEquals("a", viewModel.playback().video.videoId)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }

        viewModel.onScreenTimeExit()
        assertNull(viewModel.uiState.value.playback)
    }

    @Test
    fun `playing time counts toward screen time and is saved when playback stops`() {
        val viewModel = viewModel()
        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.onPlayingChanged(true)
        play(YouTubeViewModel.SCREEN_TIME_TICK_MS)
        verify(exactly = 1) { screenTime.recordPlayback(YouTubeViewModel.SCREEN_TIME_TICK_MS) }

        nowMs += 2_000L
        viewModel.onPlayingChanged(false)
        verify(exactly = 1) { screenTime.recordPlayback(2_000L) }
        verify(exactly = 1) { screenTime.save() }

        // Paused, nothing more is counted.
        play(YouTubeViewModel.SCREEN_TIME_TICK_MS * 3)
        verify(exactly = 2) { screenTime.recordPlayback(any()) }
    }

    @Test
    fun `with hard stop, playback pauses under the dialog at the limit and carries on once time is added`() {
        every { screenTime.hardStop() } returns true
        val viewModel = viewModel()
        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onPlayingChanged(true)

        play(YouTubeViewModel.SCREEN_TIME_TICK_MS)
        assertNull(viewModel.playback().screenTimeBlock)

        every { screenTime.status() } returns ScreenTimeStatus.DailyLimitReached
        play(YouTubeViewModel.SCREEN_TIME_TICK_MS)
        // The overlay holds the player paused while the block is set.
        assertEquals(ScreenTimeStatus.DailyLimitReached, viewModel.playback().screenTimeBlock)
        viewModel.onPlayingChanged(false)

        every { screenTime.status() } returns ScreenTimeStatus.Allowed(15 * 60_000L)
        viewModel.onScreenTimeGranted()
        dispatcher.scheduler.runCurrent()
        assertNull(viewModel.playback().screenTimeBlock)
        // The same video carries on; nothing new was started.
        assertEquals("a", viewModel.playback().video.videoId)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    @Test
    fun `without hard stop, the current video plays on past the limit`() {
        val viewModel = viewModel()
        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.onPlayingChanged(true)

        every { screenTime.status() } returns ScreenTimeStatus.DailyLimitReached
        play(YouTubeViewModel.SCREEN_TIME_TICK_MS * 2)

        assertNull(viewModel.playback().screenTimeBlock)
        viewModel.onPlayingChanged(false)
    }

    @Test
    fun `an autoplay cap of 2 makes the end card ask after two autoplayed videos with the setting off`() {
        val parentalControls = unrestrictedParentalControls()
        every { parentalControls.autoplayEpisodeCap() } returns 2
        val viewModel = viewModel(parentalControls)

        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, viewModel.playback().stillWatchingAfter)
        assertFalse(viewModel.playback().asksStillWatching())

        viewModel.autoplayNext(video("b"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, viewModel.playback().autoplayStreak)
        assertFalse(viewModel.playback().asksStillWatching())

        viewModel.autoplayNext(video("c"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, viewModel.playback().autoplayStreak)
        assertTrue(viewModel.playback().asksStillWatching())

        // A video picked by hand starts the count over.
        viewModel.playNext(video("d"))
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.playback().asksStillWatching())
    }

    @Test
    fun `a profile without kids rules is unaffected`() {
        val viewModel = viewModel()

        viewModel.play(video("a"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.autoplayNext(video("b"))
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.autoplayNext(video("c"))
        dispatcher.scheduler.advanceUntilIdle()

        assertNull(viewModel.playback().screenTimeBlock)
        assertNull(viewModel.playback().stillWatchingAfter)
        assertFalse(viewModel.playback().asksStillWatching())
        coVerify(exactly = 3) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    private fun YouTubePlaybackState.asksStillWatching(): Boolean =
        shouldAskStillWatching(autoplayStreak, stillWatchingAfter)
}
