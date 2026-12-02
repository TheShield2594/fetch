package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleStyleLockTest {
    private fun locked(
        optionCodec: String? = null,
        liveCodec: String? = null,
        libass: Boolean = true,
        mpv: Boolean = false
    ) = SubtitleStyleLock.isLockedByAss(libass, mpv, optionCodec, null, liveCodec, null, emptySet())

    @Test
    fun `an ASS track playing locks the style even when a stale option says SRT`() {
        // Tracks changed while the panel was open: the snapshot's option 0 was SRT, the live track 0 is ASS.
        assertTrue(locked(optionCodec = "SRT", liveCodec = "ass"))
    }

    @Test
    fun `an ASS option locks it, and plain text on both sides doesn't`() {
        assertTrue(locked(optionCodec = "ass", liveCodec = "SRT"))
        assertFalse(locked(optionCodec = "SRT", liveCodec = "SRT"))
    }

    @Test
    fun `nothing is locked without libass or mpv`() {
        assertFalse(locked(optionCodec = "ass", liveCodec = "ass", libass = false, mpv = false))
        assertTrue(locked(liveCodec = "ass", libass = false, mpv = true))
    }
}
