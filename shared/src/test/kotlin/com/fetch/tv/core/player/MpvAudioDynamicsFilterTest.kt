package com.fetch.tv.core.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** mpv's `af` entry for the boost and Night mode (#633; the desktop's fold, #967). */
class MpvAudioDynamicsFilterTest {

    private val remove = arrayOf("af", "remove", "@fetchdynamics")

    @Test
    fun `no boost and no night mode only removes the entry`() {
        assertNull(MpvAudioDynamicsFilter.graph(0, nightMode = false))
        val commands = MpvAudioDynamicsFilter.commands(0, nightMode = false)
        assertEquals(1, commands.size)
        assertArrayEquals(remove, commands[0])
    }

    @Test
    fun `the boost alone is a limiter carrying the gain`() {
        val graph = MpvAudioDynamicsFilter.graph(10, nightMode = false)!!
        assertTrue(graph, graph.startsWith("alimiter=level_in=3.1623:"))
        assertTrue(graph, ":limit=0.9441:" in graph)
        assertTrue(graph, ":level=0:latency=1" in graph)
        assertFalse(graph, "acompressor" in graph)
    }

    @Test
    fun `night mode puts the compressor ahead of the limiter`() {
        val graph = MpvAudioDynamicsFilter.graph(0, nightMode = true)!!
        val compressor = graph.substringBefore(",")
        val limiter = graph.substringAfter(",")
        assertTrue(compressor, compressor.startsWith("acompressor=threshold=0.0398:ratio=4:attack=10:release=250:"))
        assertTrue(compressor, ":detection=rms:link=maximum" in compressor)
        assertTrue(compressor, ":makeup=1.9953:" in compressor)
        assertTrue(limiter, limiter.startsWith("alimiter=level_in=1:"))
    }

    @Test
    fun `the entry is labelled, so other filters in the chain are left alone`() {
        val commands = MpvAudioDynamicsFilter.commands(6, nightMode = true)
        assertEquals(2, commands.size)
        assertArrayEquals(remove, commands[0])
        val add = commands[1]
        assertEquals("af", add[0])
        assertEquals("add", add[1])
        assertTrue(add[2], add[2].startsWith("@fetchdynamics:lavfi=[acompressor="))
        assertTrue(add[2], add[2].endsWith("]"))
        // A lavfi graph inside [] may hold commas, but no brackets of its own.
        val inner = add[2].substringAfter("lavfi=[").dropLast(1)
        assertFalse(inner, '[' in inner || ']' in inner)
    }

    @Test
    fun `numbers use a decimal point whatever the device locale`() {
        val default = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val graph = MpvAudioDynamicsFilter.graph(3, nightMode = true)!!
            assertTrue(graph, "level_in=1.4125" in graph)
            assertFalse(graph, Regex("\\d,\\d").containsMatchIn(graph))
        } finally {
            Locale.setDefault(default)
        }
    }

    @Test
    fun `out-of-range boosts are clamped`() {
        assertEquals(
            MpvAudioDynamicsFilter.graph(MpvAudioDynamicsFilter.MAX_DB, nightMode = false),
            MpvAudioDynamicsFilter.graph(40, nightMode = false)
        )
        assertNull(MpvAudioDynamicsFilter.graph(-5, nightMode = false))
    }

    @Test
    fun `a louder cap lets the desktop boost go further than the TV's`() {
        // The TV's call shape, without the cap, still clamps to the TV's 10 dB.
        assertEquals(
            MpvAudioDynamicsFilter.graph(10, nightMode = false)!!,
            MpvAudioDynamicsFilter.graph(20, nightMode = false)!!
        )
        val desktop = MpvAudioDynamicsFilter.graph(20, nightMode = false, maxDb = 20)!!
        assertEquals(desktop, "alimiter=level_in=10:limit=0.9441:attack=5:release=80:level=0:latency=1")
        assertEquals(
            2, MpvAudioDynamicsFilter.commands(20, nightMode = false, maxDb = 20).size
        )
    }

    @Test
    fun `player volume above 100 rides inside the limiter`() {
        // A volume past 100 counts as boost even with everything else off, so 200% cannot clip.
        assertNull(MpvAudioDynamicsFilter.graph(0, nightMode = false, volumePercent = 100.0))
        val graph = MpvAudioDynamicsFilter.graph(0, nightMode = false, volumePercent = 150.0)!!
        assertTrue(graph, graph.startsWith("alimiter=level_in=1.5:"))
        val louder = MpvAudioDynamicsFilter.graph(0, nightMode = false, volumePercent = 200.0)!!
        assertTrue(louder, louder.startsWith("alimiter=level_in=2:"))
        // Up to 100 the volume is mpv's own property and the filter ignores it.
        assertEquals(
            MpvAudioDynamicsFilter.graph(0, nightMode = false, volumePercent = 80.0),
            MpvAudioDynamicsFilter.graph(0, nightMode = false, volumePercent = 100.0)
        )
    }

    @Test
    fun `the fold multiplies the boost`() {
        val graph = MpvAudioDynamicsFilter.graph(6, nightMode = false, maxDb = 20, volumePercent = 200.0)!!
        assertTrue(graph, graph.startsWith("alimiter=level_in=3.9905:"))
        val night = MpvAudioDynamicsFilter.graph(6, nightMode = true, maxDb = 20, volumePercent = 150.0)!!
        assertTrue(night, night.substringBefore(",").startsWith("acompressor=threshold=0.0398:"))
        assertTrue(night, ":limit=0.9441:" in night)
    }

    @Test
    fun `mpv volume stays at unity while the filter carries the boost`() {
        assertEquals(100.0, MpvAudioDynamicsFilter.VOLUME_PERCENT, 0.0)
        assertEquals(100.0, MpvAudioDynamicsFilter.fallbackVolumePercent(0), 1e-9)
        assertEquals(316.23, MpvAudioDynamicsFilter.fallbackVolumePercent(10), 0.01)
    }
}
