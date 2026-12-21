package com.fetch.tv.core.player

import kotlin.test.Test
import kotlin.test.assertEquals

class HlsQualityTest {
    private val master = """
        #EXTM3U
        #EXT-X-INDEPENDENT-SEGMENTS
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401e,mp4a.40.2"
        360/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2"
        1080/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=6000000,CODECS="hvc1.2.4.L123.B0",RESOLUTION=1920x1080
        1080h/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
        720/index.m3u8
        #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,RESOLUTION=3840x2160,URI="iframe.m3u8"
    """.trimIndent()

    @Test
    fun `the variants' heights come highest first and once each - not the I-frame playlists`() {
        assertEquals(listOf(1080, 720, 360), HlsQuality.heights(master))
        assertEquals(listOf(1080, 720, 360), HlsQuality.options(master))
    }

    @Test
    fun `a media playlist or one size offers nothing to choose`() {
        assertEquals(emptyList(), HlsQuality.options("#EXTM3U\n#EXTINF:6.0,\nseg1.ts\n"))
        assertEquals(emptyList(), HlsQuality.options("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1,RESOLUTION=1280x720\na.m3u8\n"))
        assertEquals(emptyList(), HlsQuality.options("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\na.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2\nb.m3u8\n"))
    }

    @Test
    fun `a chosen height holds the player under it - Auto keeps the profile's cap`() {
        assertEquals(720, HlsQuality.maxHeight(720, 1080))
        assertEquals(1080, HlsQuality.maxHeight(HlsQuality.AUTO, 1080))
        assertEquals(0, HlsQuality.maxHeight(HlsQuality.AUTO, 0))
    }

    @Test
    fun `a choice the stream does not offer is Auto`() {
        assertEquals(720, HlsQuality.effectiveChoice(720, listOf(1080, 720)))
        assertEquals(HlsQuality.AUTO, HlsQuality.effectiveChoice(480, listOf(1080, 720)))
        assertEquals("1080p", HlsQuality.heightLabel(1080))
    }
}
