package com.fetch.tv.ui.screens.player

/**
 * The video quality choice for adaptive streams (#775): HLS and DASH (live TV, Jellyfin and Plex
 * transcodes) carry several renditions, and the player otherwise steps between them on its own.
 * Kept free of Android so it can be tested.
 */
internal object VideoQualityPolicy {
    /** "Auto": the player picks, up to the data-saver limit if one is set. */
    const val AUTO = 0

    /** The data-saver limits offered in settings; [AUTO] is no limit. */
    val CAP_CHOICES: List<Int> = listOf(AUTO, 2160, 1080, 720, 480)

    /** A rendition of the playing video: its height and whether the device can decode it. */
    data class Rendition(val height: Int, val supported: Boolean)

    /**
     * The heights to offer, highest first: only for an adaptive stream with at least two sizes
     * the device can decode. Empty means there is nothing to choose.
     */
    fun options(renditions: List<Rendition>, isAdaptive: Boolean): List<Int> {
        if (!isAdaptive) return emptyList()
        val heights = renditions.filter { it.supported && it.height > 0 }
            .map { it.height }
            .distinct()
            .sortedDescending()
        return if (heights.size >= 2) heights else emptyList()
    }

    /**
     * The picture-size bounds for the track selector, as (min height, max height). A chosen height
     * holds the player to it (it may still move between bitrates of that size); Auto lets it
     * adapt, under [capHeight] when one is set.
     */
    fun heightBounds(choice: Int, capHeight: Int): Pair<Int, Int> = when {
        choice > 0 -> choice to choice
        capHeight > 0 -> 0 to capHeight
        else -> 0 to Int.MAX_VALUE
    }

    /** A choice that is no longer offered (another stream, other renditions) falls back to Auto. */
    fun effectiveChoice(choice: Int, options: List<Int>): Int = if (choice in options) choice else AUTO

    fun heightLabel(height: Int): String = "${height}p"
}
