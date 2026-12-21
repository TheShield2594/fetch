package com.fetch.tv.core.player

/**
 * The Video quality choice for an HLS stream in a player that doesn't list its renditions itself
 * (Apple's AVPlayer on the Apple TV), read from the master playlist, with the Android TV's rules
 * (`VideoQualityPolicy`): Auto, then the heights highest first, offered only when there are two
 * or more.
 */
object HlsQuality {
    /** "Auto": the player adapts, under the profile's resolution cap when one is set. */
    const val AUTO = 0

    private const val STREAM_INF = "#EXT-X-STREAM-INF:"
    private val resolution = Regex("""(?:^|,)RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE)

    /** The heights [playlist]'s variants name, highest first, each once; none for a media playlist. */
    fun heights(playlist: String): List<Int> = playlist.lineSequence()
        .map { it.trim() }
        .filter { it.startsWith(STREAM_INF, ignoreCase = true) }
        .mapNotNull { line -> resolution.find(line.substring(STREAM_INF.length))?.groupValues?.get(2)?.toIntOrNull() }
        .filter { it > 0 }
        .distinct()
        .sortedDescending()
        .toList()

    /** The heights to offer: empty when there is nothing to choose (fewer than two). */
    fun options(playlist: String): List<Int> = heights(playlist).takeIf { it.size >= 2 }.orEmpty()

    /**
     * The tallest picture the player may pick for [choice]: the chosen height, or under Auto the
     * profile's [capHeight]; 0 means no limit. AVPlayer can only be held under a size, not to
     * one, so a chosen height may still drop lower on a slow link.
     */
    fun maxHeight(choice: Int, capHeight: Int): Int = when {
        choice > 0 -> choice
        capHeight > 0 -> capHeight
        else -> 0
    }

    /** A choice the stream doesn't offer (another source) falls back to Auto. */
    fun effectiveChoice(choice: Int, options: List<Int>): Int = if (choice in options) choice else AUTO

    fun heightLabel(height: Int): String = "${height}p"
}
