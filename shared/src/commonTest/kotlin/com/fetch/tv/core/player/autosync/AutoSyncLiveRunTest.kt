package com.fetch.tv.core.player.autosync

import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class AutoSyncLiveRunTest {

    private fun dialogue(seed: Int, count: Int): List<Cue> {
        val random = Random(seed)
        var t = 0L
        return List(count) {
            t += 500 + random.nextLong(5_500)
            val length = 1_000 + random.nextLong(3_000)
            Cue(t, t + length, "line $it").also { t += length }
        }
    }

    private fun candidate(url: String, video: List<Cue>, earlyMs: Long) =
        AutoSyncCandidate(url, "", video.map { Cue(it.startMs - earlyMs, it.endMs - earlyMs, it.text) }.filter { it.startMs >= 0 })

    /** Plays [video] past the run, line by line, until it does something or the video ends. */
    private suspend fun play(run: AutoSyncLiveRun, video: List<Cue>): AutoSyncLiveRun.Step? {
        for (cue in video) {
            var at = cue.startMs
            while (at < cue.endMs) {
                if (run.observe(at, cue.startMs / 1000.0, cue.endMs / 1000.0, cue.text)) run.compare()?.let { return it }
                at += 1_000
            }
        }
        return null
    }

    @Test
    fun `an early subtitle is moved onto the video's own lines`() = runTest {
        val video = dialogue(7, 400)
        for (thorough in listOf(false, true)) {
            val run = AutoSyncLiveRun(candidate("a", video, 2_340), thorough, { emptyList() }, EmptyCoroutineContext)
            val step = assertIs<AutoSyncLiveRun.Step.Apply>(play(run, video))
            assertFalse(step.switched)
            assertTrue(step.map.isConstantShift)
            assertTrue(abs(step.map.offsetMs - 2_340) < 40)
            // It keeps watching for a better timing.
            assertFalse(run.finished)
        }
    }

    @Test
    fun `when the chosen one matches nothing another in the language takes its place`() = runTest {
        val video = dialogue(7, 400)
        val run = AutoSyncLiveRun(candidate("wrong", dialogue(99, 400), 0), true, { listOf(candidate("right", video, -1_500)) }, EmptyCoroutineContext)
        val step = assertIs<AutoSyncLiveRun.Step.Apply>(play(run, video))
        assertTrue(step.switched)
        assertEquals("right", step.candidate.url)
        assertTrue(run.finished)
    }

    @Test
    fun `with nothing that matches it gives up`() = runTest {
        val video = dialogue(7, 400)
        val run = AutoSyncLiveRun(candidate("wrong", dialogue(99, 400), 0), false, { emptyList() }, EmptyCoroutineContext)
        assertIs<AutoSyncLiveRun.Step.Failed>(play(run, video))
        assertTrue(run.finished)
        assertFalse(run.observe(0, 1.0, 2.0, "x"))
    }
}
