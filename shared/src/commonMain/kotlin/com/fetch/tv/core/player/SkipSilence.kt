package com.fetch.tv.core.player

/**
 * The TV's skip silence for mpv: a level meter on the audio, read back through mpv's
 * `af-metadata`, and [SilenceSkipper] deciding when to hurry. Shared by the desktop's built-in
 * player and the Apple TV's.
 */
object SkipSilence {
    /** The label of the level meter the player adds. */
    const val FILTER_LABEL = "fetch-silence"

    /** A level meter that tags every audio frame with its loudness, read back through `af-metadata/<label>`. */
    const val FILTER = "@$FILTER_LABEL:lavfi=[astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none]"

    /** The loudness key `astats` writes. */
    const val RMS_KEY = "lavfi.astats.Overall.RMS_level"

    /** How often the player reads the level. */
    const val POLL_MS = 200L

    /** The RMS level in dBFS from mpv's `af-metadata/<label>` (a JSON object, or key=value pairs). */
    fun rmsLevel(metadata: String?): Double? {
        if (metadata.isNullOrBlank()) return null
        val at = metadata.indexOf(RMS_KEY)
        if (at < 0) return null
        var i = at + RMS_KEY.length
        if (metadata.getOrNull(i) == '"') i++
        while (i < metadata.length && metadata[i].isWhitespace()) i++
        if (metadata.getOrNull(i) != ':' && metadata.getOrNull(i) != '=') return null
        i++
        while (i < metadata.length && metadata[i].isWhitespace()) i++
        if (metadata.getOrNull(i) == '"') i++
        if (metadata.startsWith("-inf", i)) return Double.NEGATIVE_INFINITY
        val start = i
        while (i < metadata.length && (metadata[i].isDigit() || metadata[i] == '.' || (i == start && metadata[i] == '-'))) i++
        return metadata.substring(start, i).toDoubleOrNull()
    }
}

/**
 * Speeds through silence, as the TV's skip silence shortens it: once the sound has stayed below
 * [thresholdDb] for [minSilenceSec], playback runs at [fastSpeed] times the chosen speed until
 * there's sound again. [sample] returns the speed factor to switch to, or null to stay.
 */
class SilenceSkipper(
    private val thresholdDb: Double = -50.0,
    private val minSilenceSec: Double = 0.6,
    val fastSpeed: Double = 3.0,
) {
    private var quietSince: Double? = null
    var hurrying = false
        private set

    /** [levelDb] at wall time [nowSec]; null level (no reading) changes nothing. */
    fun sample(levelDb: Double?, nowSec: Double): Double? {
        if (levelDb == null) return null
        val quiet = levelDb <= thresholdDb
        if (!quiet) {
            quietSince = null
            if (hurrying) {
                hurrying = false
                return 1.0
            }
            return null
        }
        val since = quietSince ?: nowSec.also { quietSince = it }
        if (!hurrying && nowSec - since >= minSilenceSec) {
            hurrying = true
            return fastSpeed
        }
        return null
    }

    /** Back to normal speed (a seek, a pause, the file changing). */
    fun reset(): Double? {
        quietSince = null
        return if (hurrying) 1.0.also { hurrying = false } else null
    }
}
