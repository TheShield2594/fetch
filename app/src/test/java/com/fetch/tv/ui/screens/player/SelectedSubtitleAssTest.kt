package com.fetch.tv.ui.screens.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedSubtitleAssTest {

    @Test
    fun `an embedded ASS track counts by codec or mime type`() {
        assertTrue(PlayerSubtitleUtils.isSelectedSubtitleAss(listOf("ass"), null, emptySet()))
        assertTrue(PlayerSubtitleUtils.isSelectedSubtitleAss(listOf(null, MimeTypes.TEXT_SSA), null, emptySet()))
        assertFalse(PlayerSubtitleUtils.isSelectedSubtitleAss(listOf(MimeTypes.APPLICATION_SUBRIP), null, emptySet()))
        assertFalse(PlayerSubtitleUtils.isSelectedSubtitleAss(emptyList(), null, emptySet()))
    }

    @Test
    fun `an addon subtitle counts by extension or by what its content showed`() {
        val noExtension = "https://subs.example/download/123"
        assertTrue(PlayerSubtitleUtils.isSelectedSubtitleAss(emptyList(), "https://subs.example/a.ass?x=1", emptySet()))
        assertFalse(PlayerSubtitleUtils.isSelectedSubtitleAss(emptyList(), noExtension, emptySet()))
        assertTrue(PlayerSubtitleUtils.isSelectedSubtitleAss(emptyList(), noExtension, setOf(noExtension)))
    }

    @Test
    fun `ASS content types are recognised whatever their parameters`() {
        assertTrue(PlayerSubtitleUtils.isAssContentType("text/x-ssa"))
        assertTrue(PlayerSubtitleUtils.isAssContentType("Text/X-ASS; charset=utf-8"))
        assertTrue(PlayerSubtitleUtils.isAssContentType("application/x-ass"))
        assertFalse(PlayerSubtitleUtils.isAssContentType("text/plain"))
        assertFalse(PlayerSubtitleUtils.isAssContentType("application/x-subrip"))
        assertFalse(PlayerSubtitleUtils.isAssContentType(null))
    }

    @Test
    fun `a Content-Type saying ASS counts unless the body is clearly another format`() {
        val url = "https://subs.example/download/123"
        val unclear = "some text with no markers"
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nHello\n"
        assertEquals(MimeTypes.TEXT_SSA, PlayerSubtitleUtils.resolveSubtitleMimeType(unclear, url, contentTypeSaysAss = true))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlayerSubtitleUtils.resolveSubtitleMimeType(unclear, url, contentTypeSaysAss = false))
        assertEquals(MimeTypes.APPLICATION_SUBRIP, PlayerSubtitleUtils.resolveSubtitleMimeType(srt, url, contentTypeSaysAss = true))
        assertEquals(MimeTypes.TEXT_SSA, PlayerSubtitleUtils.resolveSubtitleMimeType("[Script Info]\nTitle: x", url, contentTypeSaysAss = false))
    }
}
