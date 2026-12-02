package com.fetch.tv.ui.screens.player

import com.fetch.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTracksSheetTest {
    private val english = TrackInfo(index = 0, name = "English", language = "en")
    private val french = TrackInfo(index = 1, name = "French", language = "fr")
    private val subEn = TrackInfo(index = 0, name = "English", language = "en")

    @Test
    fun `audio comes first, then Off, the embedded subtitles and a way to the full panel`() {
        val rows = quickTrackRows(listOf(english, french), 1, listOf(subEn), -1, null)
        assertEquals(
            listOf("header:audio", "audio:0", "audio:1", "header:subtitles", "sub:off", "sub:0", "sub:more"),
            rows.map { it.key }
        )
        assertTrue(rows.single { it.key == "audio:1" }.selected)
        assertTrue(rows.single { it.key == "sub:off" }.selected)
    }

    @Test
    fun `an addon subtitle in use is listed and selected instead of Off`() {
        val addon = Subtitle(id = "1", url = "https://subs/1.srt", lang = "en", addonName = "OpenSubtitles", addonLogo = null)
        val rows = quickTrackRows(emptyList(), -1, listOf(subEn), 0, addon)
        assertFalse(rows.any { it is QuickTrackRow.Header && it.audio })
        assertFalse(rows.single { it.key == "sub:off" }.selected)
        // The embedded track index lingers, but the addon subtitle is what is showing.
        assertFalse(rows.single { it.key == "sub:0" }.selected)
        assertTrue(rows.single { it.key == "addon:https://subs/1.srt" }.selected)
    }

    @Test
    fun `a held OK is a long press from its first repeat, or when the remote flags it`() {
        assertFalse(QuickTracksKeyRules.isLongPress(repeatCount = 0, flaggedLongPress = false))
        assertTrue(QuickTracksKeyRules.isLongPress(repeatCount = 1, flaggedLongPress = false))
        assertTrue(QuickTracksKeyRules.isLongPress(repeatCount = 0, flaggedLongPress = true))
    }
}
