package com.fetch.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerSubtitleCueParserTest {

    @Test
    fun `srt cues lose ASS override tags`() {
        val srt = """
            1
            00:00:01,000 --> 00:00:02,500
            {\an8}Top line

        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(srt, "https://example.com/sub.srt")
        assertEquals(1, cues.size)
        assertEquals("Top line", cues[0].text)
        assertEquals(1_000L, cues[0].startTimeMs)
        assertEquals(2_500L, cues[0].endTimeMs)
    }

    @Test
    fun `ass dialogue lines become cues`() {
        val ass = """
            [Script Info]
            Title: Test

            [V4+ Styles]
            Format: Name, Fontname
            Style: Default,Arial

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:05.20,0:00:07.00,Default,,0,0,0,,{\i1}Second{\i0}, with comma
            Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,First\Nline two
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(ass, "https://example.com/sub")
        assertEquals(2, cues.size)
        assertEquals(1_500L, cues[0].startTimeMs)
        assertEquals(3_000L, cues[0].endTimeMs)
        assertEquals("First\nline two", cues[0].text)
        assertEquals(5_200L, cues[1].startTimeMs)
        assertEquals("Second, with comma", cues[1].text)
    }

    @Test
    fun `ass drawing commands are not cue text`() {
        val ass = """
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\pos(10,10)\p1}m 0 0 l 100 100{\p0}Hello
            Dialogue: 0,0:00:03.00,0:00:04.00,Default,,0,0,0,,{\p1}m 0 0 l 50 50
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(ass, "https://example.com/sub.ass")
        assertEquals(1, cues.size)
        assertEquals("Hello", cues[0].text)
    }

    @Test
    fun `webvtt cues are parsed with or without cue identifiers and settings`() {
        val vtt = """
            WEBVTT

            NOTE This is a comment
            that spans two lines

            STYLE
            ::cue { color: yellow }

            intro
            00:01.000 --> 00:02.500 align:start position:10%
            <v Bob>Hello</v> &amp; welcome

            00:00:03.250 --> 00:00:04.000
            Second &lt;line&gt;
            continues
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(vtt, "https://example.com/sub")
        assertEquals(2, cues.size)
        assertEquals(1_000L, cues[0].startTimeMs)
        assertEquals(2_500L, cues[0].endTimeMs)
        assertEquals("Hello & welcome", cues[0].text)
        assertEquals(3_250L, cues[1].startTimeMs)
        assertEquals("Second <line>\ncontinues", cues[1].text)
    }

    @Test
    fun `a vtt url is parsed as webvtt even without the header`() {
        val vtt = """
            00:00:01.000 --> 00:00:02.000
            Hello
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(vtt, "https://example.com/sub.vtt?token=1")
        assertEquals(1, cues.size)
        assertEquals("Hello", cues[0].text)
    }

    @Test
    fun `webvtt karaoke timestamps inside cue text are removed`() {
        val vtt = """
            WEBVTT

            00:00:01.000 --> 00:00:03.000
            Never <00:00:01.500>gonna <00:00:02.000>give
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(vtt, "https://example.com/sub")
        assertEquals("Never gonna give", cues.single().text)
    }

    @Test
    fun `zero and negative duration cues are skipped`() {
        val srt = """
            1
            00:00:01,000 --> 00:00:01,000
            Zero

            2
            00:00:05,000 --> 00:00:04,000
            Backwards

            3
            00:00:06,000 --> 00:00:07,000
            Kept
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(srt, "https://example.com/sub.srt")
        assertEquals(listOf("Kept"), cues.map { it.text })
    }

    @Test
    fun `short millisecond fractions are scaled to milliseconds`() {
        val srt = """
            00:00:01,5 --> 00:00:02,25
            Fractions

            00:00:03,1234 --> 00:00:04
            Long fraction
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(srt, "https://example.com/sub.srt")
        assertEquals(1_500L, cues[0].startTimeMs)
        assertEquals(2_250L, cues[0].endTimeMs)
        assertEquals(3_123L, cues[1].startTimeMs)
        assertEquals(4_000L, cues[1].endTimeMs)
    }

    @Test
    fun `byte order marks and windows line endings are tolerated`() {
        val srt = "\uFEFF1\r\n00:00:01,000 --> 00:00:02,000\r\n<i>Hello</i>\r\n\r\n" +
            "2\r\n00:00:03,000 --> 00:00:04,000\r\nWorld\r\n"
        val cues = PlayerSubtitleCueParser.parseFromText(srt, "https://example.com/sub.srt")
        assertEquals(listOf("Hello", "World"), cues.map { it.text })
    }

    @Test
    fun `srt blocks without timings or text are skipped`() {
        val srt = """
            1
            not a timing line
            Text

            2
            00:00:03,000 --> 00:00:04,000
            <b></b>

            3
            00:00:05,000 --> 00:00:06,000
            Survivor
        """.trimIndent()
        val cues = PlayerSubtitleCueParser.parseFromText(srt, "https://example.com/sub.srt")
        assertEquals(listOf("Survivor"), cues.map { it.text })
    }
}
