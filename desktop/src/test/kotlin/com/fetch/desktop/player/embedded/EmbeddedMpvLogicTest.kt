package com.fetch.desktop.player.embedded

import com.fetch.desktop.player.AudioExtras
import com.fetch.desktop.player.YtDlp
import com.fetch.tv.core.player.MpvAudioDynamicsFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The built-in player's decisions that need no libmpv. */
class EmbeddedMpvLogicTest {

    @Test
    fun `only the latest load's entry ends its follow`() {
        // Entry 7 replaced before it started: its end doesn't end entry 8's follow.
        assertFalse(EmbeddedMpv.isCurrentEnd(currentEntry = 8, endedEntry = 7, awaitingStart = false))
        assertTrue(EmbeddedMpv.isCurrentEnd(currentEntry = 8, endedEntry = 8, awaitingStart = true))
        // No entry ids (an old libmpv): the start flag decides, as before.
        assertFalse(EmbeddedMpv.isCurrentEnd(currentEntry = 0, endedEntry = 0, awaitingStart = true))
        assertTrue(EmbeddedMpv.isCurrentEnd(currentEntry = 0, endedEntry = 0, awaitingStart = false))
        assertTrue(EmbeddedMpv.isCurrentEnd(currentEntry = 8, endedEntry = null, awaitingStart = false))
    }

    @Test
    fun `only the latest load's entry starting counts as its start`() {
        // Entry 7's start, handled after the load that made entry 8, isn't entry 8's (#915).
        assertFalse(EmbeddedMpv.isStartOfLoad(currentEntry = 8, startedEntry = 7))
        assertTrue(EmbeddedMpv.isStartOfLoad(currentEntry = 8, startedEntry = 8))
        // No entry ids (an old libmpv): any start counts, as for isCurrentEnd.
        assertTrue(EmbeddedMpv.isStartOfLoad(currentEntry = 0, startedEntry = 7))
        assertTrue(EmbeddedMpv.isStartOfLoad(currentEntry = 8, startedEntry = 0))
    }

    @Test
    fun `frames fit the view, and a cap keeps their shape`() {
        // Software: the video's size, never above it.
        assertEquals(1280 to 720, EmbeddedMpv.frameSize(1920 to 1080, 1280, 720, wholeView = false, cap = null))
        assertEquals(960 to 540, EmbeddedMpv.frameSize(960 to 1080, 1920, 1080, wholeView = false, cap = null))
        assertNull(EmbeddedMpv.frameSize(1920 to 1080, 0, 0, wholeView = false, cap = null))
        // GPU: the whole view, here a 4K one under a background video's 1080p cap.
        assertEquals(3840 to 2160, EmbeddedMpv.frameSize(3840 to 2160, 0, 0, wholeView = true, cap = null))
        assertEquals(1920 to 1080, EmbeddedMpv.frameSize(3840 to 2160, 0, 0, wholeView = true, cap = 1920 to 1080))
        assertEquals(1920 to 400, EmbeddedMpv.frameSize(3840 to 800, 0, 0, wholeView = true, cap = 1920 to 1080))
        // Smaller than the cap: unchanged, and always even.
        assertEquals(1000 to 500, EmbeddedMpv.frameSize(1001 to 501, 0, 0, wholeView = true, cap = 1920 to 1080))
    }

    @Test
    fun `options are read as mpv's command line reads them (#761)`() {
        assertEquals("alang" to "en,eng", EmbeddedMpv.parseOption("--alang=en,eng"))
        assertEquals("fs" to "yes", EmbeddedMpv.parseOption("--fs"))
        // There is no "no-audio" property: it is audio=no.
        assertEquals("audio" to "no", EmbeddedMpv.parseOption("--no-audio"))
        assertEquals("sub-ass" to "no", EmbeddedMpv.parseOption("--no-sub-ass"))
        // A value wins over the prefix, and a value may hold "=" itself.
        assertEquals("no-such" to "1", EmbeddedMpv.parseOption("--no-such=1"))
        assertEquals("af" to "lavfi=[volume=3dB]", EmbeddedMpv.parseOption("--af=lavfi=[volume=3dB]"))
    }

    @Test
    fun `an audio-only file has no picture to wait for`() {
        val audio = """[{"id":1,"type":"audio","codec":"aac"},{"id":1,"type":"sub"}]"""
        val video = """[{"id":1,"type":"video","codec":"h264"},{"id":1,"type":"audio"}]"""
        assertFalse(EmbeddedMpv.hasVideoTrack(audio))
        assertTrue(EmbeddedMpv.hasVideoTrack(video))
        assertFalse(EmbeddedMpv.hasVideoTrack(null))
        assertFalse(EmbeddedMpv.hasVideoTrack("not json"))
    }

    @Test
    fun `the volume property pins to unity only while the dynamics entry carries the above-100% part (#967)`() {
        // No entry, or a volume at or below 100%: the property is the requested volume.
        assertFalse(EmbeddedMpv.volumePinned(null, 150.0))
        assertFalse(EmbeddedMpv.volumePinned(null, 100.0))
        val boost = MpvAudioDynamicsFilter.graph(6, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB)!!
        assertFalse(EmbeddedMpv.volumePinned(boost, 100.0))
        // An entry carrying a boost carries the above-100% part too.
        assertTrue(EmbeddedMpv.volumePinned(boost, 150.0))
        // Past 100% alone makes an entry exist, so 200% cannot clip either.
        val fold = MpvAudioDynamicsFilter.graph(0, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB, volumePercent = 200.0)!!
        assertTrue(EmbeddedMpv.volumePinned(fold, 200.0))
        // Below 100% and no boost, nothing applies: the volume is mpv's own property.
        assertNull(MpvAudioDynamicsFilter.graph(0, nightMode = false, maxDb = AudioExtras.BOOST_MAX_DB, volumePercent = 90.0))
    }

    @Test
    fun `a YouTube page without yt-dlp says what to install`() {
        val yt = "https://www.youtube.com/watch?v=abc"
        val failed = com.fetch.desktop.player.PlaybackErrors.MPV_ERROR_LOADING_FAILED
        assertEquals(YtDlp.MISSING_MESSAGE, com.fetch.desktop.player.PlaybackErrors.forEndFile(yt, failed, "loading failed") { false }.headline)
        val withYtDlp = com.fetch.desktop.player.PlaybackErrors.forEndFile(yt, failed, "loading failed") { true }
        assertEquals(com.fetch.desktop.player.PlaybackErrorKind.SERVER_UNAVAILABLE, withYtDlp.kind)
        assertEquals("loading failed", withYtDlp.detail)
        assertEquals(
            com.fetch.desktop.player.PlaybackErrorKind.SERVER_UNAVAILABLE,
            com.fetch.desktop.player.PlaybackErrors.forEndFile("https://cdn.example/a.mkv", failed, "loading failed") { false }.kind
        )
    }

    @Test
    fun `LC_NUMERIC is glibc's 1 only on Linux`() {
        assertEquals(1, LibC.lcNumeric(linux = true))
        assertEquals(4, LibC.lcNumeric(linux = false))
    }
}
