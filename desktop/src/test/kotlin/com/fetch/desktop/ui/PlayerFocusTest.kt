package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import com.fetch.desktop.AppState
import com.fetch.desktop.PlayerControls
import com.fetch.desktop.PlayerPanel
import com.fetch.desktop.PlayerSession
import com.fetch.desktop.StillWatchingPrompt
import com.fetch.desktop.player.PlaybackFailure
import com.fetch.desktop.player.embedded.EmbeddedMpv
import com.fetch.desktop.player.embedded.LibMpv
import com.fetch.desktop.youtube.YouTubePlayerExtras
import com.fetch.desktop.youtube.YouTubePlayerPanel
import com.fetch.tv.data.youtube.YouTubeVideo
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

/**
 * The built-in player from the keyboard: the real [PlayerScreen], with keys sent to it. Needs
 * libmpv for a session, and is skipped where it isn't installed (as EmbeddedMpvTest is).
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class PlayerFocusTest {
    /** Counts what the keys and buttons ask for; nothing plays. */
    private class Controls : PlayerControls {
        var pauses = 0
        override val speed = 1.0
        override fun togglePause() { pauses++ }
        override fun seekTo(seconds: Double) = Unit
        var seeks = 0
        override fun seekBy(seconds: Double) { seeks++ }
        var speeds = 0
        override fun changeSpeed(value: Double) { speeds++ }
    }

    private class Player(val state: AppState, val session: PlayerSession, val controls: Controls)

    private fun player(test: ComposeUiTest.(Player) -> Unit) {
        assumeTrue("libmpv not installed", LibMpv.available)
        val home = System.getProperty("user.home")
        System.setProperty("user.home", Files.createTempDirectory("player-focus").toString())
        val scope = CoroutineScope(Dispatchers.Unconfined)
        try {
            EmbeddedMpv.create(preferGpu = false).use { mpv ->
                mpv.pause(false)
                val session = PlayerSession(mpv)
                val controls = Controls()
                session.controls = controls
                val state = AppState(scope)
                KeyboardFocus.visible = false
                runComposeUiTest {
                    setContent {
                        FetchTheme {
                            Box(Modifier.fillMaxSize().trackKeyboardFocus()) {
                                Column(Modifier.underPlayer { true }) {
                                    SecondaryButton("Under the player", onClick = {})
                                }
                                PlayerScreen(state, session)
                            }
                        }
                    }
                    waitForIdle()
                    test(Player(state, session, controls))
                }
            }
        } finally {
            scope.cancel()
            System.setProperty("user.home", home)
        }
    }

    private fun ComposeUiTest.press(key: Key, shift: Boolean = false) {
        onAllNodes(isRoot())[0].performKeyInput { if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.wait(ms: Long) {
        mainClock.advanceTimeBy(ms)
        waitForIdle()
    }

    private fun ComposeUiTest.button(description: String) = onNode(hasContentDescription(description) and hasClickAction())
    /** The focused control's name; empty while the picture has the keyboard. */
    private fun ComposeUiTest.focused(): String = onAllNodes(isFocused() and hasClickAction()).fetchSemanticsNodes().firstOrNull()?.config?.let { c ->
        c.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: c.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
    }.orEmpty()

    private fun ComposeUiTest.tabTo(name: String) {
        repeat(40) {
            press(Key.Tab)
            if (focused() == name) return
        }
        throw AssertionError("Tab never reached $name")
    }

    private fun ComposeUiTest.controlsShown() = onAllNodes(hasContentDescription("Fullscreen")).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `Tab brings the hidden controls back, and they stay while one has focus`() = player {
        wait(5_000)
        assertEquals("hidden after a while", false, controlsShown())
        press(Key.Tab)
        assertEquals("back on Tab", true, controlsShown())
        button("Back").assertIsFocused()
        wait(10_000)
        assertEquals("kept while one has focus", true, controlsShown())
        button("Back").assertIsFocused()
    }

    @Test
    fun `Escape leaves the controls for the picture, and they hide again`() = player {
        press(Key.Tab)
        press(Key.Escape)
        onNode(isFocused() and hasClickAction()).assertDoesNotExist()
        wait(5_000)
        assertEquals(false, controlsShown())
        press(Key.Spacebar)
        assertEquals("the picture still has the keys", 1, it.controls.pauses)
    }

    @Test
    fun `a clicked button doesn't keep the keyboard`() = player {
        button("Stream info (I)").performMouseInput {
            click()
            // Over the control bar the pointer keeps it.
            moveBy(Offset(1f, 0f))
            exit()
        }
        waitForIdle()
        assertEquals(true, it.session.showInfo)
        press(Key.Spacebar)
        assertEquals("Space pauses", 1, it.controls.pauses)
        assertEquals("and doesn't press the button again", true, it.session.showInfo)
        wait(5_000)
        assertEquals(false, controlsShown())
        press(Key.Spacebar)
        assertEquals("the keys still work once the controls hide", 2, it.controls.pauses)
    }

    @Test
    fun `a panel opened from the keyboard takes focus, and gives it back to its button`() = player {
        tabTo("Audio")
        press(Key.Enter)
        assertEquals(PlayerPanel.AUDIO, it.session.panel)
        // The panel's own Audio tab, over the button.
        assertEquals("Audio", focused())
        press(Key.Tab)
        assertEquals("Subtitles", focused())
        press(Key.Enter)
        assertEquals(PlayerPanel.SUBTITLES, it.session.panel)
        press(Key.Escape)
        assertEquals(null, it.session.panel)
        wait(5_000)
        assertEquals("Audio", focused())
        assertEquals(true, controlsShown())
        press(Key.Enter)
        assertEquals("on the button again", PlayerPanel.AUDIO, it.session.panel)
    }

    @Test
    fun `the arrows move in an open panel, and leave the volume and the time alone`() = player {
        val volume = it.session.mpv.volume
        // Opened with the mouse: the first arrow goes into it.
        onNode(hasText("Audio") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        press(Key.DirectionDown)
        assertEquals("Audio", focused())
        press(Key.DirectionRight)
        assertEquals("Subtitles", focused())
        press(Key.DirectionLeft)
        // The edge of the panel holds.
        repeat(3) { press(Key.DirectionLeft) }
        repeat(3) { press(Key.DirectionUp) }
        assertEquals("Audio", focused())
        assertEquals(0, it.controls.seeks)
        assertEquals(volume, it.session.mpv.volume, 0.0)
        press(Key.Escape)
        press(Key.Escape)
        press(Key.DirectionRight)
        assertEquals("the player's again once it is closed", 1, it.controls.seeks)
    }

    @Test
    fun `the queue panel closes back to its button, and Escape then reaches the picture`() = player {
        tabTo("Queue")
        press(Key.Enter)
        assertEquals(true, it.state.extras.queuePanelOpen)
        assertEquals("Close", focused())
        press(Key.Enter)
        assertEquals(false, it.state.extras.queuePanelOpen)
        assertEquals("Queue", focused())
        press(Key.Escape)
        assertEquals("", focused())
        press(Key.Spacebar)
        assertEquals(1, it.controls.pauses)
    }

    @Test
    fun `a panel opened with the mouse leaves the keys with the player`() = player {
        onNode(hasText("Audio") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        assertEquals(PlayerPanel.AUDIO, it.session.panel)
        press(Key.Spacebar)
        assertEquals(1, it.controls.pauses)
        press(Key.Escape)
        assertEquals(null, it.session.panel)
        press(Key.Spacebar)
        assertEquals(2, it.controls.pauses)
    }

    @Test
    fun `a menu opened from the keyboard is used from it`() = player {
        tabTo("Speed: Normal")
        press(Key.Enter)
        press(Key.DirectionDown)
        press(Key.Enter)
        assertEquals("a value was picked", 1, it.controls.speeds)
        press(Key.Escape)
        press(Key.Spacebar)
        assertEquals("the player has the keys after it", 1, it.controls.pauses)
    }

    @Test
    fun `Tab goes round the buttons, both ways, and stops only on them`() = player {
        val round = mutableListOf<String>()
        press(Key.Tab)
        while (round.size < 40 && (round.isEmpty() || focused() != round.first())) {
            round += focused()
            press(Key.Tab)
        }
        assertEquals("Back", round.first())
        assertEquals("Stream info (I)", round.last())
        assertEquals("every stop is a named control: $round", false, round.any(String::isEmpty))
        assertEquals("the page under the player isn't one: $round", false, "Under the player" in round)
        assertEquals("$round", true, round.containsAll(listOf("Pause", "Mute", "Fullscreen", "Audio", "Subtitles", "Queue")))
        press(Key.Tab, shift = true)
        assertEquals(round.last(), focused())
    }

    @Test
    fun `when the focused button goes away the player has the keys`() = player {
        it.session.resumedFromSec = 30.0
        it.session.nextEpisode = Video(id = "tt1:1:2", title = "Two", released = null, thumbnail = null, season = 1, episode = 2, overview = null)
        waitForIdle()
        tabTo("Next episode")
        it.session.nextEpisode = null
        waitForIdle()
        press(Key.Spacebar)
        assertEquals(1, it.controls.pauses)
    }

    @Test
    fun `letters typed in a panel's field aren't the player's keys`() = player {
        val extras = YouTubePlayerExtras(YouTubeVideo(videoId = "v", title = "Video", thumbnailUrl = ""), load = 1)
        it.session.loads = 1
        it.session.youTube = extras
        extras.panel = YouTubePlayerPanel.SAVE
        waitForIdle()
        onNode(hasSetTextAction()).performMouseInput { click() }
        waitForIdle()
        onNode(hasSetTextAction()).assertIsFocused()
        press(Key.I)
        assertEquals("I is a letter here", false, it.session.showInfo)
        press(Key.Escape)
        assertEquals("Escape still closes the panel", null, extras.panel)
        press(Key.I)
        assertEquals(true, it.session.showInfo)
    }

    @Test
    fun `still watching takes Enter and Escape itself`() = player {
        var on = 0
        press(Key.Tab)
        it.state.javaClass.getDeclaredMethod("setStillWatching", StillWatchingPrompt::class.java).apply { isAccessible = true }
            .invoke(it.state, StillWatchingPrompt("S1 E4") { on++ })
        waitForIdle()
        assertEquals("Keep watching", focused())
        pressOnTop(Key.Enter)
        assertEquals(1, on)
        assertEquals(null, it.state.stillWatching)
        press(Key.Spacebar)
        assertEquals("the player has the keys again", 1, it.controls.pauses)
    }

    @Test
    fun `an error starts on its first button, with the player's keys still working`() = player {
        it.session.mpv.javaClass.getDeclaredMethod("setFailure", PlaybackFailure::class.java).apply { isAccessible = true }
            .invoke(it.session.mpv, PlaybackFailure.plain("Couldn't play this"))
        waitForIdle()
        onNode(hasText("Close") and hasClickAction()).assertIsFocused()
        pressOnTop(Key.I)
        assertEquals(true, it.session.showInfo)
        pressOnTop(Key.I)
        assertEquals("let go again, so not a held key", false, it.session.showInfo)
    }

    @Test
    fun `the sleep timer's question comes before an error, and help opens over one`() = player {
        it.session.mpv.javaClass.getDeclaredMethod("setFailure", PlaybackFailure::class.java).apply { isAccessible = true }
            .invoke(it.session.mpv, PlaybackFailure.plain("Couldn't play this"))
        waitForIdle()
        it.state.sleepTimer.let { timer ->
            timer.javaClass.getDeclaredMethod("setPromptSecondsLeft", Int::class.javaObjectType).apply { isAccessible = true }.invoke(timer, 60)
        }
        waitForIdle()
        assertEquals("Keep watching", focused())
        onNode(hasText("Keep watching") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        assertEquals(null, it.state.sleepTimer.promptSecondsLeft)
        onNode(hasText("Close") and hasClickAction()).assertExists()
        onAllNodes(isRoot()).let { roots -> roots[roots.fetchSemanticsNodes().lastIndex].performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Slash) } } }
        waitForIdle()
        onNode(hasText("Keyboard shortcuts")).assertExists()
        pressOnTop(Key.Escape)
        onNode(hasText("Keyboard shortcuts")).assertDoesNotExist()
        onNode(hasText("Close") and hasClickAction()).assertExists()
    }

    /** To the prompt over the player, as the window sends it. */
    private fun ComposeUiTest.pressOnTop(key: Key) {
        val roots = onAllNodes(isRoot())
        roots[roots.fetchSemanticsNodes().lastIndex].performKeyInput { pressKey(key) }
        waitForIdle()
    }
}
