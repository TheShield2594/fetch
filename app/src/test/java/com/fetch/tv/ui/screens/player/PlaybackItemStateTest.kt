package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackItemStateTest {

    private fun item() = PlaybackItemState(PlaybackItemKey("tt1:1:1", 1, 1), generation = 1L, parent = null)

    @Test
    fun retryOfTheSameStream_keepsItsBudget() {
        val item = item()
        item.attemptFor("https://a").timeoutRecoveryAttempts = 2
        item.attemptFor("https://a").hasRetriedAfter416 = true
        assertEquals(2, item.attemptFor("https://a").timeoutRecoveryAttempts)
        assertTrue(item.attemptFor("https://a").hasRetriedAfter416)
    }

    @Test
    fun anotherStream_getsAFreshBudget() {
        val item = item()
        val first = item.attemptFor("https://a")
        first.timeoutRecoveryAttempts = 2
        val second = item.attemptFor("https://b")
        assertNotSame(first, second)
        assertEquals(0, second.timeoutRecoveryAttempts)
    }

    @Test
    fun resetAttempt_refillsTheSameStream() {
        val item = item()
        item.attemptFor("https://a").hasRetriedAfterUnexpectedNpe = true
        item.resetAttempt()
        assertFalse(item.attemptFor("https://a").hasRetriedAfterUnexpectedNpe)
        assertSame(item.attempt, item.attemptFor("https://a"))
    }

    @Test
    fun completionFlags_startClear_andCancelEndsTheItemsWork() {
        val item = item()
        assertFalse(item.hasMarkedCompleted)
        assertFalse(item.completionIsFinal)
        item.cancel()
        assertTrue(item.job.isCancelled)
    }

    @Test
    fun `a re-init of the same stream of the same item keeps the user's pause`() {
        val key = PlayerInitKey(itemGeneration = 3, streamUrl = "https://a/1.mkv")
        assertTrue(key.keepsUserPause(previous = key.copy(), userPausedManually = true))
        // Not paused: nothing to keep.
        assertFalse(key.keepsUserPause(previous = key.copy(), userPausedManually = false))
        // Another stream, another item, or the first build: it plays.
        assertFalse(key.keepsUserPause(previous = key.copy(streamUrl = "https://a/2.mkv"), userPausedManually = true))
        assertFalse(key.keepsUserPause(previous = key.copy(itemGeneration = 2), userPausedManually = true))
        assertFalse(key.keepsUserPause(previous = null, userPausedManually = true))
    }

    @Test
    fun `each build of the player starts from a clean attempt`() {
        val attempt = PlayerInitAttempt()
        assertFalse(attempt.safeAudioModeActive)
        assertFalse(attempt.hasVideoTrack)
        assertEquals(-1, attempt.videoTrackBitrate)
        assertEquals(androidx.media3.common.C.FORMAT_UNSUPPORTED_TYPE, attempt.videoTrackBestSupport)
    }
}
