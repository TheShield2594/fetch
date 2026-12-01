package com.fetch.tv.ui.screens.player

import androidx.media3.exoplayer.SeekParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** mpv parity with ExoPlayer (#767): seek precision, passthrough and track labels. */
class MpvParityTest {

    @Test
    fun exactSeekParametersSeekExactly() {
        assertTrue(mpvSeekIsExact(SeekParameters.EXACT))
        assertFalse(mpvSeekIsExact(SeekParameters.CLOSEST_SYNC))
        // Media3's default is exact; seekPlaybackTo always passes its parameters explicitly.
        assertTrue(mpvSeekIsExact(SeekParameters.DEFAULT))
        assertFalse(mpvSeekIsExact(SeekParameters.PREVIOUS_SYNC))
    }

    @Test
    fun seekFlagsAndSecondsAreWhatMpvReads() {
        assertEquals("absolute+exact", mpvSeekFlags(exact = true))
        assertEquals("absolute+keyframes", mpvSeekFlags(exact = false))
        assertEquals("12.345", mpvSeekSeconds(12_345L))
        assertEquals("0.000", mpvSeekSeconds(-5L))
    }

    @Test
    fun seekSecondsUseADotWhateverTheLocale() {
        val previous = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("1.500", mpvSeekSeconds(1_500L))
        } finally {
            java.util.Locale.setDefault(previous)
        }
    }

    private fun spdif(
        isBluetooth: Boolean = false,
        downmix: Boolean = false,
        forceOptical: Boolean = false,
        ac3: Boolean = false,
        eac3: Boolean = false,
        dts: Boolean = false,
        dtsHd: Boolean = false,
        trueHd: Boolean = false
    ) = mpvAudioSpdifCodecs(isBluetooth, downmix, forceOptical, ac3, eac3, dts, dtsHd, trueHd)

    @Test
    fun passthroughFollowsTheRoutesCapabilities() {
        assertEquals("ac3,eac3,dts-hd,truehd", spdif(ac3 = true, eac3 = true, dts = true, dtsHd = true, trueHd = true))
        assertEquals("ac3,dts", spdif(ac3 = true, dts = true))
        assertEquals("", spdif())
    }

    @Test
    fun bluetoothAndDownmixDecodeEverything() {
        assertEquals("", spdif(isBluetooth = true, ac3 = true, eac3 = true, trueHd = true))
        assertEquals("", spdif(downmix = true, ac3 = true, eac3 = true, trueHd = true))
        assertEquals("", spdif(isBluetooth = true, forceOptical = true))
    }

    @Test
    fun forcedAc3PassesOnlyAc3AndTranscodesTheRest() {
        assertEquals("ac3", spdif(forceOptical = true))
        assertEquals("ac3", spdif(forceOptical = true, eac3 = true, dtsHd = true, trueHd = true))
        assertTrue(mpvTranscodesToAc3(isBluetooth = false, downmix = false, forceOptical = true))
        assertFalse(mpvTranscodesToAc3(isBluetooth = true, downmix = false, forceOptical = true))
        assertFalse(mpvTranscodesToAc3(isBluetooth = false, downmix = true, forceOptical = true))
        assertFalse(mpvTranscodesToAc3(isBluetooth = false, downmix = false, forceOptical = false))
    }

    @Test
    fun audioCodecIdsReadAsExoPlayerNamesThem() {
        assertEquals("E-AC-3", mpvAudioCodecName("eac3"))
        assertEquals("E-AC-3-JOC", mpvAudioCodecName("eac3", "Dolby Digital Plus + Dolby Atmos"))
        assertEquals("AC-3", mpvAudioCodecName("ac3"))
        assertEquals("TrueHD", mpvAudioCodecName("truehd"))
        assertEquals("DTS-HD", mpvAudioCodecName("dts", "DTS-HD MA"))
        assertEquals("DTS-HD", mpvAudioCodecName("dts", "DTS-HD HRA"))
        assertEquals("DTS", mpvAudioCodecName("dts", "DTS"))
        assertEquals("DTS", mpvAudioCodecName("dts"))
        assertEquals("AAC", mpvAudioCodecName("aac", "LC"))
        assertEquals("PCM", mpvAudioCodecName("pcm_s24le"))
        assertEquals("FLAC", mpvAudioCodecName("FLAC"))
        assertEquals("XYZ", mpvAudioCodecName("xyz"))
        assertNull(mpvAudioCodecName(null))
        assertNull(mpvAudioCodecName(" "))
    }

    @Test
    fun videoCodecIdsReadAsStreamInfoNamesThem() {
        assertEquals("HEVC", mpvVideoCodecName("hevc"))
        assertEquals("AVC", mpvVideoCodecName("h264"))
        assertEquals("AV1", mpvVideoCodecName("av1"))
        assertEquals("MPEG-2", mpvVideoCodecName("mpeg2video"))
        assertEquals("VC-1", mpvVideoCodecName("vc1"))
        assertEquals("theora", mpvVideoCodecName("theora"))
        assertNull(mpvVideoCodecName(null))
    }

    @Test
    fun aPassthroughListIsRecordedOnlyOnceMpvTookIt() {
        assertEquals("ac3,eac3", nextAppliedSpdifCodecs(previous = null, requested = "ac3,eac3", applied = true))
        // mpv wasn't up, or the update failed: the old list stays, so the next change retries.
        assertNull(nextAppliedSpdifCodecs(previous = null, requested = "ac3,eac3", applied = false))
        assertEquals("truehd", nextAppliedSpdifCodecs(previous = "truehd", requested = "ac3", applied = false))
        // Retried once mpv takes it.
        assertEquals("ac3", nextAppliedSpdifCodecs(previous = "truehd", requested = "ac3", applied = true))
    }
}
