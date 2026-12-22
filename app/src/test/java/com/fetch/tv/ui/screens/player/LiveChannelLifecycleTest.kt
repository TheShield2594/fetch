package com.fetch.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Coming back to the app with a channel on (#1688): it goes on, live, if it was playing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LiveChannelLifecycleTest {
    private val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher())
    private var state = Player.STATE_READY
    private val player = mockk<ExoPlayer>(relaxed = true) {
        every { playbackState } answers { state }
        every { stop() } answers { state = Player.STATE_IDLE }
        every { playWhenReady } returns true
        every { isPlaying } returns true
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun controller(contentType: String) = PlayerRuntimeControllerHarness.create(
        scope, mapOf("contentType" to contentType, "contentId" to "chan-1", "videoId" to "chan-1")
    ).also { it._exoPlayer = player }

    private fun PlayerRuntimeController.awayAndStarted() {
        pauseForLifecycle()
        stopForLifecycle()
        startForLifecycle()
    }

    @Test
    fun `a channel that was playing comes back at the live edge, still meant to play`() {
        val controller = controller("tv")
        controller.awayAndStarted()
        verify { player.seekToDefaultPosition() }
        verify { player.prepare() }
        assertTrue(controller.resumePlaybackAfterTransientPause)
    }

    @Test
    fun `a channel the viewer paused stays paused where it was`() {
        val controller = controller("tv")
        controller.userPausedManually = true
        controller.awayAndStarted()
        verify(exactly = 0) { player.seekToDefaultPosition() }
        verify { player.prepare() }
        assertFalse(controller.resumePlaybackAfterTransientPause)
    }

    @Test
    fun `a film waits for play, where it was`() {
        val controller = controller("movie")
        controller.awayAndStarted()
        verify(exactly = 0) { player.seekToDefaultPosition() }
        assertFalse(controller.resumePlaybackAfterTransientPause)
    }
}
