package com.fetch.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.fetch.desktop.youtube.YouTubeUpNextPrompt
import com.fetch.tv.data.youtube.YouTubeVideo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Panels and prompts take the keyboard, keep it, and give it back (#1751). */
@OptIn(ExperimentalTestApi::class)
class PanelLayerTest {
    @Before
    fun byKeyboard() {
        KeyboardFocus.visible = true
    }

    @After
    fun reset() {
        KeyboardFocus.visible = false
        UnfocusedKeys.handler = null
        assertEquals("every layer counted out", 0, UnfocusedKeys.layers)
    }

    /** To the layer on top, as the window sends it. */
    private fun ComposeUiTest.press(key: Key) {
        val roots = onAllNodes(isRoot())
        roots[roots.fetchSemanticsNodes().lastIndex].performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.page(done: MutableList<String>, panel: @androidx.compose.runtime.Composable () -> Unit) {
        setContent {
            FetchTheme {
                Box(Modifier.fillMaxSize().trackKeyboardFocus()) {
                    Row(Modifier.align(Alignment.BottomStart)) {
                        Box(Modifier.testTag("one").size(40.dp).fetchClickable { done += "one" })
                        Box(Modifier.testTag("two").size(40.dp).fetchClickable { done += "two" })
                    }
                    panel()
                }
            }
        }
        waitForIdle()
    }

    @Test
    fun `a panel takes focus, keeps Tab, and gives it back on Escape`() = runComposeUiTest {
        var open by mutableStateOf(false)
        page(mutableListOf()) {
            if (open) PanelLayer(onDismiss = { open = false }) {
                Column {
                    Box(Modifier.testTag("close").size(40.dp).fetchClickable { open = false })
                    Box(Modifier.testTag("play").size(40.dp).fetchClickable {})
                }
            }
        }
        press(Key.Tab)
        press(Key.Tab)
        onNodeWithTag("two").assertIsFocused()
        open = true
        waitForIdle()
        onNodeWithTag("close").assertIsFocused()
        press(Key.Tab)
        onNodeWithTag("play").assertIsFocused()
        press(Key.Tab)
        onNodeWithTag("close").assertIsFocused()
        press(Key.Escape)
        assertEquals(false, open)
        onNodeWithTag("two").assertIsFocused()
        press(Key.Tab)
        onNodeWithTag("one").assertIsFocused()
    }

    @Test
    fun `focus finds the next control when the one it was on goes away`() = runComposeUiTest {
        var counting by mutableStateOf(true)
        page(mutableListOf()) {
            PanelLayer(onDismiss = {}) {
                Row {
                    if (counting) Box(Modifier.testTag("cancel").size(40.dp).fetchClickable { counting = false })
                    Box(Modifier.testTag("close").size(40.dp).fetchClickable {})
                }
            }
        }
        onNodeWithTag("cancel").assertIsFocused()
        press(Key.Enter)
        onNodeWithTag("close").assertIsFocused()
    }

    @Test
    fun `Escape closes a panel with nothing in it yet`() = runComposeUiTest {
        var open by mutableStateOf(true)
        page(mutableListOf()) { if (open) PanelLayer(onDismiss = { open = false }) {} }
        press(Key.Escape)
        assertEquals(false, open)
    }

    @Test
    fun `keys a panel has no use for go on only when asked`() = runComposeUiTest {
        val passed = mutableListOf<Key>()
        UnfocusedKeys.handler = { passed.add(it.key) }
        var passes by mutableStateOf(false)
        page(mutableListOf()) { PanelLayer(onDismiss = {}, passKeys = passes) { Box(Modifier.size(40.dp).fetchClickable {}) } }
        press(Key.F)
        passes = true
        waitForIdle()
        press(Key.F)
        assertEquals(listOf(Key.F), passed)
    }

    @Test
    fun `a notice has the focus itself, so a key on its way doesn't answer it`() = runComposeUiTest {
        val done = mutableListOf<String>()
        var open by mutableStateOf(false)
        page(done) {
            if (open) NoticeLayer(Alignment.TopEnd, "News has started", onDismiss = { open = false }) {
                Box(Modifier.testTag("watch").size(40.dp).fetchClickable { done += "watch" })
            }
        }
        press(Key.Tab)
        open = true
        waitForIdle()
        onNode(hasContentDescription("News has started") and isFocused()).assertExists()
        press(Key.Enter)
        assertEquals(emptyList<String>(), done)
        press(Key.Tab)
        onNodeWithTag("watch").assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf("watch"), done)
        press(Key.Escape)
        assertEquals(false, open)
        onNodeWithTag("one").assertIsFocused()
    }

    @Test
    fun `a notice leaves the mouse alone`() = runComposeUiTest {
        KeyboardFocus.visible = false
        val done = mutableListOf<String>()
        page(done) { NoticeLayer(Alignment.TopEnd, "News has started", onDismiss = {}) { Box(Modifier.testTag("watch").size(40.dp).fetchClickable { done += "watch" }) } }
        onNode(hasContentDescription("News has started") and isFocused()).assertDoesNotExist()
        onNodeWithTag("two").performMouseInput { click() }
        onNodeWithTag("watch").performMouseInput { click() }
        assertEquals(listOf("two", "watch"), done)
    }

    @Test
    fun `the click that closes Ambient Mode does nothing in the panel`() = runComposeUiTest {
        val done = mutableListOf<String>()
        var ambient by mutableStateOf(true)
        val host = PanelHost(onInput = { ambient.also { ambient = false } }, hidden = { ambient }, messages = {})
        page(mutableListOf()) {
            CompositionLocalProvider(LocalPanelHost provides host) {
                PanelLayer(onDismiss = {}) { Box(Modifier.testTag("play").size(40.dp).fetchClickable { done += "play" }) }
            }
        }
        onNodeWithTag("play").performTouchInput { click() }
        assertEquals(false, ambient)
        assertEquals(emptyList<String>(), done)
        onNodeWithTag("play").performTouchInput { click() }
        assertEquals(listOf("play"), done)
    }

    @Test
    fun `still watching - Enter goes on and Escape stops`() = runComposeUiTest {
        val done = mutableListOf<String>()
        page(done) { StillWatchingOverlay("S1 E4", onContinue = { done += "on" }, onStop = { done += "stop" }) }
        press(Key.Enter)
        press(Key.Escape)
        assertEquals(listOf("on", "stop"), done)
    }

    @Test
    fun `YouTube's end card starts on Play now, and Escape closes it`() = runComposeUiTest {
        val done = mutableListOf<String>()
        val prompt = YouTubeUpNextPrompt(YouTubeVideo(videoId = "v", title = "Next one", thumbnailUrl = ""), emptyList(), secondsLeft = 8, counting = true, builtIn = true)
        page(done) { UpNextEndCard(prompt, onPlay = { done += it.videoId }, onCancel = { done += "cancel" }, onClose = { done += "close" }) }
        press(Key.Enter)
        press(Key.Tab)
        press(Key.Enter)
        press(Key.Escape)
        assertEquals(listOf("v", "cancel", "close"), done)
    }
}
