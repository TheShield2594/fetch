package com.fetch.tv.ui.brand

/**
 * How the FETCH wordmark is set, for every client: the letters are [DotMatrix]'s, the sizes here,
 * so the TV's rail and the desktop's are the same mark at the same size. Heights are the dot
 * matrix's full height in dp; the width follows (33 dots by 7).
 */
object Wordmark {
    const val TEXT = "FETCH"

    /**
     * In the navigation rail. It was 14dp, a size that read as a caption from across a room;
     * 18dp is still inside the expanded rail (about 85dp wide) on both clients.
     */
    const val RAIL_HEIGHT_DP = 18f

    /** On a first-run or brand screen, where the name is the point of the screen. */
    const val TITLE_HEIGHT_DP = 32f

    /** The dog tile's corner, as a share of its side: the launcher icon's and the website's. */
    const val MARK_CORNER_PERCENT = 23

    /** The wordmark's width for a given [height], in the same unit. */
    fun widthFor(height: Float): Float = height * DotMatrix.layout(TEXT).second / DotMatrix.ROWS
}
