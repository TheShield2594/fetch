package com.fetch.tv.ui.screens.player

import com.fetch.tv.ui.screens.player.VideoQualityPolicy.Rendition
import org.junit.Assert.assertEquals
import org.junit.Test

class VideoQualityPolicyTest {

    @Test
    fun `an adaptive stream offers its decodable heights, highest first`() {
        val renditions = listOf(
            Rendition(720, true), Rendition(1080, true), Rendition(720, true),
            Rendition(2160, false), Rendition(480, true), Rendition(0, true)
        )
        assertEquals(listOf(1080, 720, 480), VideoQualityPolicy.options(renditions, isAdaptive = true))
    }

    @Test
    fun `nothing to offer for a progressive file or a single size`() {
        assertEquals(emptyList<Int>(), VideoQualityPolicy.options(listOf(Rendition(1080, true), Rendition(720, true)), isAdaptive = false))
        assertEquals(emptyList<Int>(), VideoQualityPolicy.options(listOf(Rendition(1080, true), Rendition(1080, true)), isAdaptive = true))
    }

    @Test
    fun `a pick holds the player to that height, Auto adapts under the data-saver limit`() {
        assertEquals(720 to 720, VideoQualityPolicy.heightBounds(720, capHeight = 1080))
        assertEquals(0 to 1080, VideoQualityPolicy.heightBounds(VideoQualityPolicy.AUTO, capHeight = 1080))
        assertEquals(0 to Int.MAX_VALUE, VideoQualityPolicy.heightBounds(VideoQualityPolicy.AUTO, capHeight = 0))
    }

    @Test
    fun `a pick the stream no longer offers falls back to Auto`() {
        assertEquals(720, VideoQualityPolicy.effectiveChoice(720, listOf(1080, 720)))
        assertEquals(VideoQualityPolicy.AUTO, VideoQualityPolicy.effectiveChoice(480, listOf(1080, 720)))
    }
}
