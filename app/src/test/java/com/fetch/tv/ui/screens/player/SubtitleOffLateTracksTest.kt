package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.SubtitleMode
import com.fetch.tv.data.local.SubtitleStyleSettings
import com.fetch.tv.data.local.suppressPlayerTextAutoSelect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Subtitle Off mode with subtitle tracks that arrive after the first automatic selection (#947),
 * driven through a real [PlayerRuntimeController].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SubtitleOffLateTracksTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val controller = PlayerRuntimeControllerHarness.create(scope)

    private val englishAudio = TrackInfo(index = 0, name = "English", language = "en", isSelected = true)
    private val fullEnglish = TrackInfo(index = 0, name = "English", language = "en")
    private val forcedEnglish = TrackInfo(index = 1, name = "English (Forced)", language = "en", isForced = true)

    @After
    fun tearDown() = scope.cancel()

    /** Startup: audio known, no subtitle tracks yet, then the first automatic pass. */
    private fun startInOffMode(useForcedSubtitles: Boolean) {
        val style = SubtitleStyleSettings(mode = SubtitleMode.OFF, useForcedSubtitles = useForcedSubtitles)
        // ExoPlayer's own text selection stays off from the start, whatever arrives later.
        assertTrue(style.suppressPlayerTextAutoSelect)
        controller._uiState.update {
            it.copy(
                subtitleStyle = style,
                audioTracks = listOf(englishAudio),
                selectedAudioTrackIndex = 0,
                subtitleTracks = emptyList(),
                selectedSubtitleTrackIndex = -1
            )
        }
        controller.hasScannedTextTracksOnce = false
        controller.tryAutoSelectPreferredSubtitleFromAvailableTracks()
        assertEquals(-1, controller._uiState.value.selectedSubtitleTrackIndex)
    }

    /** The subtitle tracks are published after the first pass, and selection runs again. */
    private fun publishLateTracks() {
        controller._uiState.update { it.copy(subtitleTracks = listOf(fullEnglish, forcedEnglish)) }
        controller.hasScannedTextTracksOnce = true
        controller.tryAutoSelectPreferredSubtitleFromAvailableTracks()
    }

    @Test
    fun `Off with forced subtitles off selects no text track when tracks arrive late`() {
        startInOffMode(useForcedSubtitles = false)
        publishLateTracks()
        assertEquals(-1, controller._uiState.value.selectedSubtitleTrackIndex)
        assertEquals(null, controller._uiState.value.selectedAddonSubtitle)
    }

    @Test
    fun `Off with forced subtitles on selects only the matching forced track`() {
        startInOffMode(useForcedSubtitles = true)
        publishLateTracks()
        assertEquals(forcedEnglish.index, controller._uiState.value.selectedSubtitleTrackIndex)
    }

    @Test
    fun `Off never selects a full track, even when only a full track arrives`() {
        startInOffMode(useForcedSubtitles = true)
        controller._uiState.update { it.copy(subtitleTracks = listOf(fullEnglish)) }
        controller.hasScannedTextTracksOnce = true
        controller.tryAutoSelectPreferredSubtitleFromAvailableTracks()
        assertEquals(-1, controller._uiState.value.selectedSubtitleTrackIndex)
    }
}
