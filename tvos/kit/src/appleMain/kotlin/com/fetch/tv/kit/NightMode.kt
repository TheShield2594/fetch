package com.fetch.tv.kit

import com.fetch.tv.ui.screens.player.AudioDynamics

/**
 * Night mode in Apple's player: the Android TV's compressor and limiter (shared [AudioDynamics]),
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

    val thresholdDb: Float get() = AudioDynamics.COMPRESSOR_THRESHOLD_DB
    val ratio: Float get() = AudioDynamics.COMPRESSOR_RATIO
    val kneeDb: Float get() = AudioDynamics.COMPRESSOR_KNEE_DB
    val makeupDb: Float get() = AudioDynamics.NIGHT_MODE_MAKEUP_DB
    val limiterCeiling: Float get() = AudioDynamics.LIMITER_CEILING
    val limiterKneeStart: Float get() = AudioDynamics.LIMITER_KNEE_START
    val meanSquareFloor: Float get() = AudioDynamics.MEAN_SQUARE_FLOOR
}
