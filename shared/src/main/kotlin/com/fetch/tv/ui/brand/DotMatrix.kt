package com.fetch.tv.ui.brand

/**
 * The dot-matrix face the FETCH wordmark is set in, as data: the same 5×7 letterforms as the
 * TV's Doto wordmark and the website's `dotMatrix.ts`. Kept here, free of any UI toolkit, so
 * every client draws the signature from one source; each one paints the dots its own way.
 *
 * Only the wordmark and digits: it is a display accent, not a text face.
 */
object DotMatrix {
    /** A glyph's width in dots, and the matrix's height. */
    const val GLYPH_WIDTH = 5
    const val ROWS = 7

    /** Two empty columns between characters: the wordmark is tracked out, as on the TV. */
    const val PITCH = GLYPH_WIDTH + 2

    /** The radius each dot is drawn at, in the one-unit cell it sits in. */
    const val DOT_RADIUS = 0.42f

    private val GLYPHS: Map<Char, List<String>> = mapOf(
        'F' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#...."),
        'E' to listOf("#####", "#....", "#....", "####.", "#....", "#....", "#####"),
        'T' to listOf("#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."),
        'C' to listOf(".###.", "#...#", "#....", "#....", "#....", "#...#", ".###."),
        'H' to listOf("#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"),
        '0' to listOf(".###.", "#...#", "#..##", "#.#.#", "##..#", "#...#", ".###."),
        '1' to listOf("..#..", ".##..", "..#..", "..#..", "..#..", "..#..", ".###."),
        '2' to listOf(".###.", "#...#", "....#", "...#.", "..#..", ".#...", "#####"),
        '3' to listOf("#####", "...#.", "..#..", "...#.", "....#", "#...#", ".###."),
        '4' to listOf("...#.", "..##.", ".#.#.", "#..#.", "#####", "...#.", "...#."),
        '5' to listOf("#####", "#....", "####.", "....#", "....#", "#...#", ".###."),
        '6' to listOf("..##.", ".#...", "#....", "####.", "#...#", "#...#", ".###."),
        '7' to listOf("#####", "....#", "...#.", "..#..", ".#...", ".#...", ".#..."),
        '8' to listOf(".###.", "#...#", "#...#", ".###.", "#...#", "#...#", ".###."),
        '9' to listOf(".###.", "#...#", "#...#", ".####", "....#", "...#.", ".##.."),
    )

    /** One lit dot: its centre in dot units, from the top-left of the run. */
    data class Dot(val x: Float, val y: Float)

    /** The lit dots for [text], and the run's width in dot units. Unknown characters throw. */
    fun layout(text: String): Pair<List<Dot>, Int> {
        val chars = text.uppercase()
        val dots = chars.flatMapIndexed { index, char ->
            val rows = GLYPHS[char] ?: throw IllegalArgumentException("No dot-matrix glyph for '$char'")
            rows.flatMapIndexed { y, row ->
                row.mapIndexedNotNull { x, cell ->
                    if (cell == '#') Dot(index * PITCH + x + 0.5f, y + 0.5f) else null
                }
            }
        }
        return dots to maxOf(0, chars.length * PITCH - 2)
    }
}
