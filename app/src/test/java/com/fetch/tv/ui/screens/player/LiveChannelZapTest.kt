package com.fetch.tv.ui.screens.player

import android.view.KeyEvent
import com.fetch.tv.core.livetv.LiveTvChannel
import com.fetch.tv.core.livetv.LiveTvLineup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Zapping keys in the player (#751). */
class LiveChannelZapTest {
    private val one = LiveTvChannel("s", "a", "tv", "One")
    private val two = LiveTvChannel("s", "b", "tv", "Two")
    private val lineup = LiveTvLineup(listOf(one, two), currentKey = one.key, previousKey = two.key)

    private fun press(keyCode: Int, state: LiveChannelZapState, zapped: MutableList<LiveTvChannel>, repeat: Int = 0, dpad: Boolean = false) =
        handleLiveZapKey(keyCode, repeat, lineup, state, dpadSteps = dpad, onZap = zapped::add)

    @Test
    fun `channel keys zap once per press`() {
        val zapped = mutableListOf<LiveTvChannel>()
        val state = LiveChannelZapState()
        assertTrue(press(KeyEvent.KEYCODE_CHANNEL_UP, state, zapped))
        assertTrue(press(KeyEvent.KEYCODE_CHANNEL_DOWN, state, zapped, repeat = 3))
        assertTrue(press(KeyEvent.KEYCODE_LAST_CHANNEL, state, zapped))
        assertEquals(listOf(two, two), zapped)
    }

    @Test
    fun `the Guide key opens the channel list, once per press`() {
        var opened = 0
        val state = LiveChannelZapState()
        listOf(0, 1).forEach { repeat ->
            assertTrue(handleLiveZapKey(KeyEvent.KEYCODE_GUIDE, repeat, lineup, state, onOpenGuide = { opened++ }, onZap = {}))
        }
        assertEquals(1, opened)
        // OK opens it too, while the banner is about a channel and no number is being typed.
        assertFalse(state.showsChannel)
        state.show(one)
        assertTrue(state.showsChannel)
        state.digits = "1"
        assertFalse(state.showsChannel)
    }

    @Test
    fun `digits build a number, other keys pass through`() {
        val zapped = mutableListOf<LiveTvChannel>()
        val state = LiveChannelZapState()
        assertTrue(press(KeyEvent.KEYCODE_1, state, zapped))
        assertTrue(press(KeyEvent.KEYCODE_NUMPAD_2, state, zapped))
        assertEquals("12", state.digits)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_UP, state, zapped))
        assertTrue(zapped.isEmpty())
    }

    @Test
    fun `OK tunes a number being typed at once, and is left alone otherwise`() {
        val zapped = mutableListOf<LiveTvChannel>()
        val state = LiveChannelZapState()
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER, state, zapped))
        assertFalse(state.commitNow)
        assertTrue(press(KeyEvent.KEYCODE_2, state, zapped))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, state, zapped))
        assertTrue(state.commitNow)
    }

    @Test
    fun `D-pad Up and Down step the lineup once per press when nothing is over the picture`() {
        val zapped = mutableListOf<LiveTvChannel>()
        val state = LiveChannelZapState()
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP, state, zapped, dpad = true))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN, state, zapped, dpad = true))
        // Holding the key is one step, and mustn't fall through to open the controls.
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN, state, zapped, repeat = 4, dpad = true))
        assertEquals(listOf(two, two), zapped)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_LEFT, state, zapped, dpad = true))
    }

    @Test
    fun `D-pad Up and Down are left to the controls when they are showing`() {
        val zapped = mutableListOf<LiveTvChannel>()
        val state = LiveChannelZapState()
        assertFalse(press(KeyEvent.KEYCODE_DPAD_UP, state, zapped))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_DOWN, state, zapped))
        assertTrue(zapped.isEmpty())
    }
}
