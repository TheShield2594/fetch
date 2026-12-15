package com.fetch.desktop.player.mpris

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.domain.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the desktop's "now playing" shows and does (#762). */
class MprisModelTest {

    private val episode = Video(
        id = "tt0903747:1:2", title = "Cat's in the Bag", released = null, thumbnail = "https://img/still.jpg",
        season = 1, episode = 2, overview = null
    )
    private val show = PlaybackTarget("tt0903747", "series", "Breaking Bad", "https://img/poster.jpg", "https://img/back.jpg", null, episode)
    private val movie = PlaybackTarget("tt0133093", "movie", "The Matrix", null, "https://img/back.jpg", null, null)

    @Test
    fun `playback status follows pause and buffering, and Stopped with nothing loaded`() {
        val now = NowPlaying("a", "A")
        assertEquals("Playing", MprisModel.playbackStatus(now))
        assertEquals("Paused", MprisModel.playbackStatus(now.copy(paused = true)))
        assertEquals("Paused", MprisModel.playbackStatus(now.copy(buffering = true)))
        assertEquals("Stopped", MprisModel.playbackStatus(null))
    }

    @Test
    fun `an episode is its tag and title by the show, with the poster`() {
        val now = MprisModel.nowPlaying("k", show, "label", 2880.0, paused = false, canGoNext = true)
        assertEquals("S1 E2 · Cat's in the Bag", now.title)
        assertEquals("Breaking Bad", now.artist)
        assertEquals("Breaking Bad", now.album)
        assertEquals("https://img/poster.jpg", now.artUrl)
        assertTrue(now.canGoNext)
    }

    @Test
    fun `a movie is its name, with the backdrop when there's no poster`() {
        val now = MprisModel.nowPlaying("k", movie, "The Matrix · 1080p", 8160.0, paused = false)
        assertEquals("The Matrix", now.title)
        assertNull(now.artist)
        assertEquals("https://img/back.jpg", now.artUrl)
    }

    @Test
    fun `without a target it's the label`() {
        val now = MprisModel.nowPlaying("k", null, "Trailer (trailer)", 120.0, paused = false)
        assertEquals("Trailer (trailer)", now.title)
        assertNull(now.artUrl)
    }

    @Test
    fun `metadata carries the track id, length in microseconds, title, artist list, album and art`() {
        val now = NowPlaying("tt1:1:2#3", "Pilot", artist = "Show", album = "Show", artUrl = "https://img/p.jpg", durationSec = 1.5)
        val metadata = MprisModel.metadata(now)
        assertEquals(MprisModel.trackId("tt1:1:2#3"), metadata["mpris:trackid"])
        assertEquals(1_500_000L, metadata["mpris:length"])
        assertEquals("Pilot", metadata["xesam:title"])
        assertEquals(listOf("Show"), metadata["xesam:artist"])
        assertEquals("Show", metadata["xesam:album"])
        assertEquals("https://img/p.jpg", metadata["mpris:artUrl"])
    }

    @Test
    fun `metadata leaves out an unknown length, a blank artist and art that isn't a link`() {
        val metadata = MprisModel.metadata(NowPlaying("k", "T", artist = " ", artUrl = "data:image/png;base64,xx"))
        assertFalse("mpris:length" in metadata)
        assertFalse("xesam:artist" in metadata)
        assertFalse("mpris:artUrl" in metadata)
        assertTrue(MprisModel.metadata(null).isEmpty())
    }

    @Test
    fun `track ids are valid object paths, and different keys never share one`() {
        val path = MprisModel.trackId("tt0903747:1:2#1")
        assertTrue(path, Regex("^(/[A-Za-z0-9_]+)+$").matches(path))
        assertNotEquals(MprisModel.trackId("a:b"), MprisModel.trackId("a_b"))
        assertNotEquals(MprisModel.trackId("a b"), MprisModel.trackId("a_b"))
        assertTrue(Regex("^(/[A-Za-z0-9_]+)+$").matches(MprisModel.trackId("")))
        assertTrue(Regex("^(/[A-Za-z0-9_]+)+$").matches(MprisModel.trackId("Ünïcode · ü")))
    }

    @Test
    fun `can seek only with a known length, and next only with a next episode`() {
        val props = MprisModel.playerProperties(NowPlaying("k", "T", durationSec = 0.0))
        assertEquals(false, props["CanSeek"])
        assertEquals(false, props["CanGoNext"])
        assertEquals(true, MprisModel.playerProperties(NowPlaying("k", "T", durationSec = 10.0))["CanSeek"])
        val idle = MprisModel.playerProperties(null)
        assertEquals(false, idle["CanPlay"])
        assertEquals("Stopped", idle["PlaybackStatus"])
        assertFalse("Position is read, not sent", "Position" in idle)
    }

    @Test
    fun `volume is mpv's percent over 100 and rate falls back to 1`() {
        assertEquals(1.3, MprisModel.playerProperties(NowPlaying("k", "T", volume = 1.3))["Volume"])
        assertEquals(1.0, MprisModel.playerProperties(NowPlaying("k", "T", rate = 0.0))["Rate"])
    }

    @Test
    fun `root properties name Fetch and its launcher`() {
        val root = MprisModel.rootProperties()
        assertEquals("Fetch", root["Identity"])
        assertEquals("fetch", root["DesktopEntry"])
        assertEquals(false, root["CanQuit"])
        assertEquals(true, root["CanRaise"])
    }

    @Test
    fun `changed keeps only what differs`() {
        val before = MprisModel.playerProperties(NowPlaying("k", "T", durationSec = 10.0))
        val after = MprisModel.playerProperties(NowPlaying("k", "T", durationSec = 10.0, paused = true))
        assertEquals(mapOf("PlaybackStatus" to "Paused"), MprisModel.changed(before, after))
        assertEquals(after, MprisModel.changed(emptyMap(), after))
    }

    @Test
    fun `set position needs the current track and a position within it`() {
        val now = NowPlaying("k", "T", durationSec = 100.0)
        val id = MprisModel.trackId("k")
        assertEquals(30.0, MprisModel.setPositionTarget(id, now, 30_000_000)!!, 0.0)
        assertNull(MprisModel.setPositionTarget(MprisModel.trackId("other"), now, 30_000_000))
        assertNull(MprisModel.setPositionTarget(id, now, -1))
        assertNull(MprisModel.setPositionTarget(id, now, 101_000_000))
        assertNull(MprisModel.setPositionTarget(id, null, 0))
    }

    @Test
    fun `a seek asked over the bus is reported once it lands, however small, or after a timeout`() {
        // Paused at 10 s, asked for 11 s: not yet while the player is still at 10.
        assertFalse(MprisModel.askedSeekDue(10.0, 11.0, 10.0, elapsedMs = 400, playing = false, rate = 1.0))
        assertTrue(MprisModel.askedSeekDue(10.0, 11.0, 11.0, elapsedMs = 900, playing = false, rate = 1.0))
        // A 0.2 s seek: the old position is within tolerance of the target but hasn't moved.
        assertFalse(MprisModel.askedSeekDue(10.0, 10.2, 10.0, elapsedMs = 400, playing = false, rate = 1.0))
        assertTrue(MprisModel.askedSeekDue(10.0, 10.2, 10.2, elapsedMs = 900, playing = false, rate = 1.0))
        // Without a sample when it was asked, only the timeout reports it, until the first
        // sample becomes its start: then 10.0 → 10.05 waits for the move, however small.
        assertFalse(MprisModel.askedSeekDue(null, 10.05, 10.0, elapsedMs = 400, playing = false, rate = 1.0))
        assertFalse(MprisModel.askedSeekDue(null, 10.2, 10.2, elapsedMs = 400, playing = false, rate = 1.0))
        assertTrue(MprisModel.askedSeekDue(null, 10.2, 10.0, elapsedMs = 3_000, playing = false, rate = 1.0))
        val from = MprisModel.startFromSample(10.0, elapsedMs = 400, playing = false, rate = 1.0)
        assertEquals(10.0, from, 0.0)
        assertFalse(MprisModel.askedSeekDue(from, 10.05, 10.0, elapsedMs = 900, playing = false, rate = 1.0))
        assertTrue(MprisModel.askedSeekDue(from, 10.05, 10.05, elapsedMs = 1_400, playing = false, rate = 1.0))
        // Playing, the sample is back-dated by what played since the seek was asked.
        assertEquals(40.0, MprisModel.startFromSample(41.0, elapsedMs = 1_000, playing = true, rate = 1.0), 1e-9)
        // Playing on from the target since it was asked.
        assertTrue(MprisModel.askedSeekDue(10.0, 30.0, 31.1, elapsedMs = 1_000, playing = true, rate = 1.0))
        assertFalse(MprisModel.askedSeekDue(10.0, 30.0, 11.0, elapsedMs = 1_000, playing = true, rate = 1.0))
        // No known target (a relative seek with no position): only the timeout reports it.
        assertFalse(MprisModel.askedSeekDue(null, Double.NaN, 5.0, elapsedMs = 1_000, playing = false, rate = 1.0))
        // A seek that never lands is reported where the player is, after the timeout.
        assertTrue(MprisModel.askedSeekDue(10.0, 30.0, 120.0, elapsedMs = 3_000, playing = true, rate = 1.0))
    }

    @Test
    fun `seek and set position do nothing when CanSeek is false`() {
        val id = MprisModel.trackId("k")
        val unknownLength = NowPlaying("k", "T", durationSec = 0.0)
        val live = NowPlaying("k", "T", durationSec = 100.0, canSeek = false)
        listOf(null, unknownLength, live).forEach { now ->
            assertEquals(false, MprisModel.playerProperties(now)["CanSeek"])
            assertEquals(false, MprisModel.canSeek(now))
        }
        assertNull(MprisModel.setPositionTarget(id, unknownLength, 30_000_000))
        assertNull(MprisModel.setPositionTarget(id, live, 30_000_000))
        assertEquals(true, MprisModel.canSeek(NowPlaying("k", "T", durationSec = 100.0)))
    }

    @Test
    fun `a seek is a jump the playing time doesn't explain`() {
        assertFalse(MprisModel.isSeek(10.0, 11.0, 1_000, playing = true, rate = 1.0))
        assertFalse(MprisModel.isSeek(10.0, 12.0, 1_000, playing = true, rate = 2.0))
        assertTrue(MprisModel.isSeek(10.0, 40.0, 1_000, playing = true, rate = 1.0))
        assertTrue("back", MprisModel.isSeek(40.0, 10.0, 1_000, playing = true, rate = 1.0))
        assertTrue("moved while paused", MprisModel.isSeek(10.0, 12.0, 1_000, playing = false, rate = 1.0))
        assertFalse(MprisModel.isSeek(10.0, 10.0, 1_000, playing = false, rate = 1.0))
    }

    @Test
    fun `micros never goes negative`() {
        assertEquals(0L, MprisModel.micros(-3.0))
        assertEquals(0L, MprisModel.micros(Double.NaN))
        assertEquals(2_500_000L, MprisModel.micros(2.5))
    }
}
