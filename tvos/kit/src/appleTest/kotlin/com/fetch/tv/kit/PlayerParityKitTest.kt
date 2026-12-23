package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.SourcedSubtitle
import com.fetch.tv.core.player.autosync.AutoSyncCandidate
import com.fetch.tv.core.player.autosync.Cue
import com.fetch.tv.core.player.autosync.CueParser
import com.fetch.tv.core.player.autosync.TimeMap
import com.fetch.tv.data.history.DevicePosition
import com.fetch.tv.data.history.DevicePositions
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.website.device.DeviceAccount
import com.fetch.tv.data.website.device.DeviceProfile
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Resume from where?" and Auto Sync on the Apple TV (#1716). */
class PlayerParityKitTest {
    private val hour = 3_600_000L

    private fun kit(source: String?): FetchKit {
        val files = MemoryFiles()
        val folder = DeviceProfile.folderOf(1)
        val entry = ProgressEntry("tt1", "movie", "One", videoId = "tt1", positionMs = hour, durationMs = 2 * hour, lastWatched = 200, source = source)
        files.write(folder + DeviceAccount.PROGRESS, Json.encodeToString(ProgressFile.serializer(), ProgressFile(entries = listOf(entry))))
        val here = DevicePositions(listOf(DevicePosition("tt1", "tt1", 600_000, 2 * hour, 100)))
        files.write(folder + DEVICE_POSITIONS_FILE, Json.encodeToString(DevicePositions.serializer(), here))
        return FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(503, "{}") }),
            TestScope(), files, MemorySecrets(), HttpTransport { error("offline") }, "Apple TV"
        )
    }

    @Test
    fun `a position from elsewhere asks once and the answer picks where it starts`() {
        val kit = kit("trakt")
        val choice = assertNotNull(kit.resumeChoice("tt1"))
        assertEquals(600.0, choice.deviceSeconds)
        assertEquals(3_600.0, choice.otherSeconds)
        assertEquals("Trakt", choice.origin)
        // Until it's answered the newest position leads, as always.
        assertEquals(3_600.0, kit.resumePoint("tt1").seconds)
        kit.answerResumeChoice("tt1", thisDevice = true)
        assertNull(kit.resumeChoice("tt1"))
        assertEquals(600.0, kit.resumePoint("tt1").seconds)
        kit.answerResumeChoice("tt1", thisDevice = false)
        assertEquals(3_600.0, kit.resumePoint("tt1").seconds)
    }

    @Test
    fun `this Apple TV's own position isn't asked about - and removing the title forgets it`() {
        assertNull(kit(null).resumeChoice("tt1"))
        val kit = kit("plex")
        assertEquals("Media server", kit.resumeChoice("tt1")?.origin)
        kit.hideFromContinueWatching("tt1")
        assertNull(kit.resumeChoice("tt1"))
    }

    @Test
    fun `Auto Sync compares with an unforced text track in the subtitle's language first`() {
        val image = AutoSyncTrack(1, "hdmv_pgs_subtitle", "eng", false)
        val forced = AutoSyncTrack(2, "subrip", "eng", true)
        val french = AutoSyncTrack(3, "ass", "fre", false)
        val english = AutoSyncTrack(4, "subrip", "eng", false)
        assertEquals(4, AutoSyncs.referenceTrack(listOf(image, forced, french, english), "en"))
        assertEquals(3, AutoSyncs.referenceTrack(listOf(image, forced, french), "en"))
        assertEquals(2, AutoSyncs.referenceTrack(listOf(image, forced), "en"))
        assertEquals(-1, AutoSyncs.referenceTrack(listOf(image), "en"))
    }

    @Test
    fun `a plain shift is a delay and a small one within the tolerance is left alone`() {
        val raw = "1\n00:00:10,000 --> 00:00:12,000\nHello\n\n2\n00:10:00,000 --> 00:10:02,000\nBye\n"
        val candidate = AutoSyncCandidate("u", raw, CueParser.parse(raw))
        val shift = assertNotNull(outcome(candidate, TimeMap(1.0, 300.0), switched = false, toleranceMs = 0))
        assertEquals(300, shift.delayMs)
        assertEquals("+0.30 s", shift.label)
        assertEquals("", shift.retimed)
        assertEquals(0, outcome(candidate, TimeMap(1.0, 300.0), false, toleranceMs = 300)?.delayMs)
        // Another frame rate can't be fixed by one delay: every line moves.
        val rate = assertNotNull(outcome(candidate, TimeMap(1.05, 0.0), false, 0))
        assertEquals("srt", rate.retimedExtension)
        assertTrue(rate.retimed.contains("00:00:10,500 --> 00:00:12,600"))
        assertEquals(0, rate.delayMs)
        assertFalse(rate.failed)
    }

    @Test
    fun `the other subtitles tried are the ones in the same language`() {
        fun sub(url: String, language: String) = AddonSubtitleSummary(SourcedSubtitle(url = url, language = language, addon = "Addon"))
        val chosen = sub("a", "eng")
        val others = AutoSyncs.alternatives(chosen, listOf(chosen, sub("b", "en"), sub("c", "fre"), sub("b", "en")))
        assertEquals(listOf("b"), others.map { it.url })
        assertEquals(emptyList(), AutoSyncs.alternatives(null, listOf(chosen)))
    }
}
