package com.fetch.tv.ui.screens.player

import com.fetch.tv.core.livetv.LiveChannelStreams
import com.fetch.tv.core.livetv.LiveTvChannels
import io.mockk.coVerify
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The stream that last played on a live channel, tried first (#1686). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RememberedLiveStreamTest {
    private val scope = TestScope(StandardTestDispatcher())
    // The relaxed mocks behind the controller's start-up work throw; that mustn't end the work tested here.
    private val controllerScope = CoroutineScope(
        scope.coroutineContext + SupervisorJob() + CoroutineExceptionHandler { _, _ -> }
    )
    private val url = "https://iptv.example/live/1.m3u8"
    private val key = LiveChannelStreams.cacheKey("tv", "ch1")

    private val requestIds = mutableListOf<String>()

    private fun controller(type: String = "tv", remembered: Boolean = false): PlayerRuntimeController {
        val id = PlaybackRequests.put(PlaybackRequest(url, autoSelected = true, rememberedLive = remembered))
        requestIds += id
        return PlayerRuntimeControllerHarness.create(
            controllerScope,
            mapOf("requestId" to id, "contentType" to type, "contentId" to "ch1", "videoId" to "ch1", "title" to "One", "addonName" to "IPTV", "audioDelayMs" to "250")
        )
    }

    @After
    fun tearDown() {
        controllerScope.cancel()
        requestIds.forEach(PlaybackRequests::remove)
        scope.cancel()
        LiveChannelStreams.clearForTest()
        LiveTvChannels.clearForTest()
    }

    @Test
    fun `a channel's stream is kept once it shows a picture`() {
        val controller = controller()
        controller.rememberLiveStreamThatPlayed()
        scope.runCurrent()
        coVerify(exactly = 1) {
            controller.streamLinkCacheDataStore.save(
                contentKey = key, url = url, streamName = any(), headers = any(), audioDelayMs = 250, addonName = "IPTV"
            )
        }
    }

    @Test
    fun `a clip refused before it showed a picture isn't kept`() {
        val controller = controller()
        controller.placeholderStreamUrl = url
        controller.rememberLiveStreamThatPlayed()
        scope.runCurrent()
        assertNothingKept(controller)
    }

    private fun assertNothingKept(controller: PlayerRuntimeController) = coVerify(exactly = 0) {
        controller.streamLinkCacheDataStore.save(
            any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
        )
    }

    @Test
    fun `a film's stream isn't kept as a channel's`() {
        val controller = controller(type = "movie")
        controller.rememberLiveStreamThatPlayed()
        scope.runCurrent()
        assertNothingKept(controller)
    }

    @Test
    fun `a kept stream that shows nothing in time is forgotten and the addons are asked`() {
        val controller = controller(remembered = true)
        controller.watchRememberedLiveStream()
        scope.advanceTimeBy(LiveChannelStreams.START_TIMEOUT_MS - 1)
        assertFalse(controller._uiState.value.findLiveStreamAgain)
        scope.advanceTimeBy(2)
        scope.runCurrent()
        assertTrue(controller._uiState.value.findLiveStreamAgain)
        coVerify(exactly = 1) { controller.streamLinkCacheDataStore.remove(key) }
    }

    @Test
    fun `a kept stream that fails is given up at once, and only once`() {
        val controller = controller(remembered = true)
        assertTrue(controller.giveUpRememberedLiveStream())
        assertFalse(controller.giveUpRememberedLiveStream())
        scope.runCurrent()
        assertTrue(controller._uiState.value.findLiveStreamAgain)
    }

    @Test
    fun `a kept stream that plays is left alone`() {
        val controller = controller(remembered = true)
        controller.watchRememberedLiveStream()
        controller.hasRenderedFirstFrame = true
        controller.rememberLiveStreamThatPlayed()
        scope.advanceTimeBy(LiveChannelStreams.START_TIMEOUT_MS * 2)
        scope.runCurrent()
        assertFalse(controller._uiState.value.findLiveStreamAgain)
        coVerify(exactly = 0) { controller.streamLinkCacheDataStore.remove(any()) }
    }
}
