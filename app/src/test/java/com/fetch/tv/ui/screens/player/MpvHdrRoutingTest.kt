package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

/** #913: what happens to an HDR or Dolby Vision title once mpv has decoded it. */
class MpvHdrRoutingTest {
    private fun action(
        auto: Boolean = true,
        exoFailed: Boolean = false,
        transfer: String? = "bt.1886",
        dv: Int? = null
    ) = mpvHdrAction(chosenByAuto = auto, exoPlayerFailedHere = exoFailed, transfer = transfer, dolbyVisionProfile = dv)

    @Test
    fun sdrStaysOnMpv() {
        assertEquals(MpvHdrAction.KEEP, action())
        assertEquals(MpvHdrAction.KEEP, action(auto = false))
        assertEquals(MpvHdrAction.KEEP, action(transfer = "srgb"))
        assertEquals(MpvHdrAction.KEEP, action(transfer = null))
    }

    @Test
    fun autoMovesUntaggedHdrToExoPlayer() {
        assertEquals(MpvHdrAction.SWITCH_TO_EXOPLAYER, action(transfer = "pq"))
        assertEquals(MpvHdrAction.SWITCH_TO_EXOPLAYER, action(transfer = "HLG"))
        assertEquals(MpvHdrAction.SWITCH_TO_EXOPLAYER, action(dv = 8))
        assertEquals(MpvHdrAction.SWITCH_TO_EXOPLAYER, action(transfer = "pq", dv = 5))
    }

    @Test
    fun mpvChosenOnPurposeKeepsPlayingWithANotice() {
        assertEquals(MpvHdrAction.NOTIFY, action(auto = false, transfer = "pq"))
        assertEquals(MpvHdrAction.NOTIFY, action(auto = false, transfer = "hlg"))
        assertEquals(MpvHdrAction.NOTIFY, action(auto = false, transfer = "pq", dv = 8))
    }

    @Test
    fun dolbyVisionProfile5MovesEvenWhenMpvWasChosen() {
        // No HDR10 base layer: mpv draws it green and purple.
        assertEquals(MpvHdrAction.SWITCH_TO_EXOPLAYER, action(auto = false, dv = 5))
    }

    @Test
    fun aStreamExoPlayerAlreadyFailedOnIsNeverSentBack() {
        assertEquals(MpvHdrAction.NOTIFY, action(exoFailed = true, transfer = "pq"))
        assertEquals(MpvHdrAction.NOTIFY, action(auto = false, exoFailed = true, dv = 5))
        assertEquals(MpvHdrAction.KEEP, action(exoFailed = true))
    }
}
