package com.fetch.tv.core.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChapterRulesSharedTest {
    @Test
    fun `an episode's named opening and ending become an intro and an outro`() {
        val duration = 1_440_000L
        val chapters = ChapterRules.normalize(
            listOf(
                Chapter(0L, title = "Prologue"),
                Chapter(60_000L, title = "Chapter 2 - Opening"),
                Chapter(150_000L, title = "Part A"),
                Chapter(1_300_000L, title = "Ending"),
                Chapter(1_390_000L, title = "Preview"),
            ),
            duration,
        )
        val parts = ChapterRules.skipParts(chapters, duration, isMovie = false)
        assertEquals(
            listOf(ChapterRules.SkipPart(60.0, 150.0, "intro"), ChapterRules.SkipPart(1_300.0, 1_390.0, "outro")),
            parts,
        )
    }

    @Test
    fun `a story chapter that only starts like a segment name is not one`() {
        assertNull(ChapterRules.segmentKind("Intro to the Murder", isMovie = true))
        assertNull(ChapterRules.segmentKind("Ending", isMovie = true))
        assertNull(ChapterRules.segmentKind(" ".repeat(500) + "x", isMovie = false))
        assertEquals(ChapterRules.SegmentKind.CREDITS, ChapterRules.segmentKind("End Credits", isMovie = true))
    }

    @Test
    fun `nothing is found without a known length`() {
        val chapters = listOf(Chapter(0L, 60_000L, "Intro"))
        assertTrue(ChapterRules.skipParts(chapters, 0L, isMovie = false).isEmpty())
    }
}
