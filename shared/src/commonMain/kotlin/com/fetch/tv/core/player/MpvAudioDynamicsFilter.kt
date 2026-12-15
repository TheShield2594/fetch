package com.fetch.tv.core.player

import com.fetch.tv.core.util.formatFixed
import kotlin.math.exp
import kotlin.math.pow

/**
 * The mpv side of the volume boost and Night mode (#633), as one labelled entry in mpv's `af` list
 * so it never replaces another audio filter: the boost goes through `alimiter` instead of mpv's
 * `volume` (which clips above 100%), and Night mode puts an RMS `acompressor` in front of it. The
 * TV and the desktop build the same chain from here, so both engines sound alike; the numbers
 * mirror the TV app's audio engine ([com.fetch.tv.ui.screens.player.AudioDynamics] in the app
 * module), and are repeated here because shared code cannot see them.
 *
 * The desktop folds its above-100% player volume (#967) into the limiter's input too: pass the
 * player's `volume` property as [volumePercent] and it rides along inside the filter, so 200%
 * cannot clip either. Both parameters default to the TV's fixed behaviour.
 */
object MpvAudioDynamicsFilter {

    /** The `af` label: commands touch only this entry, whatever else is in the chain. */
    const val LABEL = "fetchdynamics"

    /** The loudest boost the TV's UI offers, in dB ([AUDIO_AMPLIFICATION_MAX_DB] in the app). */
    const val MAX_DB = 10

    /** The quietest boost, in dB: 0 is off. */
    private const val MIN_DB = 0

    /**
     * The lavfi graph for [amplificationDb] and [nightMode], or null when neither applies and the
     * audio should pass untouched. [maxDb] caps the boost (the desktop's player offers more than
     * the TV's); [volumePercent] folds any player volume above 100 into the limiter's input, so
     * mpv's own `volume` can stay at 100 and never clip (#967).
     */
    fun graph(
        amplificationDb: Int,
        nightMode: Boolean,
        maxDb: Int = MAX_DB,
        volumePercent: Double = VOLUME_PERCENT
    ): String? {
        val db = amplificationDb.coerceIn(MIN_DB, maxDb)
        val fold = volumePercent.coerceAtLeast(VOLUME_PERCENT) / VOLUME_PERCENT
        if (db == MIN_DB && !nightMode && fold == 1.0) return null
        val limiter = "alimiter=level_in=${number((boostDbToLinear(db) * fold).toFloat())}" +
            ":limit=${number(LIMITER_CEILING)}" +
            ":attack=$LIMITER_ATTACK_MS:release=${number(LIMITER_RELEASE_MS)}" +
            // No automatic levelling (it would undo the limiter's gain reduction), and no delay.
            ":level=0:latency=1"
        if (!nightMode) return limiter
        val compressor = "acompressor=threshold=${number(dbToLinear(COMPRESSOR_THRESHOLD_DB))}" +
            ":ratio=${number(COMPRESSOR_RATIO)}" +
            ":attack=${number(COMPRESSOR_ATTACK_MS)}" +
            ":release=${number(COMPRESSOR_RELEASE_MS)}" +
            ":knee=${number(dbToLinear(COMPRESSOR_KNEE_DB))}" +
            ":makeup=${number(dbToLinear(NIGHT_MODE_MAKEUP_DB))}" +
            ":detection=rms:link=maximum"
        return "$compressor,$limiter"
    }

    /**
     * The mpv commands that bring the labelled entry in line with the settings: always drop the
     * current one first (a no-op when there is none), then add the new one if anything applies.
     */
    fun commands(
        amplificationDb: Int,
        nightMode: Boolean,
        maxDb: Int = MAX_DB,
        volumePercent: Double = VOLUME_PERCENT
    ): List<Array<String>> {
        val remove = arrayOf("af", "remove", "@$LABEL")
        val graph = graph(amplificationDb, nightMode, maxDb, volumePercent) ?: return listOf(remove)
        return listOf(remove, arrayOf("af", "add", "@$LABEL:lavfi=[$graph]"))
    }

    /** mpv's `volume` while the filter carries the boost: unity, or the boost would apply twice. */
    const val VOLUME_PERCENT = 100.0

    /** The `volume` that applies [amplificationDb] by itself, for when the filter could not be set. */
    fun fallbackVolumePercent(amplificationDb: Int): Double {
        val db = amplificationDb.coerceIn(MIN_DB, MAX_DB)
        return 100.0 * boostDbToLinear(db)
    }

    // --- The TV app's audio engine values (#633), repeated here so the apps cannot drift apart ---

    private const val LIMITER_ATTACK_MS = 5
    private const val LIMITER_RELEASE_MS = 80f
    private const val COMPRESSOR_THRESHOLD_DB = -28f
    private const val COMPRESSOR_RATIO = 4f
    private const val COMPRESSOR_ATTACK_MS = 10f
    private const val COMPRESSOR_RELEASE_MS = 250f
    private const val COMPRESSOR_KNEE_DB = 8f
    private const val NIGHT_MODE_MAKEUP_DB = 6f
    private const val LN10_OVER_20 = 0.115129255f

    /** -0.5 dBFS: the limiter's output never goes above this. */
    private val LIMITER_CEILING: Float = dbToLinear(-0.5f)

    private fun dbToLinear(db: Float): Float = exp(db * LN10_OVER_20)
    private fun boostDbToLinear(db: Int): Float = if (db == 0) 1f else 10.0.pow(db / 20.0).toFloat()

    /** Always a '.' decimal point, whatever the device locale: mpv would reject a ','. */
    private fun number(value: Float): String =
        formatFixed(value.toDouble(), 4).trimEnd('0').trimEnd('.')
}
