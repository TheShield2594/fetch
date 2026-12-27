package com.fetch.tv.ui.screens.stream

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.fetch.tv.core.streams.StreamBadgeSettings
import com.fetch.tv.data.local.PlayerPreference
import com.fetch.tv.domain.model.Stream
import com.fetch.tv.ui.theme.FetchTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * Auto-play can have its stream before the player choice (this app, another one, or ask) has been
 * read. It is handed over once, so it has to wait for the choice: giving up left the title on the
 * loading screen with nothing playing.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class StreamScreenAutoPlayTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val preference = MutableStateFlow<PlayerPreference?>(null)
    private val played = mutableListOf<StreamPlaybackInfo>()
    private val link = StreamPlaybackInfo(
        url = "https://example.com/movie.mkv", title = "Movie", streamName = "4K", year = null, isExternal = false,
        infoHash = null, ytId = null, headers = null, contentId = "tt1", contentType = "movie", contentName = "Movie",
        poster = null, backdrop = null, logo = null, videoId = "tt1", season = null, episode = null,
        episodeTitle = null, bingeGroup = null, profileId = 1
    )
    private val loading = StreamScreenUiState(
        videoId = "tt1",
        contentType = "movie",
        title = "Movie",
        autoPlayDecided = true,
        isDirectAutoPlayFlow = true,
        showDirectAutoPlayOverlay = true
    )

    private fun show(state: StreamScreenUiState) {
        val viewModel = mockk<StreamScreenViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(state)
            every { playerPreference } returns preference.filterNotNull()
            every { streamBadgeSettings } returns flowOf(StreamBadgeSettings())
            every { isAutoNextContinuationAborted() } returns false
            coEvery { resolveStreamForPlayback(any(), any()) } returns link
        }
        compose.setContent {
            FetchTheme {
                StreamScreen(
                    viewModel = viewModel,
                    onBackPress = {},
                    onStreamSelected = {},
                    onAutoPlayResolved = { played += it }
                )
            }
        }
        compose.waitForIdle()
        assertEquals(emptyList<StreamPlaybackInfo>(), played)
        preference.value = PlayerPreference.INTERNAL
        compose.waitForIdle()
    }

    @Test
    fun `a picked stream plays once the player choice has loaded`() {
        show(loading.copy(autoPlayStream = mockk<Stream>(relaxed = true)))
        assertEquals(listOf(link), played)
    }

    @Test
    fun `a reused link plays once the player choice has loaded`() {
        show(loading.copy(autoPlayPlaybackInfo = link))
        assertEquals(listOf(link), played)
    }
}
