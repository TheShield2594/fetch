package com.fetch.tv.ui.screens.player.autosync

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoSyncTimelineTimeMapperTest {

    private fun cue(originalStart: Long, originalEnd: Long, start: Long, end: Long) =
        AutoSyncRetimedCue(
            originalStartTimeMs = originalStart,
            originalEndTimeMs = originalEnd,
            startTimeMs = start,
            endTimeMs = end,
        )

    private fun timeline(
        cues: List<AutoSyncRetimedCue>,
        scale: Double = 1.0,
        interceptMs: Double = 0.0,
    ) = AutoSyncTimelineRetimeResult(
        cues = cues,
        groups = emptyList(),
        targetCoverage = 1.0,
        referenceCoverage = 1.0,
        skippedTargetCues = 0,
        skippedReferenceCues = 0,
        longestTargetSkipRun = 0,
        averageGroupCost = 0.0,
        oneToOneGroups = cues.size,
        oneToTwoGroups = 0,
        twoToOneGroups = 0,
        oneToThreeGroups = 0,
        threeToOneGroups = 0,
        twoToTwoGroups = 0,
        confident = true,
        alignmentScale = scale,
        alignmentInterceptMs = interceptMs,
    )

    // Retimed cues that do not follow the whole-film transform, so a boundary hit is distinguishable.
    private val cues = listOf(
        cue(10_000L, 12_000L, 13_100L, 15_200L),
        cue(20_000L, 22_000L, 23_300L, 25_400L),
        cue(30_000L, 32_000L, 33_500L, 35_600L),
    )

    @Test
    fun `a time on a cue start maps to that cue's retimed start`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        assertEquals(23_300L, mapper.mapStartMs(20_000L))
        assertEquals(1, mapper.boundaryMapped)
        assertEquals(0, mapper.affineFallback)
    }

    @Test
    fun `a time on a cue end maps to that cue's retimed end`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        assertEquals(35_600L, mapper.mapEndMs(32_000L))
    }

    @Test
    fun `starts and ends are matched against their own boundaries`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        // 12 000 is a cue end but no cue start lies within tolerance, so the start mapping falls back.
        assertEquals(15_000L, mapper.mapStartMs(12_000L))
        assertEquals(15_200L, mapper.mapEndMs(12_000L))
    }

    @Test
    fun `a nearby boundary within half a second is snapped to`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        assertEquals(23_300L, mapper.mapStartMs(20_500L))
        assertEquals(23_300L, mapper.mapStartMs(19_500L))
    }

    @Test
    fun `a time more than half a second from every boundary uses the whole-film transform`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, scale = 1.001, interceptMs = 3_000.0))
        assertEquals(28_025L, mapper.mapStartMs(25_000L))
        assertEquals(20_017L, mapper.mapStartMs(17_000L))
        assertEquals(0, mapper.boundaryMapped)
        assertEquals(2, mapper.affineFallback)
    }

    @Test
    fun `the closest of several nearby boundaries wins`() {
        val close = listOf(
            cue(10_000L, 10_100L, 1L, 2L),
            cue(10_300L, 10_400L, 3L, 4L),
            cue(10_600L, 10_700L, 5L, 6L),
        )
        val mapper = AutoSyncTimelineTimeMapper(timeline(close))
        assertEquals(3L, mapper.mapStartMs(10_350L))
        assertEquals(5L, mapper.mapStartMs(10_500L))
    }

    @Test
    fun `unsorted cues are matched correctly`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues.reversed(), interceptMs = 3_000.0))
        assertEquals(13_100L, mapper.mapStartMs(10_000L))
        assertEquals(33_500L, mapper.mapStartMs(30_000L))
    }

    @Test
    fun `times before the first and after the last cue fall back to the transform`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        assertEquals(4_000L, mapper.mapStartMs(1_000L))
        assertEquals(103_000L, mapper.mapEndMs(100_000L))
    }

    @Test
    fun `an empty timeline always uses the transform`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(emptyList(), scale = 0.5, interceptMs = 100.0))
        assertEquals(600L, mapper.mapStartMs(1_000L))
        assertEquals(600L, mapper.mapEndMs(1_000L))
        assertEquals(2, mapper.affineFallback)
    }

    @Test
    fun `mapped times are never negative`() {
        val negative = listOf(cue(1_000L, 2_000L, -500L, 400L))
        val mapper = AutoSyncTimelineTimeMapper(timeline(negative, interceptMs = -5_000.0))
        assertEquals(0L, mapper.mapStartMs(1_000L))
        assertEquals(0L, mapper.mapStartMs(3_000L))
    }

    @Test
    fun `counters accumulate across both directions`() {
        val mapper = AutoSyncTimelineTimeMapper(timeline(cues, interceptMs = 3_000.0))
        mapper.mapStartMs(10_000L)
        mapper.mapEndMs(22_000L)
        mapper.mapStartMs(50_000L)
        assertEquals(2, mapper.boundaryMapped)
        assertEquals(1, mapper.affineFallback)
    }
}
