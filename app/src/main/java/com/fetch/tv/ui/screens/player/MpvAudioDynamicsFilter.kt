package com.fetch.tv.ui.screens.player

import java.util.Locale

/**
 * The mpv side of the volume boost and Night mode (#633), as one labelled entry in mpv's `af` list
 * so it never replaces another audio filter: the boost goes through `alimiter` instead of mpv's
 * `volume` (which clips above 100%), and Night mode puts an RMS `acompressor` in front of it. The
 * settings follow [AudioDynamics] so both engines sound alike.
 */
internal object MpvAudioDynamicsFilter {

    /** The `af` label: commands touch only this entry, whatever else is in the chain. */
    const val LABEL = "fetchdynamics"

    /**
     * The lavfi graph for [amplificationDb] and [nightMode], or null when neither applies and the
     * audio should pass untouched.
     */
    fun graph(amplificationDb: Int, nightMode: Boolean): String? {
        val db = amplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
        if (db == AUDIO_AMPLIFICATION_MIN_DB && !nightMode) return null
        val limiter = "alimiter=level_in=${number(AudioDynamics.boostDbToLinear(db))}" +
            ":limit=${number(AudioDynamics.LIMITER_CEILING)}" +
            ":attack=$LIMITER_ATTACK_MS:release=${number(AudioDynamics.LIMITER_RELEASE_MS)}" +
            // No automatic levelling (it would undo the limiter's gain reduction), and no delay.
            ":level=0:latency=1"
        if (!nightMode) return limiter
        val compressor = "acompressor=threshold=${number(AudioDynamics.dbToLinear(AudioDynamics.COMPRESSOR_THRESHOLD_DB))}" +
            ":ratio=${number(AudioDynamics.COMPRESSOR_RATIO)}" +
            ":attack=${number(AudioDynamics.COMPRESSOR_ATTACK_MS)}" +
            ":release=${number(AudioDynamics.COMPRESSOR_RELEASE_MS)}" +
            ":knee=${number(AudioDynamics.dbToLinear(AudioDynamics.COMPRESSOR_KNEE_DB))}" +
            ":makeup=${number(AudioDynamics.dbToLinear(AudioDynamics.NIGHT_MODE_MAKEUP_DB))}" +
            ":detection=rms:link=maximum"
        return "$compressor,$limiter"
    }

    /**
     * The mpv commands that bring the labelled entry in line with the settings: always drop the
     * current one first (a no-op when there is none), then add the new one if anything applies.
     */
    fun commands(amplificationDb: Int, nightMode: Boolean): List<Array<String>> {
        val remove = arrayOf("af", "remove", "@$LABEL")
        val graph = graph(amplificationDb, nightMode) ?: return listOf(remove)
        return listOf(remove, arrayOf("af", "add", "@$LABEL:lavfi=[$graph]"))
    }

    /** mpv's `volume` while the filter carries the boost: unity, or the boost would apply twice. */
    const val VOLUME_PERCENT = 100.0

    /** The `volume` that applies [amplificationDb] by itself, for when the filter could not be set. */
    fun fallbackVolumePercent(amplificationDb: Int): Double {
        val db = amplificationDb.coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
        return 100.0 * AudioDynamics.boostDbToLinear(db)
    }

    private const val LIMITER_ATTACK_MS = 5

    /** Always a '.' decimal point, whatever the device locale: mpv would reject a ','. */
    private fun number(value: Float): String =
        String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
}
