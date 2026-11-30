package com.fetch.desktop.player

import com.fetch.desktop.player.PlaybackWatchdog.Sample
import com.fetch.desktop.player.PlaybackWatchdog.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {

    // --- Error mapping ---

    @Test
    fun `HTTP statuses map as on TV`() {
        assertEquals(PlaybackErrorKind.LINK_EXPIRED, PlaybackErrors.kindForHttpStatus(401))
        assertEquals(PlaybackErrorKind.LINK_EXPIRED, PlaybackErrors.kindForHttpStatus(410))
        assertEquals(PlaybackErrorKind.LINK_REMOVED, PlaybackErrors.kindForHttpStatus(404))
        assertEquals(PlaybackErrorKind.RATE_LIMITED, PlaybackErrors.kindForHttpStatus(429))
        assertEquals(PlaybackErrorKind.SERVER_UNAVAILABLE, PlaybackErrors.kindForHttpStatus(503))
        assertEquals(PlaybackErrorKind.ACCESS_BLOCKED, PlaybackErrors.kindForHttpStatus(403))
        assertNull(PlaybackErrors.kindForHttpStatus(200))
    }

    @Test
    fun `the log's HTTP status beats mpv's loading failed`() {
        val hints = MpvLogHints.parse("http: HTTP error 404 Not Found")
        assertEquals(404, hints.httpStatus)
        assertEquals(PlaybackErrorKind.LINK_REMOVED, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_LOADING_FAILED, hints))
        assertEquals(403, MpvLogHints.parse("Server returned 403 Forbidden (access denied)").httpStatus)
        assertEquals(403, MpvLogHints.parse("tcp: Failed to open: 403 Forbidden").httpStatus)
    }

    @Test
    fun `mpv error codes without a status`() {
        assertEquals(PlaybackErrorKind.SERVER_UNAVAILABLE, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_LOADING_FAILED))
        assertEquals(PlaybackErrorKind.NOT_A_VIDEO, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_UNKNOWN_FORMAT))
        assertEquals(PlaybackErrorKind.UNSUPPORTED_FORMAT, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_NOTHING_TO_PLAY))
        assertEquals(PlaybackErrorKind.UNSUPPORTED_FORMAT, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_UNSUPPORTED))
        assertEquals(PlaybackErrorKind.AUDIO_FAILED, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_AO_INIT_FAILED))
        assertEquals(PlaybackErrorKind.DECODER_FAILED, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_VO_INIT_FAILED))
        assertEquals(PlaybackErrorKind.GENERIC, PlaybackErrors.kindFor(-20))
    }

    @Test
    fun `a refused or timed-out connection says so`() {
        val refused = MpvLogHints.parse("tcp: Connection to tcp://example:443 failed: Connection refused")
        assertTrue(refused.network)
        assertEquals(PlaybackErrorKind.NETWORK, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_LOADING_FAILED, refused))
        val timeout = MpvLogHints.parse("Connection timed out")
        assertEquals(PlaybackErrorKind.TIMEOUT, PlaybackErrors.kindFor(PlaybackErrors.MPV_ERROR_LOADING_FAILED, refused.merge(timeout)))
        assertTrue(MpvLogHints.parse("Opening done: file.mkv").isEmpty)
    }

    @Test
    fun `hints merge over a load, the latest status winning`() {
        val merged = MpvLogHints(httpStatus = 403).merge(MpvLogHints(network = true)).merge(MpvLogHints(httpStatus = 404))
        assertEquals(404, merged.httpStatus)
        assertTrue(merged.network)
    }

    @Test
    fun `the failure leads with plain words and keeps mpv's in the detail`() {
        val f = PlaybackErrors.forEndFile("https://cdn.example/a.mkv", PlaybackErrors.MPV_ERROR_LOADING_FAILED, "loading failed", MpvLogHints(httpStatus = 410)) { true }
        assertEquals(PlaybackErrorKind.LINK_EXPIRED, f.kind)
        assertEquals("This link has expired.", f.headline)
        assertEquals("Choose another source.", f.advice)
        assertEquals("loading failed · HTTP 410", f.detail)
    }

    @Test
    fun `an end well short of the length is a dropped connection`() {
        assertTrue(PlaybackErrors.isEarlyEof(600.0, 2_400.0, started = true))
        assertFalse(PlaybackErrors.isEarlyEof(2_390.0, 2_400.0, started = true))
        // Never started, or live (no length): not an early end.
        assertFalse(PlaybackErrors.isEarlyEof(600.0, 2_400.0, started = false))
        assertFalse(PlaybackErrors.isEarlyEof(600.0, 0.0, started = true))
        assertFalse(PlaybackErrors.isEarlyEof(-1.0, 2_400.0, started = true))
    }

    // --- Watchdogs ---

    private fun watchdog() = PlaybackWatchdog().apply { reset(0) }

    private fun PlaybackWatchdog.run(fromMs: Long, toMs: Long, sample: (Long) -> Sample): Verdict {
        var t = fromMs
        while (t <= toMs) {
            val v = step(sample(t))
            if (v != Verdict.OK) return v
            t += PlaybackWatchdog.POLL_INTERVAL_MS
        }
        return Verdict.OK
    }

    @Test
    fun `a file that never opens gives up after the open timeout`() {
        val w = watchdog()
        val sample = { t: Long -> Sample(t, started = false, pausedForCache = false, userPaused = false, cacheSec = null) }
        assertEquals(Verdict.OK, w.run(0, 59_500, sample))
        assertEquals(Verdict.NEVER_STARTED, w.step(sample(60_000)))
    }

    @Test
    fun `an open file with no cache growth and no first frame gives up after the stall timeout`() {
        val w = watchdog()
        val sample = { t: Long -> Sample(t, started = false, pausedForCache = true, userPaused = false, cacheSec = 0.0) }
        assertEquals(Verdict.OK, w.run(0, 19_500, sample))
        assertEquals(Verdict.NEVER_STARTED, w.step(sample(20_000)))
    }

    @Test
    fun `a slow but growing first frame is waited on`() {
        val w = watchdog()
        // One second of cache every second, never starting, for 29 s: still waiting.
        val sample = { t: Long -> Sample(t, started = false, pausedForCache = true, userPaused = false, cacheSec = t / 1000.0) }
        assertEquals(Verdict.OK, w.run(0, 29_500, sample))
    }

    @Test
    fun `mid-file a cache wait with nothing arriving is a stall`() {
        val w = watchdog()
        val sample = { t: Long -> Sample(t, started = true, pausedForCache = true, userPaused = false, cacheSec = 1.0) }
        assertEquals(Verdict.OK, w.run(0, 19_500, sample))
        assertEquals(Verdict.STALLED, w.step(sample(20_000)))
        // Once fired, it stays quiet until the next file.
        assertEquals(Verdict.OK, w.step(sample(40_000)))
        w.reset(50_000)
        assertEquals(Verdict.OK, w.step(sample(50_000)))
    }

    @Test
    fun `growth, playing, or a pause of the viewer's own reset the stall`() {
        val w = watchdog()
        val stalled = { t: Long -> Sample(t, started = true, pausedForCache = true, userPaused = false, cacheSec = 1.0) }
        assertEquals(Verdict.OK, w.run(0, 15_000, stalled))
        assertEquals(Verdict.OK, w.step(Sample(15_500, started = true, pausedForCache = false, userPaused = false, cacheSec = 1.0)))
        assertEquals(Verdict.OK, w.run(16_000, 35_000, stalled))
        assertEquals(Verdict.OK, w.step(Sample(35_500, started = true, pausedForCache = true, userPaused = false, cacheSec = 5.0)))
        assertEquals(Verdict.OK, w.run(36_000, 55_000, { t -> stalled(t).copy(cacheSec = 5.0) }))
        val paused = { t: Long -> Sample(t, started = true, pausedForCache = true, userPaused = true, cacheSec = 5.0) }
        assertEquals(Verdict.OK, w.run(55_500, 120_000, paused))
    }

    @Test
    fun `an error already up turns the watchdog off`() {
        val w = watchdog()
        val sample = { t: Long -> Sample(t, started = true, pausedForCache = true, userPaused = false, cacheSec = 1.0, failed = true) }
        assertEquals(Verdict.OK, w.run(0, 60_000, sample))
    }
}
