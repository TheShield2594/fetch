package com.fetch.tv.ui.screens.tmdb

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import com.fetch.tv.ui.components.posteroptions.LocalParentalTitleDialogHost
import com.fetch.tv.ui.components.posteroptions.PosterOptionsState
import com.fetch.tv.ui.theme.FetchTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A company, network or person page that didn't load has only Retry to select, so the remote must
 * already be on it, and again when the retry fails too.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class TmdbEntityBrowseErrorFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val uiState = MutableStateFlow<TmdbEntityBrowseUiState>(TmdbEntityBrowseUiState.Loading)
    private val viewModel = mockk<TmdbEntityBrowseViewModel>(relaxed = true) {
        every { uiState } returns this@TmdbEntityBrowseErrorFocusTest.uiState
        every { watchedMovieIds } returns MutableStateFlow(emptySet())
        every { watchedSeriesIds } returns MutableStateFlow(emptySet())
        every { posterOptions } returns mockk(relaxed = true) {
            every { state } returns MutableStateFlow(PosterOptionsState())
        }
        every { retry() } answers { this@TmdbEntityBrowseErrorFocusTest.uiState.value = TmdbEntityBrowseUiState.Loading }
    }

    @Before
    fun openFailedPage() {
        // The loading indicator never stops moving, so the test moves the clock itself.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalParentalTitleDialogHost provides {}) {
                FetchTheme {
                    TmdbEntityBrowseScreen(viewModel = viewModel, onBackPress = {}, onNavigateToDetail = { _, _, _ -> })
                }
            }
        }
        advance(1_000)
        fail()
        advance(1_000)
    }

    private fun advance(ms: Long) = compose.mainClock.advanceTimeBy(ms)

    private fun fail() {
        uiState.value = TmdbEntityBrowseUiState.Error("Couldn't load this page")
    }

    private fun retry() = compose.onNodeWithText("Retry")

    @Test
    fun `Retry has focus when the page fails to load`() {
        retry().assertIsFocused()
    }

    @Test
    fun `Retry has focus again when the retry fails`() {
        retry().performSemanticsAction(SemanticsActions.OnClick)
        advance(1_000)
        retry().assertDoesNotExist()
        fail()
        advance(1_000)
        retry().assertIsFocused()
    }

    @Test
    fun `Retry keeps focus when the retry fails at once`() {
        retry().performSemanticsAction(SemanticsActions.OnClick)
        // Still fading to the loading indicator.
        advance(50)
        fail()
        advance(1_000)
        retry().assertIsFocused()
    }
}
