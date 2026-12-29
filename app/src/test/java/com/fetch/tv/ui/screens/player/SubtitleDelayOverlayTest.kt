package com.fetch.tv.ui.screens.player

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import com.fetch.tv.R
import com.fetch.tv.ui.theme.FetchTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * The subtitle delay's slider and buttons are really focused, so a screen reader finds them, hears
 * the delay and can set it (#1743). They used to be drawn as focused with the video behind focused.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class SubtitleDelayOverlayTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var delayMs by mutableIntStateOf(0)
    private var syncOpened = 0
    private val keysReachingThePlayer = mutableListOf<Key>()

    private fun show(direction: LayoutDirection = LayoutDirection.Ltr) {
        val slider = FocusRequester()
        compose.setContent {
            FetchTheme {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(Modifier.onKeyEvent { keysReachingThePlayer += it.key; false }) {
                        SubtitleDelayOverlay(
                            subtitleDelayMs = delayMs,
                            sliderFocusRequester = slider,
                            onAdjustDelay = { delayMs += it },
                            onResetDelay = { delayMs = 0 },
                            onOpenSyncByLine = { syncOpened++ }
                        )
                    }
                }
            }
        }
        compose.runOnIdle { slider.requestFocus() }
        compose.waitForIdle()
    }

    private val slider get() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
    private val reset get() = compose.onNodeWithText(compose.activity.getString(R.string.subtitle_delay_reset))
    private val syncLine get() = compose.onNodeWithText(compose.activity.getString(R.string.player_sync_line))

    private fun assertDelayRead() = slider.assert(
        SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, formatSubtitleDelay(delayMs))
    )

    @Test
    fun `the slider is focused and Left and Right change the delay it reads`() {
        show()
        slider.assertIsFocused()
        assertDelayRead()

        slider.performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(2 * SUBTITLE_DELAY_STEP_MS, delayMs) }
        assertDelayRead()

        slider.performKeyInput { pressKey(Key.DirectionLeft) }
        compose.runOnIdle { assertEquals(SUBTITLE_DELAY_STEP_MS, delayMs) }
        slider.assertIsFocused()
    }

    @Test
    fun `Right is later in a right-to-left language too`() {
        show(LayoutDirection.Rtl)
        slider.performKeyInput { pressKey(Key.DirectionRight) }
        compose.runOnIdle { assertEquals(SUBTITLE_DELAY_STEP_MS, delayMs) }
    }

    @Test
    fun `the arrow keys go between the slider and both buttons`() {
        show()
        slider.performKeyInput { pressKey(Key.DirectionDown) }
        syncLine.assertIsFocused()
        syncLine.performKeyInput { pressKey(Key.DirectionLeft) }
        reset.assertIsFocused()
        reset.performKeyInput { pressKey(Key.DirectionRight) }
        syncLine.assertIsFocused()
        syncLine.performKeyInput { pressKey(Key.DirectionDown) }
        syncLine.assertIsFocused()
        syncLine.performKeyInput { pressKey(Key.DirectionUp) }
        slider.assertIsFocused()
    }

    @Test
    fun `the buttons keep their sides in a right-to-left language`() {
        show(LayoutDirection.Rtl)
        slider.performKeyInput { pressKey(Key.DirectionDown) }
        syncLine.performKeyInput { pressKey(Key.DirectionRight) }
        reset.assertIsFocused()
        reset.performKeyInput { pressKey(Key.DirectionLeft) }
        syncLine.assertIsFocused()
    }

    @Test
    fun `OK runs the focused button and Reset goes back to the slider`() {
        delayMs = 5 * SUBTITLE_DELAY_STEP_MS
        show()
        slider.performKeyInput { pressKey(Key.DirectionDown) }
        syncLine.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(1, syncOpened) }

        syncLine.performKeyInput { pressKey(Key.DirectionLeft) }
        reset.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(0, delayMs) }
        slider.assertIsFocused()
    }

    @Test
    fun `OK and the arrow keys on the slider don't reach the player`() {
        show()
        slider.performKeyInput {
            pressKey(Key.DirectionCenter)
            pressKey(Key.DirectionUp)
            pressKey(Key.DirectionRight)
            pressKey(Key.MediaPlayPause)
        }
        // Play/pause still does its job.
        compose.runOnIdle { assertEquals(setOf(Key.MediaPlayPause), keysReachingThePlayer.toSet()) }
    }

    @Test
    fun `a screen reader sets the slider to a step inside the range`() {
        show()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(SUBTITLE_DELAY_STEP_MS * 3.4f) }
        compose.runOnIdle { assertEquals(3 * SUBTITLE_DELAY_STEP_MS, delayMs) }
        assertDelayRead()
        assertEquals(SUBTITLE_DELAY_MAX_MS, subtitleDelayTargetMs(SUBTITLE_DELAY_MAX_MS + 1_000f))
        assertEquals(SUBTITLE_DELAY_MIN_MS, subtitleDelayTargetMs(SUBTITLE_DELAY_MIN_MS - 1_000f))
    }

    @Test
    fun `Play or Pause bringing the controls up leaves the overlay on screen`() {
        val open = PlayerUiState(activeOverlay = PlayerOverlay.SUBTITLE_DELAY, showLoadingOverlay = false)
        assertTrue(open.copy(showControls = false).isSubtitleDelayOverlayVisible)
        assertTrue(open.copy(showControls = true).isSubtitleDelayOverlayVisible)
        assertFalse(open.copy(activeOverlay = null).isSubtitleDelayOverlayVisible)
        assertFalse(open.copy(error = "Failed").isSubtitleDelayOverlayVisible)
    }
}
