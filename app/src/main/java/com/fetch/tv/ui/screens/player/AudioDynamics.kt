package com.fetch.tv.ui.screens.player

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.tanh

/**
 * The volume boost's dynamics, one audio frame at a time (#633): an optional RMS compressor
 * ("Night mode") and then a zero-latency peak limiter that keeps the boosted signal under full
 * scale, in place of the hard clip that distorted loud scenes.
 *
 * Every channel of a frame gets the same gain (the detectors are linked), so the stereo image and
 * the downmix balance stay put. There is no look-ahead: the limiter's attack is instant and its
 * knee is soft, so it never clips and adds no latency, which keeps A/V sync and flush/end of
 * stream trivial (nothing is held back). Allocation-free and confined to the audio thread.
 */
internal class AudioDynamics {

    private var rmsCoeff = 0f
    private var attackCoeff = 0f
    private var releaseCoeff = 0f
    private var limiterReleaseCoeff = 0f
    private var limiterHoldFrames = 0

    // Compressor state: smoothed mean square of the loudest channel, and gain reduction in dB.
    private var meanSquare = 0f
    private var gainReductionDb = 0f

    // Limiter state: peak envelope (after the boost and the compressor) and its hold countdown.
    private var envelope = 0f
    private var holdRemaining = 0

    init {
        configure(DEFAULT_SAMPLE_RATE)
    }

    fun configure(sampleRate: Int) {
        val rate = if (sampleRate > 0) sampleRate else DEFAULT_SAMPLE_RATE
        rmsCoeff = smoothingCoeff(COMPRESSOR_RMS_WINDOW_MS, rate)
        attackCoeff = smoothingCoeff(COMPRESSOR_ATTACK_MS, rate)
        releaseCoeff = smoothingCoeff(COMPRESSOR_RELEASE_MS, rate)
        limiterReleaseCoeff = 1f - smoothingCoeff(LIMITER_RELEASE_MS, rate)
        limiterHoldFrames = (LIMITER_HOLD_MS * rate / 1000f).toInt()
        reset()
    }

    /** Forgets the signal so far (a seek, a new stream): the next frame starts from unity. */
    fun reset() {
        meanSquare = 0f
        gainReductionDb = 0f
        envelope = 0f
        holdRemaining = 0
    }

    /**
     * The gain for one frame whose loudest sample has magnitude [peak] and whose loudest channel
     * has square [maxSquare] (samples normalised to ±1), boosted by the linear [boost] and, with
     * [nightModeOn], compressed. Multiplying every sample of the frame by it keeps all of them
     * under [LIMITER_CEILING].
     */
    fun frameGain(peak: Float, maxSquare: Float, nightModeOn: Boolean, boost: Float): Float {
        var preGain = boost
        if (nightModeOn) {
            meanSquare += rmsCoeff * (maxSquare - meanSquare)
            val levelDb = 10f * log10(meanSquare + MEAN_SQUARE_FLOOR)
            val target = compressorGainReductionDb(levelDb)
            val coeff = if (target > gainReductionDb) attackCoeff else releaseCoeff
            gainReductionDb += coeff * (target - gainReductionDb)
            preGain *= dbToLinear(NIGHT_MODE_MAKEUP_DB - gainReductionDb)
        }

        val level = peak * preGain
        if (level >= envelope) {
            envelope = level
            holdRemaining = limiterHoldFrames
        } else if (holdRemaining > 0) {
            holdRemaining--
        } else {
            envelope = level + limiterReleaseCoeff * (envelope - level)
        }
        if (envelope <= LIMITER_KNEE_START) return preGain
        // |sample * preGain| <= level <= envelope, and softCeiling(envelope) < LIMITER_CEILING.
        return preGain * softCeiling(envelope) / envelope
    }

    internal companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000

        const val COMPRESSOR_THRESHOLD_DB = -28f
        const val COMPRESSOR_RATIO = 4f
        const val COMPRESSOR_KNEE_DB = 8f
        const val COMPRESSOR_RMS_WINDOW_MS = 10f
        const val COMPRESSOR_ATTACK_MS = 10f
        const val COMPRESSOR_RELEASE_MS = 250f
        const val NIGHT_MODE_MAKEUP_DB = 6f

        /** -0.5 dBFS: the limiter's output never goes above this. */
        val LIMITER_CEILING: Float = dbToLinear(-0.5f)
        /** -3 dBFS: below this the limiter leaves the signal alone; above it the knee bends. */
        val LIMITER_KNEE_START: Float = dbToLinear(-3f)
        const val LIMITER_HOLD_MS = 10f
        const val LIMITER_RELEASE_MS = 80f

        private const val MEAN_SQUARE_FLOOR = 1e-12f
        /** ln(10) / 20, as a literal: a computed val here would still be 0 when the vals above use it. */
        private const val LN10_OVER_20 = 0.115129255f

        fun dbToLinear(db: Float): Float = exp(db * LN10_OVER_20)

        fun boostDbToLinear(db: Int): Float = if (db == 0) 1f else 10.0.pow(db / 20.0).toFloat()

        /** Soft-knee compressor curve: how many dB to take off a signal at [levelDb]. */
        fun compressorGainReductionDb(levelDb: Float): Float {
            val over = levelDb - COMPRESSOR_THRESHOLD_DB
            val slope = 1f - 1f / COMPRESSOR_RATIO
            val halfKnee = COMPRESSOR_KNEE_DB / 2f
            return when {
                over <= -halfKnee -> 0f
                over < halfKnee -> slope * (over + halfKnee) * (over + halfKnee) / (2f * COMPRESSOR_KNEE_DB)
                else -> slope * over
            }
        }

        /** Unity up to the knee, then bends smoothly toward (never reaching) the ceiling. */
        fun softCeiling(level: Float): Float {
            val span = LIMITER_CEILING - LIMITER_KNEE_START
            return LIMITER_KNEE_START + span * tanh((level - LIMITER_KNEE_START) / span)
        }

        private fun smoothingCoeff(timeMs: Float, sampleRate: Int): Float =
            (1.0 - exp(-1000.0 / (timeMs * sampleRate))).toFloat()
    }
}
