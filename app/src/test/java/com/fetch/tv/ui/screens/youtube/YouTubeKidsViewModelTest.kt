package com.fetch.tv.ui.screens.youtube

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.fetch.tv.core.parental.ScreenTimeManager
import com.fetch.tv.core.parental.ScreenTimeStatus
import com.fetch.tv.core.parental.youTubeKidsOpen
import com.fetch.tv.data.local.KidsRules
import com.fetch.tv.data.local.PlayerSettings
import com.fetch.tv.data.local.PlayerSettingsDataStore
import com.fetch.tv.data.local.ProfileRestrictions
import com.fetch.tv.data.local.YouTubeAuthDataStore
import com.fetch.tv.data.local.YouTubeResumeStore
import com.fetch.tv.data.local.YouTubeSettingsDataStore
import com.fetch.tv.data.trailer.InAppYouTubeExtractor
import com.fetch.tv.data.trailer.YouTubeExtractionFailure
import com.fetch.tv.data.trailer.YouTubeExtractionResult
import com.fetch.tv.data.youtube.YouTubeFeed
import com.fetch.tv.data.youtube.YouTubeKidsHome
import com.fetch.tv.data.youtube.YouTubeKidsTab
import com.fetch.tv.data.youtube.YouTubeKidsUnavailableException
import com.fetch.tv.data.youtube.YouTubeLikeStatus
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

/** The YouTube Kids screen (#1255): only the kids feed, and nothing of regular YouTube. */
@OptIn(ExperimentalCoroutinesApi::class)
class YouTubeKidsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val viewModelStore = ViewModelStore()
    private val screenTime = mockk<ScreenTimeManager>(relaxed = true)
    private val extractor = mockk<InAppYouTubeExtractor>()
    private val youTubeService = mockk<YouTubeService>(relaxed = true)
    private val queueStore = mockk<YouTubeQueueStore>(relaxed = true)
    private val playRequests = YouTubePlayRequests()

    private fun video(id: String) = YouTubeVideo(videoId = id, title = id, thumbnailUrl = "")

    private val shows = listOf(video("a"), video("b"), video("c"))
    private val music = listOf(video("m1"), video("m2"))
    private val home = YouTubeKidsHome(
        tabs = listOf(YouTubeKidsTab("Shows", "shows"), YouTubeKidsTab("Music", "music")),
        selectedTab = 0,
        videos = shows
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        every { screenTime.status() } returns ScreenTimeStatus.Allowed(null)
        every { screenTime.hardStop() } returns false
        every { queueStore.get() } returns listOf(video("queued"))
        coEvery { extractor.extractPlaybackSourceResult(any(), any(), any()) } returns
            YouTubeExtractionResult.Failure(YouTubeExtractionFailure.FAILED)
        coEvery { youTubeService.loadKidsHome() } returns home
        coEvery { youTubeService.loadKidsTab("music") } returns music
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        dispatcher.scheduler.runCurrent()
        Dispatchers.resetMain()
    }

    private fun viewModel(kids: Boolean = true): YouTubeViewModel {
        val settings = mockk<YouTubeSettingsDataStore>(relaxed = true) {
            every { feedFilter } returns emptyFlow()
            every { deArrowEnabled } returns emptyFlow()
            every { recentSearches } returns emptyFlow()
            every { autoplayEnabled } returns flowOf(true)
            every { sponsorBlockModes } returns flowOf(YouTubeSettingsDataStore.DEFAULT_SPONSOR_BLOCK_MODES)
            every { maxVideoHeight } returns flowOf(YouTubeSettingsDataStore.DEFAULT_MAX_VIDEO_HEIGHT)
            every { returnDislikeEnabled } returns flowOf(true)
            coEvery { isSponsorBlockEnabled() } returns false
            coEvery { isWatchHistoryEnabled() } returns true
        }
        val playerSettingsStore = mockk<PlayerSettingsDataStore>(relaxed = true) {
            every { playerSettings } returns flowOf(PlayerSettings(stillWatchingEnabled = false))
        }
        val resumeStore = mockk<YouTubeResumeStore>(relaxed = true)
        coEvery { resumeStore.get(any()) } returns null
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
            playRequests = playRequests,
            queueStore = queueStore,
            screenTime = screenTime,
            parentalControls = unrestrictedParentalControls(),
            authDataStore = authDataStore,
            savedStateHandle = SavedStateHandle(mapOf(YouTubeViewModel.KIDS_ARG to kids))
        )
        viewModelStore.put("youtube", viewModel)
        dispatcher.scheduler.advanceUntilIdle()
        return viewModel
    }

    private fun YouTubeViewModel.kids() = requireNotNull(uiState.value.kids)

    /** Nothing of regular YouTube was asked: no feed, search, watch page, history, account or action. */
    private fun verifyNoRegularYouTube() {
        coVerify(exactly = 0) { youTubeService.loadFeed(any(), any(), any()) }
        coVerify(exactly = 0) { youTubeService.loadBrowse(any()) }
        coVerify(exactly = 0) { youTubeService.loadMore(any(), any()) }
        coVerify(exactly = 0) { youTubeService.loadWatchNext(any(), any(), any()) }
        coVerify(exactly = 0) { youTubeService.loadPlayerInfo(any()) }
        coVerify(exactly = 0) { youTubeService.loadChapters(any()) }
        coVerify(exactly = 0) { youTubeService.loadVideoDetails(any()) }
        verify(exactly = 0) { youTubeService.newWatchSession(any(), any(), any()) }
        coVerify(exactly = 0) { youTubeService.setLikeStatus(any(), any()) }
        coVerify(exactly = 0) { youTubeService.searchSuggestions(any()) }
    }

    @Test
    fun `opens on the kids home, with its tabs and the videos of the tab it opened on`() {
        val viewModel = viewModel()

        assertEquals(home.tabs, viewModel.kids().tabs)
        assertEquals(0, viewModel.kids().selectedTab)
        assertEquals(shows, viewModel.kids().currentVideos)
        assertFalse(viewModel.kids().isLoading)
        // Nothing of the regular screen: no queue carried over from it.
        assertTrue(viewModel.uiState.value.queue.isEmpty())
        verifyNoRegularYouTube()
    }

    @Test
    fun `a tab loads its own videos once`() {
        val viewModel = viewModel()

        viewModel.selectKidsTab(1)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(music, viewModel.kids().currentVideos)

        viewModel.selectKidsTab(0)
        viewModel.selectKidsTab(1)
        dispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { youTubeService.loadKidsTab("music") }
    }

    @Test
    fun `a feed that can't be read is unavailable, and Retry asks the kids feed again`() {
        coEvery { youTubeService.loadKidsHome() } throws YouTubeKidsUnavailableException("broken")
        val viewModel = viewModel()

        assertTrue(viewModel.kids().failed)
        assertTrue(viewModel.kids().currentVideos.isEmpty())

        coEvery { youTubeService.loadKidsHome() } returns home
        viewModel.refresh()
        dispatcher.scheduler.advanceUntilIdle()
        assertFalse(viewModel.kids().failed)
        assertEquals(shows, viewModel.kids().currentVideos)
        coVerify(exactly = 2) { youTubeService.loadKidsHome() }
        verifyNoRegularYouTube()
    }

    @Test
    fun `videos from a section that isn't one of the tabs aren't filed under the first tab`() {
        coEvery { youTubeService.loadKidsHome() } returns home.copy(selectedTab = null, videos = listOf(video("opening")))
        coEvery { youTubeService.loadKidsTab("shows") } returns shows
        val viewModel = viewModel()

        assertEquals(YouTubeKidsState.UNLISTED_TAB, viewModel.kids().selectedTab)
        assertEquals(listOf("opening"), viewModel.kids().currentVideos.map { it.videoId })

        // The first tab loads its own videos rather than showing the opening section's.
        viewModel.selectKidsTab(0)
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals(shows, viewModel.kids().currentVideos)
        coVerify(exactly = 1) { youTubeService.loadKidsTab("shows") }
    }

    @Test
    fun `a tab that fails is unavailable on its own`() {
        coEvery { youTubeService.loadKidsTab("music") } throws IllegalStateException("offline")
        val viewModel = viewModel()

        viewModel.selectKidsTab(1)
        dispatcher.scheduler.advanceUntilIdle()

        assertTrue(viewModel.kids().failed)
        assertEquals(1, viewModel.kids().selectedTab)
    }

    @Test
    fun `up next is the feed's next video, and the end card offers the ones after it`() {
        val viewModel = viewModel()

        viewModel.play(shows[0])
        dispatcher.scheduler.advanceUntilIdle()

        val playback = requireNotNull(viewModel.uiState.value.playback)
        assertEquals("b", playback.upNext?.videoId)
        assertEquals(listOf("b", "c"), playback.related.map { it.videoId })
        assertNull(playback.actions)
        verifyNoRegularYouTube()
    }

    @Test
    fun `the last video of a tab has nothing after it`() {
        val viewModel = viewModel()

        viewModel.play(shows[2])
        dispatcher.scheduler.advanceUntilIdle()

        val playback = requireNotNull(viewModel.uiState.value.playback)
        assertNull(playback.upNext)
        assertTrue(playback.related.isEmpty())
    }

    @Test
    fun `autoplay carries on through the feed`() {
        val viewModel = viewModel()
        viewModel.play(shows[0])
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.autoplayNext(shows[1])
        dispatcher.scheduler.advanceUntilIdle()

        val playback = requireNotNull(viewModel.uiState.value.playback)
        assertEquals("b", playback.video.videoId)
        assertEquals(1, playback.autoplayStreak)
        assertEquals("c", playback.upNext?.videoId)
    }

    @Test
    fun `only the kids feed's own videos play`() {
        val viewModel = viewModel()

        viewModel.play(video("not-in-the-feed"))
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.playback)

        // Nor does one handed over from Home's YouTube row.
        playRequests.request(video("from-home"))
        dispatcher.scheduler.advanceUntilIdle()
        assertNull(viewModel.uiState.value.playback)

        viewModel.play(shows[0])
        dispatcher.scheduler.advanceUntilIdle()
        viewModel.playNext(video("related-from-youtube"))
        viewModel.autoplayNext(video("related-from-youtube"))
        dispatcher.scheduler.advanceUntilIdle()
        assertEquals("a", viewModel.uiState.value.playback?.video?.videoId)
        coVerify(exactly = 1) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    @Test
    fun `search, channels, menus, likes, subscriptions, playlists and comments do nothing`() {
        val viewModel = viewModel()
        viewModel.play(shows[0])
        dispatcher.scheduler.advanceUntilIdle()

        viewModel.selectFeed(YouTubeFeed.SEARCH)
        viewModel.searchFor("anything")
        viewModel.onSearchQueryChange("anything")
        viewModel.submitSearch()
        viewModel.openChannel(shows[0])
        viewModel.openMenu(shows[0])
        viewModel.rate(YouTubeLikeStatus.LIKE)
        viewModel.toggleSubscription()
        viewModel.openPlayingChannel()
        viewModel.loadPlayingPlaylists()
        viewModel.loadDetails()
        viewModel.loadMore()
        dispatcher.scheduler.advanceTimeBy(5_000)
        dispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNull(state.menu)
        assertTrue(state.browse.isEmpty())
        assertEquals(YouTubeFeed.HOME, state.selectedFeed)
        assertEquals("", state.searchQuery)
        verifyNoRegularYouTube()
        coVerify(exactly = 0) { youTubeService.loadPlaylistOptions(any()) }
        verify(exactly = 0) { queueStore.set(any()) }
    }

    @Test
    fun `screen time still applies`() {
        every { screenTime.status() } returns ScreenTimeStatus.DailyLimitReached
        val viewModel = viewModel()

        viewModel.play(shows[0])
        dispatcher.scheduler.advanceUntilIdle()

        assertEquals(ScreenTimeStatus.DailyLimitReached, viewModel.uiState.value.playback?.screenTimeBlock)
        coVerify(exactly = 0) { extractor.extractPlaybackSourceResult(any(), any(), any()) }
    }

    @Test
    fun `the regular screen never asks for the kids feed`() {
        val viewModel = viewModel(kids = false)

        assertNull(viewModel.uiState.value.kids)
        coVerify(exactly = 0) { youTubeService.loadKidsHome() }
    }

    @Test
    fun `YouTube Kids is open only to a kids profile with the rule on`() {
        val kidsProfile = ProfileRestrictions(isKidsProfile = true)
        assertTrue(youTubeKidsOpen(kidsProfile, KidsRules(youTubeKids = true)))
        assertFalse(youTubeKidsOpen(kidsProfile, KidsRules(youTubeKids = false)))
        assertFalse(youTubeKidsOpen(kidsProfile, KidsRules.Default))
        assertFalse(youTubeKidsOpen(ProfileRestrictions.None, KidsRules(youTubeKids = true)))
    }
}
