package com.fetch.tv.ui.screens.player

import androidx.media3.common.text.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PlayerSubtitleRtlFixTest {
    private fun fix(text: String): String =
        PlayerSubtitleRtlFix.fixCueText(Cue.Builder().setText(text).build(), isBuiltInSubtitle = false)
            .text.toString()

    @Test
    fun `latin-only cue is left untouched`() {
        val cue = Cue.Builder().setText("Hello.").build()
        assertSame(cue, PlayerSubtitleRtlFix.fixCueText(cue, isBuiltInSubtitle = false))
    }

    @Test
    fun `hebrew cue fixes only the hebrew line`() {
        assertEquals(".שלום\nOK.", fix("שלום.\nOK."))
    }

    @Test
    fun `arabic cue wraps only the arabic line`() {
        assertEquals("‫مرحبا.‬\nOK.", fix("مرحبا.\nOK."))
    }

    @Test
    fun `arabic wrapping stays idempotent`() {
        val once = fix("مرحبا.\nOK.")
        assertEquals(once, fix(once))
    }
}
