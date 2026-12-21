package com.fetch.tv.ui.screens.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SubtitleLineSyncTest {
    private fun cue(startSeconds: Int) = SubtitleSyncCue(startSeconds * 1000L, startSeconds * 1000L + 1500, "Line $startSeconds")

    @Test
    fun theLinePickedSetsTheDelayLessTheReactionTime() {
        // Heard at 10:00, the line starts at 9:58 in the file: shown 1.7 s later.
        assertEquals(1_700, SubtitleLineSync.delayForLine(captureMs = 600_000, cueStartTimeMs = 598_000))
        // A line the file has later than it's heard: shown earlier.
        assertEquals(-5_300, SubtitleLineSync.delayForLine(captureMs = 600_000, cueStartTimeMs = 605_000))
    }

    @Test
    fun theDelayStaysWithinThreeMinutes() {
        assertEquals(180_000, SubtitleLineSync.delayForLine(captureMs = 3_600_000, cueStartTimeMs = 0))
        assertEquals(-180_000, SubtitleLineSync.delayForLine(captureMs = 0, cueStartTimeMs = 3_600_000))
    }

    @Test
    fun theListCentresWhereTheFileWasWithTheCurrentDelay() {
        assertEquals(598_000L, SubtitleLineSync.anchorMs(captureMs = 600_000, currentDelayMs = 2_000))
        assertEquals(0L, SubtitleLineSync.anchorMs(captureMs = 1_000, currentDelayMs = 5_000))
    }

    @Test
    fun linesWithinThreeMinutesOfTheMomentAreListed() {
        val cues = (0..1000 step 10).map(::cue).shuffled()
        val visible = selectAutoSyncVisibleCues(cues, anchorTimeMs = 500_000)
        assertTrue(visible.all { it.startTimeMs in 320_000L..680_000L })
        assertEquals(visible.sortedBy { it.startTimeMs }, visible)
        // 37 lines in the window, fewer than the 90 shown at most.
        assertEquals(37, visible.size)
    }

    @Test
    fun aCrowdedWindowIsCutAroundTheMoment() {
        val cues = (0..3600).map(::cue)
        val visible = selectAutoSyncVisibleCues(cues, anchorTimeMs = 1_000_000)
        assertEquals(90, visible.size)
        assertTrue(visible.first().startTimeMs < 1_000_000 && visible.last().startTimeMs > 1_000_000)
    }

    @Test
    fun withNothingInTheWindowTheNearestLinesAreListed() {
        val cues = listOf(cue(10), cue(20), cue(2000))
        assertEquals(cues, selectAutoSyncVisibleCues(cues, anchorTimeMs = 900_000))
    }
}
