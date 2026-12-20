package com.fetch.tv.core.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncedPlayerDisplayTest {

    private fun settings(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun `nothing synced reads as the Android TV's defaults`() {
        val read = SyncedPlayerDisplay.from(JsonObject(emptyMap()))
        assertEquals(PlayerDisplaySettings(), read)
        assertTrue(read.seekThumbnails)
        assertTrue(read.clock)
        assertFalse(read.showTimeRemaining)
        assertTrue(read.pauseOverlay)
        assertEquals(5, read.pauseOverlayDelaySeconds)
        assertFalse(read.parentalGuide)
        assertTrue(read.loadingOverlay)
        assertTrue(read.loadingStatus)
        assertFalse(read.skipSilence)
        assertEquals(0, read.maxVideoHeight)
        assertEquals(100, read.subtitles.size)
        assertEquals(5, read.subtitles.verticalOffset)
        assertTrue(read.subtitles.outline)
    }

    @Test
    fun `the Android TV's stored values are read with its limits`() {
        val read = SyncedPlayerDisplay.from(
            settings(
                """{"features":{"player_settings":{
                  "seek_thumbnails_enabled":{"type":"boolean","value":false},
                  "osd_clock_enabled":{"type":"boolean","value":false},
                  "show_time_remaining":{"type":"boolean","value":true},
                  "pause_overlay_enabled":{"type":"boolean","value":false},
                  "pause_overlay_delay_seconds":{"type":"int","value":9},
                  "parental_guide_enabled":{"type":"boolean","value":true},
                  "loading_overlay_enabled":{"type":"boolean","value":false},
                  "show_player_loading_status":{"type":"boolean","value":false},
                  "skip_silence":{"type":"boolean","value":true},
                  "adaptive_video_max_height":{"type":"int","value":1080},
                  "subtitle_size":{"type":"int","value":400},
                  "subtitle_bold":{"type":"boolean","value":true},
                  "subtitle_outline_enabled":{"type":"boolean","value":false},
                  "subtitle_vertical_offset":{"type":"int","value":-90},
                  "subtitle_strip_sdh":{"type":"boolean","value":true},
                  "subtitle_text_color":{"type":"int","value":4294967040},
                  "subtitle_background_color":{"type":"int","value":-16777216},
                  "subtitle_hdr_style_enabled":{"type":"boolean","value":true},
                  "subtitle_hdr_brightness":{"type":"int","value":140}
                }}}"""
            )
        )
        assertFalse(read.seekThumbnails)
        assertFalse(read.clock)
        assertTrue(read.showTimeRemaining)
        assertFalse(read.pauseOverlay)
        // The nearest of the Android TV's choices.
        assertEquals(8, read.pauseOverlayDelaySeconds)
        assertTrue(read.parentalGuide)
        assertFalse(read.loadingOverlay)
        assertFalse(read.loadingStatus)
        assertTrue(read.skipSilence)
        assertEquals(1080, read.maxVideoHeight)
        assertEquals(200, read.subtitles.size)
        assertTrue(read.subtitles.bold)
        assertFalse(read.subtitles.outline)
        assertEquals(-20, read.subtitles.verticalOffset)
        assertTrue(read.subtitles.stripSdh)
        // Written unsigned or signed, it's the same ARGB colour.
        assertEquals(0xFFFFFF00.toInt(), read.subtitles.textColor)
        assertEquals(SyncedSubtitleStyle.BLACK, read.subtitles.backgroundColor)
        assertTrue(read.subtitles.hdrStyle)
        assertEquals(100, read.subtitles.hdrBrightness)
    }

    @Test
    fun `mpv gets the Android TV's mapping of the style`() {
        val properties = SyncedSubtitleStyle().mpvProperties().toMap()
        assertEquals("1", properties["sub-scale"])
        assertEquals("no", properties["sub-bold"])
        assertEquals("1", properties["sub-outline-size"])
        // Offset 5 of -20..50: 103.4 - 25/70 * 31.
        assertEquals("92.33", properties["sub-pos"])
        assertEquals("21", properties["sub-margin-y"])
        assertEquals("outline-and-shadow", properties["sub-border-style"])
        assertEquals("0", properties["sub-shadow-offset"])
        assertEquals("#FFFFFFFF", properties["sub-color"])
        assertEquals("#00000000", properties["sub-back-color"])
        assertEquals("#FF000000", properties["sub-outline-color"])
        assertEquals("no", properties["sub-filter-sdh"])

        val boxed = SyncedSubtitleStyle(size = 150, bold = true, backgroundColor = 0xB3000000.toInt(), stripSdh = true, verticalOffset = 50)
            .mpvProperties(assSelected = true).toMap()
        assertEquals("1.5", boxed["sub-scale"])
        assertEquals("yes", boxed["sub-bold"])
        assertEquals("2", boxed["sub-outline-size"])
        assertEquals("72.4", boxed["sub-pos"])
        assertEquals("60", boxed["sub-margin-y"])
        assertEquals("background-box", boxed["sub-border-style"])
        assertEquals("5", boxed["sub-shadow-offset"])
        assertEquals("#B3000000", boxed["sub-back-color"])
        assertEquals("yes", boxed["sub-filter-sdh-harder"])

        assertEquals("0", SyncedSubtitleStyle(outline = false).mpvProperties().toMap()["sub-outline-size"])
    }

    @Test
    fun `HDR video takes the HDR colour dimmed by the brightness only with the HDR style on`() {
        val style = SyncedSubtitleStyle(textColor = 0xFFFFE14D.toInt(), hdrTextColor = SyncedSubtitleStyle.WHITE, hdrBrightness = 0)
        assertEquals(style, style.forVideo(isHdr = true))
        val hdr = style.copy(hdrStyle = true)
        assertEquals(hdr, hdr.forVideo(isHdr = false))
        // 0 is 30 % of full brightness; alpha is kept.
        val dimmed = hdr.forVideo(isHdr = true)
        assertEquals(0xFF4C4C4C.toInt(), dimmed.textColor)
        assertEquals(0xFF000000.toInt(), dimmed.outlineColor)
    }

    @Test
    fun `saving the style writes the Android TV's keys and keeps the rest`() {
        val before = settings(
            """{"features":{"player_settings":{
              "skip_silence":{"type":"boolean","value":true},
              "subtitle_hdr_brightness":{"type":"int","value":70}
            },"layout_settings":{"hero_section_enabled":{"type":"boolean","value":false}}}}"""
        )
        val style = SyncedSubtitleStyle(size = 120, bold = true, outline = false, verticalOffset = 15, backgroundColor = 0xB3000000.toInt())
        val after = SyncedPlayerDisplay.withSubtitleStyle(before, style)
        val read = SyncedPlayerDisplay.from(after)
        assertEquals(120, read.subtitles.size)
        assertTrue(read.subtitles.bold)
        assertFalse(read.subtitles.outline)
        assertEquals(15, read.subtitles.verticalOffset)
        assertEquals(0xB3000000.toInt(), read.subtitles.backgroundColor)
        assertTrue(read.skipSilence)
        assertEquals(70, read.subtitles.hdrBrightness)
        val player = (after["features"] as JsonObject)["player_settings"] as JsonObject
        assertEquals("""{"type":"boolean","value":false}""", player["subtitle_use_system_caption_style"].toString())
        assertEquals("""{"type":"int","value":120}""", player["subtitle_size"].toString())
        assertEquals(
            """{"hero_section_enabled":{"type":"boolean","value":false}}""",
            (after["features"] as JsonObject)["layout_settings"].toString(),
        )
    }

    @Test
    fun `skip silence reads astats' level and hurries only through lasting quiet`() {
        assertEquals(-62.5, SkipSilence.rmsLevel("""{"lavfi.astats.Overall.RMS_level":"-62.5"}"""))
        assertEquals(-12.0, SkipSilence.rmsLevel("lavfi.astats.Overall.RMS_level=-12.0,other=1"))
        assertEquals(Double.NEGATIVE_INFINITY, SkipSilence.rmsLevel("""{"lavfi.astats.Overall.RMS_level":"-inf"}"""))
        assertNull(SkipSilence.rmsLevel("{}"))
        assertNull(SkipSilence.rmsLevel(null))

        val skipper = SilenceSkipper()
        assertNull(skipper.sample(-70.0, 0.0))
        assertNull(skipper.sample(-70.0, 0.5))
        assertEquals(3.0, skipper.sample(-70.0, 0.7))
        assertNull(skipper.sample(-70.0, 0.9))
        assertEquals(1.0, skipper.sample(-20.0, 1.0))
        assertNull(skipper.sample(null, 1.2))
        assertNull(skipper.reset())
    }
}
