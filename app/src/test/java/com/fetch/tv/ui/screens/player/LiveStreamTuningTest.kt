package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveStreamTuningTest {
    @Test
    fun `falling behind the live window recovers up to the budget`() {
        val code = PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        for (attempts in 0 until LiveStreamTuning.MAX_BEHIND_LIVE_WINDOW_RECOVERIES) {
            assertTrue(LiveStreamTuning.recoversBehindLiveWindow(code, attempts))
        }
        assertFalse(LiveStreamTuning.recoversBehindLiveWindow(code, LiveStreamTuning.MAX_BEHIND_LIVE_WINDOW_RECOVERIES))
    }

    @Test
    fun `other errors are left to the rest of the chain`() {
        assertFalse(LiveStreamTuning.recoversBehindLiveWindow(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, 0))
        assertFalse(LiveStreamTuning.recoversBehindLiveWindow(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, 0))
    }

    @Test
    fun `live configuration lets the manifest pick the offset and nudges speed by a few percent`() {
        val config = LiveStreamTuning.liveConfiguration()
        assertEquals(C.TIME_UNSET, config.targetOffsetMs)
        assertEquals(0.97f, config.minPlaybackSpeed, 0.0001f)
        assertEquals(1.03f, config.maxPlaybackSpeed, 0.0001f)
    }

    @Test
    fun `a live stream that ends is reopened a few times with a growing wait`() {
        assertEquals(true, LiveStreamTuning.reconnectsLiveStream(0))
        assertEquals(true, LiveStreamTuning.reconnectsLiveStream(LiveStreamTuning.MAX_LIVE_RECONNECTS - 1))
        assertEquals(false, LiveStreamTuning.reconnectsLiveStream(LiveStreamTuning.MAX_LIVE_RECONNECTS))
        assertEquals(listOf(1_000L, 2_000L, 4_000L), (0..2).map(LiveStreamTuning::liveReconnectDelayMs))
    }

    @Test
    fun `a network or server hiccup reconnects a live channel, a dead link does not`() {
        fun transient(code: Int, status: Int? = null) = LiveStreamTuning.isTransientLiveError(code, status)
        assertTrue(transient(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(transient(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(transient(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertTrue(transient(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 500))
        assertTrue(transient(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503))
        assertFalse(transient(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403))
        assertFalse(transient(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404))
        assertFalse(transient(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertFalse(transient(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
        assertFalse(transient(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED))
        assertFalse(transient(PlaybackException.ERROR_CODE_DECODING_FAILED))
    }
}
