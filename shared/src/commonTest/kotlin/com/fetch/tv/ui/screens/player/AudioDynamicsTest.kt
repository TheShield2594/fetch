package com.fetch.tv.ui.screens.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AudioDynamicsTest {
    @Test
    fun coefficientsAreWhatConfigureUses() {
        val at48k = AudioDynamics.coefficients(48_000)
        assertEquals(480, at48k.limiterHoldFrames)
        assertTrue(at48k.attack > at48k.release, "a 10 ms attack moves faster than a 250 ms release")
        assertTrue(at48k.rms in 0f..1f && at48k.limiterRelease in 0f..1f)
        // An unknown rate is taken as 48 kHz.
        assertEquals(at48k.rms, AudioDynamics.coefficients(0).rms)
    }

    @Test
    fun nightModeTurnsDownALoudSceneAndUpAQuietOne() {
        val loud = AudioDynamics().apply { configure(48_000) }
        var loudGain = 1f
        repeat(48_000) { loudGain = loud.frameGain(peak = 0.9f, maxSquare = 0.81f, nightModeOn = true, boost = 1f) }
        val quiet = AudioDynamics().apply { configure(48_000) }
        var quietGain = 1f
        repeat(48_000) { quietGain = quiet.frameGain(peak = 0.01f, maxSquare = 0.0001f, nightModeOn = true, boost = 1f) }

        assertTrue(0.9f * loudGain <= AudioDynamics.LIMITER_CEILING + 1e-5f)
        assertTrue(loudGain < 1f)
        assertEquals(AudioDynamics.dbToLinear(AudioDynamics.NIGHT_MODE_MAKEUP_DB), quietGain, 1e-3f)
    }
}
