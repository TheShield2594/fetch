package com.fetch.desktop.player

import com.fetch.desktop.data.PlayerSettings
import com.fetch.desktop.player.autosync.Cue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleLineSyncTest {
    private val cues = (0 until 40).map { Cue(startMs = it * 5_000L, endMs = it * 5_000L + 2_000L, text = "line $it") }

    @Test
    fun theDelayPutsTheLineAtThePauseLessTheReaction() {
        // Spoken at 1:00.300, written for 0:55: the subtitles show 5 s later.
        assertEquals(5.0, SubtitleLineSync.delayFor(60_300, 55_000), 0.0001)
        // Written later than spoken: an earlier (negative) delay.
        assertEquals(-4.3, SubtitleLineSync.delayFor(10_000, 14_000), 0.0001)
    }

    @Test
    fun theDelayStaysWithinThreeMinutes() {
        assertEquals(180.0, SubtitleLineSync.delayFor(1_000_000, 0), 0.0001)
        assertEquals(-180.0, SubtitleLineSync.delayFor(0, 1_000_000), 0.0001)
    }

    @Test
    fun theWindowCentresOnTheLineTheSubtitlesAreAtNow() {
        val (lines, nearest) = SubtitleLineSync.window(cues, capturedVideoMs = 100_000, currentDelaySec = 0.0, before = 3, after = 4)
        assertEquals(listOf(85_000L, 90_000L, 95_000L, 100_000L, 105_000L, 110_000L, 115_000L, 120_000L), lines.map { it.startMs })
        assertEquals(100_000L, lines[nearest].startMs)
    }

    @Test
    fun theCurrentDelayIsTakenIntoAccount() {
        // With a +10 s delay, the line on screen at 1:40 is the one written for 1:30.
        val (lines, nearest) = SubtitleLineSync.window(cues, capturedVideoMs = 100_000, currentDelaySec = 10.0, before = 1, after = 1)
        assertEquals(90_000L, lines[nearest].startMs)
    }

    @Test
    fun theWindowStopsAtTheEndsAndSkipsEmptyLines() {
        val withBlank = listOf(Cue(0, 1_000, " "), Cue(3_000, 4_000, "b"), Cue(2_000, 2_500, "a"))
        val (lines, nearest) = SubtitleLineSync.window(withBlank, capturedVideoMs = 0, currentDelaySec = 0.0)
        assertEquals(listOf("a", "b"), lines.map { it.text })
        assertEquals(0, nearest)
        assertTrue(SubtitleLineSync.window(emptyList(), 0, 0.0).first.isEmpty())
    }

    @Test
    fun aLineReadsAsOneRowWithoutTags() {
        assertEquals("Hello there", SubtitleLineSync.lineText(Cue(0, 1, "<i>Hello</i>\\N{\\an8}there")))
        assertEquals("Two lines", SubtitleLineSync.lineText(Cue(0, 1, "Two\nlines")))
    }

    @Test
    fun matchFrameRateResamplesToTheDisplay() {
        assertTrue("--video-sync=display-resample" in MpvArgs.build(PlayerSettings(matchFrameRate = true)))
        assertFalse(MpvArgs.build(PlayerSettings()).any { it.startsWith("--video-sync") })
    }
}
