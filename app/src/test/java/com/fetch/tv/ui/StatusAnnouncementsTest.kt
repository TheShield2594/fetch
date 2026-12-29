package com.fetch.tv.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertCountEquals
import com.fetch.tv.R
import com.fetch.tv.ui.components.EmptyScreenState
import com.fetch.tv.ui.components.ErrorState
import com.fetch.tv.ui.components.LoadingIndicator
import com.fetch.tv.ui.screens.player.LoadingOverlay
import com.fetch.tv.ui.screens.player.PlayerUiState
import com.fetch.tv.ui.screens.player.StreamSourcesSidePanel
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Loading, empty and error messages reach TalkBack without taking focus (#1746). */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class StatusAnnouncementsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun string(id: Int) = compose.activity.getString(id)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent { FetchTheme { content() } }
        compose.waitForIdle()
    }

    private fun SemanticsNodeInteraction.assertAnnounced() =
        assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

    @Test
    fun `an error says why while Retry takes the focus`() {
        show { ErrorState(message = "The guide is away.", onRetry = {}, requestInitialFocus = true) }
        compose.onNode(hasText("The guide is away.", substring = true)).assertAnnounced()
        compose.onNodeWithText(string(R.string.action_retry)).assertIsFocused()
    }

    @Test
    fun `an empty screen announces its title and subtitle`() {
        show { EmptyScreenState(title = "Nothing here", subtitle = "Add an addon") }
        compose.onNodeWithText("Nothing here").assertAnnounced()
        compose.onNodeWithText("Add an addon").assertAnnounced()
    }

    @Test
    fun `a spinner is named, unless the text beside it says what is going on`() {
        show {
            LoadingIndicator()
            LoadingIndicator(contentDescription = null)
        }
        compose.onAllNodesWithContentDescription(string(R.string.discover_loading)).assertCountEquals(1)
    }

    @Test
    fun `the player's loading message is announced`() {
        show { LoadingOverlay(visible = true, backdropUrl = null, logoUrl = null, message = "Preparing stream") }
        compose.onNodeWithText("Preparing stream").assertAnnounced()
    }

    @Test
    fun `the sources panel says it is loading`() {
        show { SourcesPanel(PlayerUiState(isLoadingSourceStreams = true)) }
        compose.onNodeWithContentDescription(string(R.string.discover_loading)).assertAnnounced()
    }

    @Test
    fun `the sources panel announces an error and an empty list`() {
        show {
            SourcesPanel(PlayerUiState(sourceStreamsError = "No answer"))
            SourcesPanel(PlayerUiState())
        }
        compose.onNodeWithText("No answer").assertAnnounced()
        compose.onNodeWithText(string(R.string.sources_no_streams)).assertAnnounced()
    }

    @Composable
    private fun SourcesPanel(state: PlayerUiState) =
        StreamSourcesSidePanel(state, onClose = {}, onReload = {}, onAddonFilterSelected = {}, onStreamSelected = {})
}
