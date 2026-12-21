package com.fetch.tv.core.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RememberedTracksTest {
    private val tracks = listOf(
        TrackCandidate("jpn", "Japanese (AAC 2.0)"),
        TrackCandidate("eng", "English Commentary"),
        TrackCandidate("eng", "English (E-AC-3 5.1)"),
        TrackCandidate("eng", "English (AAC 2.0)"),
    )

    @Test
    fun theSameNameWinsThenTheChannelsAndCodecWithoutCommentary() {
        val exact = RememberedTracks(audioLanguage = "en", audioName = "English (AAC 2.0)")
        assertEquals(3, RememberedTrackPick.audio(exact, tracks))
        val surround = RememberedTracks(audioLanguage = "eng", audioName = "Main 5.1 DDP")
        assertEquals(2, RememberedTrackPick.audio(surround, tracks))
        val commentary = RememberedTracks(audioLanguage = "en", audioName = "Director's commentary")
        assertEquals(1, RememberedTrackPick.audio(commentary, tracks))
    }

    @Test
    fun aLanguageTheFileLacksPicksNothing() {
        assertNull(RememberedTrackPick.audio(RememberedTracks(audioLanguage = "de", audioName = "German"), tracks))
        assertNull(RememberedTrackPick.audio(null, tracks))
        assertNull(RememberedTrackPick.audio(RememberedTracks(subtitle = RememberedTracks.SUBTITLE_OFF), tracks))
    }

    @Test
    fun aSubtitleKeepsItsForcedFlag() {
        val subtitles = listOf(
            TrackCandidate("eng", "English", forced = true),
            TrackCandidate("eng", "English SDH"),
        )
        val forced = RememberedTracks(subtitle = RememberedTracks.SUBTITLE_FILE, subtitleLanguage = "en", subtitleName = "English", subtitleForced = true)
        assertEquals(0, RememberedTrackPick.subtitle(forced, subtitles))
        assertEquals(1, RememberedTrackPick.subtitle(forced.copy(subtitleForced = false), subtitles))
        assertNull(RememberedTrackPick.subtitle(forced.copy(subtitle = RememberedTracks.SUBTITLE_ADDON), subtitles))
    }

    @Test
    fun theStoreKeepsTheNewestAndReadsBackWhatItWrote() {
        var store = RememberedTrackStore()
        repeat(RememberedTrackStore.LIMIT + 5) { i -> store = store.with("tt$i") { it.copy(audioLanguage = "en") } }
        assertEquals(RememberedTrackStore.LIMIT, store.titles.size)
        assertNull(store["tt0"])
        store = store.with("tt3") { it.copy(subtitle = RememberedTracks.SUBTITLE_OFF) }
        val read = RememberedTrackStore.decode(store.encode())
        assertEquals(RememberedTracks.SUBTITLE_OFF, read["tt3"]?.subtitle)
        assertEquals("tt3", read.titles.keys.last())
        assertEquals(RememberedTrackStore(), RememberedTrackStore.decode("not json"))
    }
}
