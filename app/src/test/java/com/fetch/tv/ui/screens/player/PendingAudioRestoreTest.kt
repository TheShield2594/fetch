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

/** The audio track picked before an addon-subtitle refresh comes back by its id, not its title. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PendingAudioRestoreTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val controller = PlayerRuntimeControllerHarness.create(scope)

    @After
    fun tearDown() = scope.cancel()

    private fun restore(language: String?, tracks: List<TrackInfo>): Int? {
        controller.pendingAudioSelectionAfterSubtitleRefresh = PlayerRuntimeController.PendingAudioSelection(
            language = language,
            name = tracks[1].name,
            streamUrl = controller.currentStreamUrl,
            trackId = tracks[1].trackId
        )
        return controller.maybeRestorePendingAudioSelectionAfterSubtitleRefresh(tracks)
    }

    @Test
    fun `two same-named tracks in one language restore the one picked`() {
        val tracks = listOf(
            TrackInfo(index = 0, name = "English", language = "en", trackId = "1"),
            TrackInfo(index = 1, name = "English", language = "en", trackId = "2")
        )
        assertEquals(1, restore("en", tracks))
    }

    @Test
    fun `two same-named tracks with no language restore the one picked`() {
        val tracks = listOf(
            TrackInfo(index = 0, name = "Audio 1", language = null, trackId = "1"),
            TrackInfo(index = 1, name = "Audio 1", language = null, trackId = "2")
        )
        assertEquals(1, restore(null, tracks))
    }
}
