package com.fetch.tv.core.streams

import com.fetch.tv.core.streams.ranking.AudioFormat
import com.fetch.tv.core.streams.ranking.HdrFormat
import com.fetch.tv.core.streams.ranking.ReleaseSource
import com.fetch.tv.core.streams.ranking.StreamResolution
import com.fetch.tv.core.streams.ranking.VideoCodec

/** The words a [SpecLine] uses in plain language; see [SpecLine.inPlainWords]. */
data class PlainSpecWords(
    /** 4K, or HDR / Dolby Vision without a known resolution. */
    val bestPicture: String,
    /** 720p to 1440p. */
    val hdPicture: String,
    /** Below 720p. */
    val sdPicture: String,
    /** Atmos, TrueHD, DTS-HD MA, DTS:X. */
    val cinemaSound: String,
    /** Dolby Digital (Plus) and DTS. */
    val surroundSound: String,
    /** Replaces the cached label. */
    val startsNow: String
) {
    companion object {
        val English = PlainSpecWords(
            bestPicture = "Best picture",
            hdPicture = "HD picture",
            sdPicture = "SD picture",
            cinemaSound = "Cinema sound",
            surroundSound = "Surround sound",
            startsNow = "Starts now"
        )
    }
}

/**
 * The same line in words anyone understands: "4K · DV P8 · TrueHD Atmos · Cached" reads
 * "Best picture · Cinema sound · Starts now". The picture becomes one word, the sound one word,
 * and the cached label says what it means. Codecs, release sources and sizes are dropped: they
 * mean nothing to someone who just wants to watch. [SpecLine.leading] (such as the time left)
 * and anything this doesn't recognise (a year, a rating) stay as they are, so a line that names
 * no stream is unchanged.
 */
fun SpecLine.inPlainWords(words: PlainSpecWords): SpecLine {
    var picture: Picture? = null
    var hdr = false
    var sound: Sound? = null
    val kept = mutableListOf<String>()
    var pictureAt = -1
    var soundAt = -1

    labels.forEach { raw ->
        val label = raw.trim()
        val resolution = RESOLUTIONS[label]
        val labelSound = soundOf(label)
        when {
            resolution != null -> {
                picture = picture?.let { maxOf(it, resolution) } ?: resolution
                if (pictureAt < 0) pictureAt = kept.size
            }
            isHdrLabel(label) -> {
                hdr = true
                if (pictureAt < 0) pictureAt = kept.size
            }
            labelSound != null -> {
                sound = sound?.let { maxOf(it, labelSound) } ?: labelSound
                if (soundAt < 0) soundAt = kept.size
            }
            isJargon(label) -> Unit
            else -> kept += label
        }
    }

    val shownPicture = picture ?: if (hdr) Picture.BEST else null
    val pictureWord = when (shownPicture) {
        Picture.BEST -> words.bestPicture
        Picture.HD -> words.hdPicture
        Picture.SD -> words.sdPicture
        null -> null
    }
    val soundWord = when (sound) {
        Sound.CINEMA -> words.cinemaSound
        Sound.SURROUND -> words.surroundSound
        null -> null
    }
    // Picture, then sound, where the first of each stood among what's kept.
    val result = kept.toMutableList()
    if (soundWord != null) result.add(soundAt.coerceIn(0, result.size), soundWord)
    if (pictureWord != null) result.add(pictureAt.coerceIn(0, result.size), pictureWord)
    return SpecLine(
        leading = leading,
        labels = result,
        cached = cached?.let { words.startsNow }
    )
}

private enum class Picture { SD, HD, BEST }

private enum class Sound { SURROUND, CINEMA }

private val RESOLUTIONS: Map<String, Picture> = StreamResolution.entries
    .filter { it.label.isNotEmpty() }
    .associate { res ->
        res.label to when {
            res.height >= 2160 -> Picture.BEST
            res.height >= 720 -> Picture.HD
            else -> Picture.SD
        }
    } + mapOf("2160p" to Picture.BEST, "UHD" to Picture.BEST)

private val HDR_LABELS: Set<String> =
    HdrFormat.entries.map { it.label }.toSet() + setOf("Dolby Vision", "HDR")

private fun isHdrLabel(label: String): Boolean =
    label in HDR_LABELS || DV_PROFILE.matches(label)

private val DV_PROFILE = Regex("""DV P\d+""")

private val CINEMA_AUDIO = AudioFormat.entries.filter { it.isLossless && it.isPassthroughOnly }.map { it.label }
private val SURROUND_AUDIO = listOf(AudioFormat.EAC3, AudioFormat.AC3, AudioFormat.DTS).map { it.label }
private val PLAIN_AUDIO = listOf(AudioFormat.FLAC, AudioFormat.OPUS, AudioFormat.AAC, AudioFormat.MP3).map { it.label }

/**
 * The sound a label names, or null. Labels come as "TrueHD Atmos", "DD+ Atmos", "Atmos",
 * "DTS-HD MA" or "DD+"; anything naming Atmos is cinema sound whatever carries it.
 */
private fun soundOf(label: String): Sound? {
    val words = label.removeSuffix(" Atmos")
    return when {
        label == "Atmos" || label.endsWith(" Atmos") -> Sound.CINEMA
        words in CINEMA_AUDIO -> Sound.CINEMA
        words in SURROUND_AUDIO -> Sound.SURROUND
        else -> null
    }
}

private val JARGON: Set<String> =
    VideoCodec.entries.map { it.label }.filter { it.isNotEmpty() }.toSet() +
        ReleaseSource.entries.map { it.label }.filter { it.isNotEmpty() } +
        PLAIN_AUDIO +
        setOf("SDR")

private val SIZE = Regex("""\d+(\.\d+)? (GB|MB)""")

/** Codecs, sources, plain audio codecs and sizes: dropped from a plain line. */
private fun isJargon(label: String): Boolean = label in JARGON || SIZE.matches(label)
