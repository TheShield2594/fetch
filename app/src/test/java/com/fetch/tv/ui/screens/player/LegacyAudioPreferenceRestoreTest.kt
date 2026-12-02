package com.fetch.tv.ui.screens.player

import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** An audio preference saved before #774's label change restores the saved track, not its neighbour. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LegacyAudioPreferenceRestoreTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val controller = PlayerRuntimeControllerHarness.create(scope)

    @After
    fun tearDown() = scope.cancel()

    private val tracks = listOf(
        TrackInfo(index = 0, name = "English", language = "en", trackId = "1"),
        TrackInfo(index = 1, name = "English", language = "en", trackId = "2")
    )

    private fun restore(savedName: String) = controller.findMatchingTrackIndex(
        tracks,
        PlayerRuntimeController.RememberedTrackSelection(language = "en", name = savedName, trackId = "2")
    )

    @Test
    fun `an old suffixed name restores the saved track id`() {
        assertEquals(1, restore("English (AAC 5.1)"))
    }

    @Test
    fun `an old und name from mpv restores the saved track id`() {
        assertEquals(1, restore("und (AAC 5.1)"))
    }

    @Test
    fun `an old audio-description name restores the saved track id`() {
        val described = listOf(
            TrackInfo(index = 0, name = "English", language = "en", trackId = "1", describesVideo = true),
            TrackInfo(index = 1, name = "English", language = "en", trackId = "2", describesVideo = true)
        )
        assertEquals(
            1,
            controller.findMatchingTrackIndex(
                described,
                PlayerRuntimeController.RememberedTrackSelection(
                    language = "en",
                    name = "English (AAC 5.1) · Audio description",
                    trackId = "2"
                )
            )
        )
    }
}
