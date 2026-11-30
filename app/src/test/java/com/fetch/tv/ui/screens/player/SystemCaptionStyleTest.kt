package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.local.SubtitleStyleSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemCaptionStyleTest {

    private val appStyle = SubtitleStyleSettings(
        size = 140,
        verticalOffset = 12,
        bold = true,
        textColor = 0xFFFFFF00.toInt(),
        backgroundColor = 0x00000000,
        outlineEnabled = true,
        outlineColor = 0xFF000000.toInt()
    )

    @Test
    fun systemValuesReplaceSizeColoursEdgeAndWeight() {
        val mapped = SystemCaptionStyle.apply(
            appStyle,
            SystemCaptionValues(
                fontScale = 1.5f,
                foregroundColor = 0xFF00FF00.toInt(),
                backgroundColor = 0xCC000000.toInt(),
                edgeType = 0,
                edgeColor = null,
                bold = false
            )
        )
        assertEquals(150, mapped.size)
        assertEquals(0xFF00FF00.toInt(), mapped.textColor)
        assertEquals(0xCC000000.toInt(), mapped.backgroundColor)
        assertFalse(mapped.outlineEnabled)
        assertFalse(mapped.bold)
        // Position is the app's.
        assertEquals(12, mapped.verticalOffset)
    }

    @Test
    fun unspecifiedSystemValuesFallBackToPlainCaptions() {
        val mapped = SystemCaptionStyle.apply(
            appStyle,
            SystemCaptionValues(
                fontScale = 0.1f,
                foregroundColor = null,
                backgroundColor = null,
                edgeType = null,
                edgeColor = null,
                bold = false
            )
        )
        assertEquals(50, mapped.size)
        assertEquals(android.graphics.Color.WHITE, mapped.textColor)
        assertEquals(android.graphics.Color.TRANSPARENT, mapped.backgroundColor)
        assertTrue(mapped.outlineEnabled)
        assertEquals(appStyle.outlineColor, mapped.outlineColor)
    }

    @Test
    fun anyDrawnEdgeBecomesAnOutlineInItsColour() {
        val mapped = SystemCaptionStyle.apply(
            appStyle.copy(outlineEnabled = false),
            SystemCaptionValues(
                fontScale = 1f,
                foregroundColor = null,
                backgroundColor = null,
                edgeType = 2, // drop shadow
                edgeColor = 0xFF333333.toInt(),
                bold = true
            )
        )
        assertTrue(mapped.outlineEnabled)
        assertEquals(0xFF333333.toInt(), mapped.outlineColor)
        assertTrue(mapped.bold)
    }

    @Test
    fun theHdrOverrideWinsOverTheSystemStyle() {
        val hdrStyle = appStyle.copy(hdrStyleEnabled = true).forVideo(isHdrVideo = true)
        assertTrue(hdrStyle.hdrOverrideApplied)
        assertFalse(appStyle.forVideo(isHdrVideo = false).hdrOverrideApplied)
        // Returned untouched, before the system settings are read.
        assertEquals(hdrStyle, SystemCaptionStyle.resolveForMpv(android.content.ContextWrapper(null), hdrStyle))
    }
}
