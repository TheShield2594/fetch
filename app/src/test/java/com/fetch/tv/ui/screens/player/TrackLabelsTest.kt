package com.fetch.tv.ui.screens.player

import androidx.media3.common.C
import com.fetch.tv.domain.model.Subtitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLabelsTest {

    @Test
    fun `channel layouts read the same on both engines`() {
        assertEquals("Mono", TrackLabels.channelLayout(1))
        assertEquals("Stereo", TrackLabels.channelLayout(2))
        assertEquals("5.1", TrackLabels.channelLayout(6))
        assertEquals("7.1", TrackLabels.channelLayout(8))
        assertEquals("10 ch", TrackLabels.channelLayout(10))
        // Three channels can be 2.1 or 3.0: the count alone doesn't say which.
        assertEquals("3 ch", TrackLabels.channelLayout(3))
        assertNull(TrackLabels.channelLayout(0))
        assertNull(TrackLabels.channelLayout(null))
    }

    @Test
    fun `an unlabelled track takes its language's name, not its code`() {
        assertEquals("English", TrackLabels.trackTitle(null, "en", "Subtitle 1"))
        assertEquals("Director's cut", TrackLabels.trackTitle("Director's cut", "en", "Subtitle 1"))
        assertEquals("Subtitle 1", TrackLabels.trackTitle(null, "und", "Subtitle 1"))
        assertEquals("Subtitle 1", TrackLabels.trackTitle("  ", null, "Subtitle 1"))
    }

    @Test
    fun `SDH is read from role flags or the track's name`() {
        assertTrue(TrackLabels.isSdh(listOf(null), C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND))
        assertTrue(TrackLabels.isSdh(listOf("English SDH")))
        assertTrue(TrackLabels.isSdh(listOf("English (CC)")))
        assertTrue(TrackLabels.isSdh(listOf("Hearing Impaired")))
        assertFalse(TrackLabels.isSdh(listOf("English")))
        // "cc" inside a word isn't a flag.
        assertFalse(TrackLabels.isSdh(listOf("Accented")))
    }

    @Test
    fun `commentary is read from role flags or the track's name`() {
        assertTrue(TrackLabels.isCommentary(listOf(null), C.ROLE_FLAG_COMMENTARY))
        assertTrue(TrackLabels.isCommentary(listOf("Director's Commentary")))
        assertFalse(TrackLabels.isCommentary(listOf("English")))
    }

    @Test
    fun `automatic selection offers plain subtitles before SDH, commentary last`() {
        val commentary = TrackInfo(index = 0, name = "Commentary", language = "en", isCommentary = true)
        val sdh = TrackInfo(index = 1, name = "English SDH", language = "en", isSdh = true)
        val plain = TrackInfo(index = 2, name = "English", language = "en")
        val ordered = TrackLabels.preferPlainSubtitles(listOf(commentary, sdh, plain)) { it }
        assertEquals(listOf(plain, sdh, commentary), ordered)
    }

    @Test
    fun `an addon subtitle's release name is kept only when it says more than the language`() {
        assertEquals("Movie.2024.1080p.WEB-DL", Subtitle.releaseNameFrom("en", null, "Movie.2024.1080p.WEB-DL"))
        assertNull(Subtitle.releaseNameFrom("en", "en", "English"))
        assertNull(Subtitle.releaseNameFrom("en"))
        assertTrue(Subtitle.isHearingImpaired(null, "Movie.2024.SDH"))
        assertTrue(Subtitle.isHearingImpaired(true, null))
        assertFalse(Subtitle.isHearingImpaired(false, "Movie.2024", "English"))
    }

    @Test
    fun `names saved with the old codec suffix still name the track`() {
        assertTrue(TrackLabels.legacySavedNameMatches("english (aac 5.1)", "english", "en"))
        // mpv had no language for the track's title, so the old name began with "und".
        assertTrue(TrackLabels.legacySavedNameMatches("und (aac 5.1)", "english", "en"))
        assertTrue(TrackLabels.legacySavedNameMatches("en (ac3 5.1)", "english", "en"))
        // An audio-description track had its label after the suffix.
        assertTrue(TrackLabels.legacySavedNameMatches("english (aac 5.1) · audio description", "english", "en"))
        // Not a legacy name, or another track's.
        assertFalse(TrackLabels.legacySavedNameMatches("english", "english", "en"))
        assertFalse(TrackLabels.legacySavedNameMatches("commentary (aac 2.0)", "english", "en"))
    }
}
