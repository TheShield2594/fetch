package com.fetch.desktop.ui

import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in player's keys (#763). */
class PlayerKeysTest {
    private fun action(key: Key, shift: Boolean = false) = PlayerKeys.map(key, shift = shift)?.action

    @Test
    fun `bare keys map to their actions`() {
        assertEquals(PlayerKeyAction.TOGGLE_PAUSE, action(Key.Spacebar))
        assertEquals(PlayerKeyAction.MUTE, action(Key.M))
        assertEquals(PlayerKeyAction.FULLSCREEN, action(Key.F))
        assertEquals(PlayerKeyAction.NEXT_EPISODE, action(Key.N))
        assertEquals(PlayerKeyAction.FRAME_BACK, action(Key.Comma))
        assertEquals(PlayerKeyAction.FRAME_FORWARD, action(Key.Period))
        assertEquals(PlayerKeyAction.SEEK_START, action(Key.MoveHome))
        assertEquals(PlayerKeyAction.SEEK_END, action(Key.MoveEnd))
        assertEquals(PlayerKeyAction.CYCLE_SUBTITLE, action(Key.C))
        assertEquals(PlayerKeyAction.TOGGLE_SUBTITLES, action(Key.V))
        assertEquals(PlayerKeyAction.CYCLE_AUDIO, action(Key.A))
        assertEquals(PlayerKeyAction.HOLD_FAST, action(Key.S))
        assertNull(action(Key.Q))
    }

    @Test
    fun `digits jump to tenths of the length`() {
        assertEquals(PlayerKeyPress(PlayerKeyAction.SEEK_PERCENT, 0), PlayerKeys.map(Key.Zero))
        assertEquals(PlayerKeyPress(PlayerKeyAction.SEEK_PERCENT, 7), PlayerKeys.map(Key.Seven))
        assertEquals(PlayerKeyPress(PlayerKeyAction.SEEK_PERCENT, 3), PlayerKeys.map(Key.NumPad3))
        assertEquals(1800.0, PlayerKeys.percentTarget(3, 6000.0), 0.0)
        assertEquals(0.0, PlayerKeys.percentTarget(5, 0.0), 0.0)
        assertEquals(597.0, PlayerKeys.endTarget(600.0), 0.0)
        assertEquals(0.0, PlayerKeys.endTarget(1.0), 0.0)
    }

    @Test
    fun `Ctrl, Alt and Meta leave every key alone`() {
        listOf(Key.M, Key.F, Key.N, Key.Spacebar, Key.DirectionLeft, Key.One).forEach { key ->
            assertNull(PlayerKeys.map(key, ctrl = true))
            assertNull(PlayerKeys.map(key, alt = true))
            assertNull(PlayerKeys.map(key, meta = true))
        }
    }

    @Test
    fun `Shift makes arrows fine and slash the help, and nothing else`() {
        assertEquals(PlayerKeyAction.FINE_BACK, action(Key.DirectionLeft, shift = true))
        assertEquals(PlayerKeyAction.FINE_FORWARD, action(Key.DirectionRight, shift = true))
        assertEquals(PlayerKeyAction.HELP, action(Key.Slash, shift = true))
        assertNull(action(Key.M, shift = true))
        assertNull(action(Key.N, shift = true))
        assertNull(action(Key.Slash))
    }

    @Test
    fun `held keys repeat only seeks, volume and frame steps`() {
        val next = PlayerKeys.map(Key.N)!!
        val seek = PlayerKeys.map(Key.DirectionRight)!!
        val volume = PlayerKeys.map(Key.DirectionUp)!!
        val frame = PlayerKeys.map(Key.Period)!!
        val fullscreen = PlayerKeys.map(Key.F)!!
        assertTrue(PlayerKeys.accepts(next, isRepeat = false))
        assertFalse(PlayerKeys.accepts(next, isRepeat = true))
        assertFalse(PlayerKeys.accepts(fullscreen, isRepeat = true))
        assertTrue(PlayerKeys.accepts(seek, isRepeat = true))
        assertTrue(PlayerKeys.accepts(volume, isRepeat = true))
        assertTrue(PlayerKeys.accepts(frame, isRepeat = true))
    }

    @Test
    fun `held keys tell auto-repeat from a new press`() {
        val held = HeldKeys()
        assertFalse(held.press(Key.N))
        assertTrue(held.press(Key.N))
        held.release(Key.N)
        assertFalse(held.press(Key.N))
        held.clear()
        assertFalse(held.press(Key.N))
    }

    @Test
    fun `C cycles through the subtitles then off, A through the audio tracks`() {
        val subs = listOf("a", "b")
        assertEquals("a", nextInCycle(subs, null, withOff = true))
        assertEquals("b", nextInCycle(subs, "a", withOff = true))
        assertNull(nextInCycle(subs, "b", withOff = true))
        assertEquals("a", nextInCycle(subs, "b", withOff = false))
        assertNull(nextInCycle(emptyList<String>(), null, withOff = true))
    }

    @Test
    fun `the help lists a line for each group of keys`() {
        assertTrue(PlayerKeys.Help.size >= 15)
        assertTrue(PlayerKeys.Help.any { it.first.contains("?") })
    }

    @Test
    fun `seek notes read as seconds, or a clock past a minute`() {
        assertEquals("10 s", formatSeconds(10.0))
        assertEquals("1 s", formatSeconds(1.0))
        assertEquals("1:30", formatSeconds(90.0))
    }

    @Test
    fun `screenshots go to Pictures under a name from the title and time`() {
        assertEquals("/home/u/Pictures/Fetch", PlayerScreenshots.folder(emptyMap(), "/home/u").path)
        assertEquals("/home/u/Bilder/Fetch", PlayerScreenshots.folder(mapOf("XDG_PICTURES_DIR" to "\$HOME/Bilder"), "/home/u").path)
        assertEquals("Breaking Bad S1E2 1.02.03.png", PlayerScreenshots.fileName("Breaking Bad: S1E2", 3723.0))
        assertEquals("Fetch 0.05.png", PlayerScreenshots.fileName("///", 5.0))
    }

    @Test
    fun `only subtitle files dropped on the player are taken`() {
        assertEquals(
            listOf("/tmp/a b.srt", "/tmp/c.ASS"),
            PlayerDrops.subtitlePaths(listOf("file:/tmp/a%20b.srt", "file:/tmp/movie.mkv", "/tmp/c.ASS", "notes.txt"))
        )
    }

    @Test
    fun `audio outputs list the system default first`() {
        val raw = """[{"name":"pulse/hdmi","description":"HDMI"},{"name":"auto","description":"Autoselect device"},{"name":"pulse/usb"}]"""
        val devices = com.fetch.desktop.player.AudioDevices.parse(raw)
        assertEquals(listOf("auto", "pulse/hdmi", "pulse/usb"), devices.map { it.name })
        assertEquals("pulse/usb", devices.last().description)
        assertTrue(com.fetch.desktop.player.AudioDevices.parse("not json").isEmpty())
    }
}
