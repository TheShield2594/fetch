package com.fetch.tv.core.streams

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlainSpecLineTest {

    private fun plain(vararg labels: String, cached: Boolean = false, leading: String? = null): String? =
        SpecLine.of(labels.toList(), isCached = cached, cachedLabel = "Cached", leading = leading)
            ?.inPlainWords(PlainSpecWords.English)
            ?.text

    @Test
    fun `4K Dolby Vision is best picture`() {
        assertEquals("Best picture", plain("4K", "Dolby Vision"))
        assertEquals("Best picture", plain("4K", "DV P8"))
        assertEquals("Best picture", plain("4K", "DV"))
    }

    @Test
    fun `1080p SDR is HD picture`() {
        assertEquals("HD picture", plain("1080p", "SDR"))
        assertEquals("HD picture", plain("1080p", "HDR10"))
        assertEquals("HD picture", plain("720p"))
    }

    @Test
    fun `low resolutions are SD picture`() {
        assertEquals("SD picture", plain("480p"))
    }

    @Test
    fun `HDR without a resolution is best picture`() {
        assertEquals("Best picture", plain("Dolby Vision"))
    }

    @Test
    fun `lossless and object audio is cinema sound`() {
        assertEquals("Cinema sound", plain("Atmos"))
        assertEquals("Cinema sound", plain("TrueHD Atmos"))
        assertEquals("Cinema sound", plain("TrueHD"))
        assertEquals("Cinema sound", plain("DTS-HD MA"))
        assertEquals("Cinema sound", plain("DTS:X"))
        assertEquals("Cinema sound", plain("DD+ Atmos"))
    }

    @Test
    fun `dolby digital and DTS are surround sound`() {
        assertEquals("Surround sound", plain("DD+"))
        assertEquals("Surround sound", plain("DTS"))
    }

    @Test
    fun `cached reads starts now`() {
        assertEquals("Starts now", plain(cached = true))
    }

    @Test
    fun `the full line`() {
        assertEquals(
            "38m left · Best picture · Cinema sound · Starts now",
            plain("4K", "DV P8", "TrueHD Atmos", cached = true, leading = "38m left")
        )
    }

    @Test
    fun `codecs sources sizes and plain audio are dropped`() {
        assertEquals("HD picture", plain("1080p", "HEVC", "WEB-DL", "AAC", "4.2 GB", "820 MB"))
    }

    @Test
    fun `nothing stream-like is left alone`() {
        assertEquals("2024 · Movie · ★ 7.8 · 2h 4m", plain("2024", "Movie", "★ 7.8", "2h 4m"))
    }

    @Test
    fun `the cached part stays marked as cached`() {
        val line = SpecLine.of(listOf("4K"), isCached = true, cachedLabel = "Cached")!!.inPlainWords(PlainSpecWords.English)
        assertEquals("Starts now", line.cached)
        assertEquals(line.cached, line.parts.last())
    }

    @Test
    fun `an uncached line has no cached part`() {
        assertNull(SpecLine.of(listOf("4K"), isCached = false, cachedLabel = "Cached")!!.inPlainWords(PlainSpecWords.English).cached)
    }
}
