package com.fetch.tv.ui.screens.player

import androidx.compose.ui.graphics.ImageBitmap
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekThumbnailPolicyTest {

    @Test
    fun `targets share a frame per ten seconds, from the start of each stretch`() {
        assertEquals(0L, SeekThumbnailPolicy.bucketOf(0L))
        assertEquals(0L, SeekThumbnailPolicy.bucketOf(9_999L))
        assertEquals(10_000L, SeekThumbnailPolicy.bucketOf(10_000L))
        assertEquals(3_720_000L, SeekThumbnailPolicy.bucketOf(3_725_400L))
        assertEquals(0L, SeekThumbnailPolicy.bucketOf(-500L))
    }

    @Test
    fun `progressive addon and debrid links get thumbnails`() {
        assertTrue(SeekThumbnailPolicy.canThumbnail("https://download.real-debrid.com/d/ABC/Movie.2024.2160p.mkv", isLive = false, meteredNetwork = false))
        assertTrue(SeekThumbnailPolicy.canThumbnail("http://192.168.1.4:8080/stream?id=1", isLive = false, meteredNetwork = false))
        assertTrue(SeekThumbnailPolicy.canThumbnail("file:///sdcard/Movies/a.mp4", isLive = false, meteredNetwork = true))
    }

    @Test
    fun `live, adaptive and metered streams get none`() {
        assertFalse(SeekThumbnailPolicy.canThumbnail("https://example.com/movie.mkv", isLive = true, meteredNetwork = false))
        assertFalse(SeekThumbnailPolicy.canThumbnail("https://example.com/master.m3u8", isLive = false, meteredNetwork = false))
        assertFalse(SeekThumbnailPolicy.canThumbnail("https://example.com/manifest.MPD", isLive = false, meteredNetwork = false))
        assertFalse(SeekThumbnailPolicy.canThumbnail("https://example.com/video.ism/Manifest", isLive = false, meteredNetwork = false))
        assertFalse(SeekThumbnailPolicy.canThumbnail("https://example.com/movie.mkv", isLive = false, meteredNetwork = true))
        assertFalse(SeekThumbnailPolicy.canThumbnail("magnet:?xt=urn:btih:abc", isLive = false, meteredNetwork = false))
        assertFalse(SeekThumbnailPolicy.canThumbnail("not a url", isLive = false, meteredNetwork = false))
    }

    @Test
    fun `a frame far from the target is not shown`() {
        val frame = SeekThumbnailFrame(positionMs = 600_000L, image = mockk<ImageBitmap>())

        assertEquals(frame, SeekThumbnailPolicy.frameFor(frame, 615_000L))
        assertEquals(frame, SeekThumbnailPolicy.frameFor(frame, 570_000L))
        assertNull(SeekThumbnailPolicy.frameFor(frame, 700_000L))
        assertNull(SeekThumbnailPolicy.frameFor(null, 600_000L))
    }
}
