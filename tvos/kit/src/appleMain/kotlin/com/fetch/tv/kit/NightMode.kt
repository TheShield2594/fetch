package com.fetch.tv.kit

import com.fetch.tv.core.player.MpvAudioDynamicsFilter
import com.fetch.tv.ui.screens.player.AudioDynamics

/**
 * Night mode and the volume boost in Apple's player: the Android TV's compressor and limiter (shared [AudioDynamics]),
 * whose numbers the app's audio tap reads here. The tap runs the curve in Swift on the audio
 * thread, where Kotlin can't be called.
 */
class NightModeCoefficients(
    val rms: Float,
    val attack: Float,
    // Not `release`, which Swift would see renamed (NSObject has a release method).
    val releaseCoeff: Float,
    val limiterRelease: Float,
    val limiterHoldFrames: Int
)

object NightModeDynamics {
    fun coefficients(sampleRate: Int): NightModeCoefficients = AudioDynamics.coefficients(sampleRate).let {
        NightModeCoefficients(it.rms, it.attack, it.release, it.limiterRelease, it.limiterHoldFrames)
    }

    /** The boost's range, in dB (the Android TV's; 0 is off), and its gain. */
    const val MAX_BOOST_DB = MpvAudioDynamicsFilter.MAX_DB
    fun boostGain(db: Int): Float = AudioDynamics.boostDbToLinear(db.coerceIn(0, MAX_BOOST_DB))

    val thresholdDb: Float get() = AudioDynamics.COMPRESSOR_THRESHOLD_DB
    val ratio: Float get() = AudioDynamics.COMPRESSOR_RATIO
    val kneeDb: Float get() = AudioDynamics.COMPRESSOR_KNEE_DB
    val makeupDb: Float get() = AudioDynamics.NIGHT_MODE_MAKEUP_DB
    val limiterCeiling: Float get() = AudioDynamics.LIMITER_CEILING
    val limiterKneeStart: Float get() = AudioDynamics.LIMITER_KNEE_START
    val meanSquareFloor: Float get() = AudioDynamics.MEAN_SQUARE_FLOOR
}
