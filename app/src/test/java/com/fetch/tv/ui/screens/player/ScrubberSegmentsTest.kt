package com.fetch.tv.ui.screens.player

import com.fetch.tv.data.repository.SkipInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrubberSegmentsTest {

    private fun interval(start: Double, end: Double, type: String) =
        SkipInterval(startTime = start, endTime = end, type = type, provider = "introdb")

    @Test
    fun segmentsCarryTheirKindForTheBandLabel() {
        val segments = scrubberSegments(
            listOf(
                interval(1_500.0, 1_800.0, "ED"),
                interval(0.0, 90.0, "op"),
                interval(100.0, 160.0, "recap"),
                interval(1_700.0, 1_800.0, "credits")
            ),
            durationMs = 1_800_000L
        )

        assertEquals(
            listOf(
                ScrubberSegmentKind.INTRO,
                ScrubberSegmentKind.RECAP,
                ScrubberSegmentKind.OUTRO,
                ScrubberSegmentKind.CREDITS
            ),
            segments.map { it.kind }
        )
        assertEquals(0f, segments.first().start, 0.0001f)
        assertEquals(0.05f, segments.first().end, 0.0001f)
    }

    @Test
    fun postCreditsAndUnknownTypesAreNotMarked() {
        assertNull(ScrubberSegmentKind.of("post-credits"))
        assertNull(ScrubberSegmentKind.of("preview"))
        val segments = scrubberSegments(
            listOf(interval(1_000.0, 1_100.0, "post-credits")),
            durationMs = 1_800_000L
        )
        assertEquals(emptyList<ScrubberSegment>(), segments)
    }

    @Test
    fun kindMatchesTheBubbleLabels() {
        assertEquals(ScrubberSegmentKind.INTRO, ScrubberSegmentKind.of("mixed-op"))
        assertEquals(ScrubberSegmentKind.OUTRO, ScrubberSegmentKind.of("mixed-ed"))
        assertEquals(ScrubberSegmentKind.CREDITS, ScrubberSegmentKind.of("movie-credits"))
    }
}
