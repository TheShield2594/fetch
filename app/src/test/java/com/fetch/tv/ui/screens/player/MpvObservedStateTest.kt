package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** TheShield2594/fetch#910: mpv's event-driven state, observed instead of read every tick. */
class MpvObservedStateTest {

    private val neverRead: () -> Nothing = { throw AssertionError("read mpv directly although a value was pushed") }

    private fun MpvObservedState.buffering(): Boolean = isMpvBuffering(
        pausedForCache = flag(MPV_PAUSED_FOR_CACHE_PROPERTY, neverRead) == true,
        coreIdle = flag(MPV_CORE_IDLE_PROPERTY, neverRead) == true,
        paused = flag(MPV_PAUSE_PROPERTY, neverRead) != false,
        eofReached = flag(MPV_EOF_REACHED_PROPERTY, neverRead) == true
    )

    private fun playing(): MpvObservedState = MpvObservedState().apply {
        onFlag(MPV_PAUSE_PROPERTY, false)
        onFlag(MPV_PAUSED_FOR_CACHE_PROPERTY, false)
        onFlag(MPV_CORE_IDLE_PROPERTY, false)
        onFlag(MPV_EOF_REACHED_PROPERTY, false)
    }

    @Test
    fun `reads mpv directly until a value has been pushed`() {
        val state = MpvObservedState()
        var reads = 0
        assertEquals(true, state.flag(MPV_PAUSE_PROPERTY) { reads++; true })
        assertEquals(1, reads)

        state.onFlag(MPV_PAUSE_PROPERTY, false)
        assertEquals(false, state.flag(MPV_PAUSE_PROPERTY, neverRead))
    }

    @Test
    fun `a property reported unavailable reads as null without asking mpv`() {
        val state = MpvObservedState()
        state.onDouble(MPV_DURATION_PROPERTY, 2_700.5)
        assertEquals(2_700.5, state.double(MPV_DURATION_PROPERTY, neverRead)!!, 0.0)

        state.onUnavailable(MPV_DURATION_PROPERTY)
        assertNull(state.double(MPV_DURATION_PROPERTY, neverRead))
    }

    @Test
    fun `clearing goes back to reading mpv`() {
        val state = playing()
        state.clear()
        assertEquals(true, state.flag(MPV_PAUSE_PROPERTY) { true })
    }

    @Test
    fun `pause events move playing and buffering`() {
        val state = playing()
        assertFalse(state.buffering())

        // A plain pause: the core goes idle, which is not buffering (#732).
        state.onFlag(MPV_PAUSE_PROPERTY, true)
        state.onFlag(MPV_CORE_IDLE_PROPERTY, true)
        assertFalse(state.buffering())
        assertEquals(true, state.flag(MPV_PAUSE_PROPERTY, neverRead))

        state.onFlag(MPV_PAUSE_PROPERTY, false)
        state.onFlag(MPV_CORE_IDLE_PROPERTY, false)
        assertFalse(state.buffering())
    }

    @Test
    fun `waiting on the cache is buffering, paused or not`() {
        val state = playing()
        state.onFlag(MPV_PAUSED_FOR_CACHE_PROPERTY, true)
        state.onFlag(MPV_CORE_IDLE_PROPERTY, true)
        assertTrue(state.buffering())

        state.onFlag(MPV_PAUSE_PROPERTY, true)
        assertTrue(state.buffering())

        state.onFlag(MPV_PAUSED_FOR_CACHE_PROPERTY, false)
        assertFalse(state.buffering())
    }

    @Test
    fun `end of file while paused is seen and is not buffering`() {
        val state = playing()
        state.onFlag(MPV_PAUSE_PROPERTY, true)
        state.onFlag(MPV_CORE_IDLE_PROPERTY, true)
        state.onFlag(MPV_EOF_REACHED_PROPERTY, true)

        assertEquals(true, state.flag(MPV_EOF_REACHED_PROPERTY, neverRead))
        assertFalse(state.buffering())
    }

    @Test
    fun `seekability is pushed as it changes`() {
        val state = MpvObservedState()
        state.onFlag(MPV_SEEKABLE_PROPERTY, false)
        assertEquals(false, state.flag(MPV_SEEKABLE_PROPERTY, neverRead))
        state.onFlag(MPV_SEEKABLE_PROPERTY, true)
        assertEquals(true, state.flag(MPV_SEEKABLE_PROPERTY, neverRead))
    }

    @Test
    fun `properties it does not observe are left alone`() {
        val state = MpvObservedState()
        state.onUnavailable(MPV_TRACK_LIST_PROPERTY)
        assertEquals(true, state.flag(MPV_TRACK_LIST_PROPERTY) { true })
    }
}
