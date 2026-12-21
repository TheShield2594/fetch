package com.fetch.tv.core.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPOutputStream

/** Reading an XMLTV guide and matching its channels to an addon's (#684). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class XmltvGuideTest {
    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE tv SYSTEM "xmltv.dtd">
        <tv generator-info-name="test">
          <channel id="bbc1.uk">
            <display-name lang="en">BBC One HD</display-name>
            <display-name>BBC 1</display-name>
            <icon src="https://img/bbc1.png"/>
          </channel>
          <channel id="Channel4.uk">
            <display-name>Channel 4</display-name>
          </channel>
          <channel id="">
            <display-name>No id</display-name>
          </channel>
          <programme start="20261202180000 +0000" stop="20261202190000 +0000" channel="bbc1.uk">
            <title lang="en">The News</title>
            <title lang="cy">Y Newyddion</title>
            <desc>Headlines.</desc>
            <icon src="https://img/news.jpg"/>
            <category>News</category>
          </programme>
          <programme start="20261202190000 +0000" stop="20261202200000 +0000" channel="bbc1.uk">
            <title>EastEnders</title>
            <sub-title>Episode 7012</sub-title>
            <category lang="en">Drama</category>
            <category lang="en">Soap</category>
            <category lang="fr">Drama</category>
            <previously-shown start="20261201190000"/>
          </programme>
          <programme start="20261202170000 +0100" stop="20261202180000 +0100" channel="Channel4.uk">
            <title>Countdown</title>
          </programme>
          <programme start="20261201100000 +0000" stop="20261201110000 +0000" channel="bbc1.uk">
            <title>Yesterday</title>
          </programme>
          <programme start="20261202210000 +0000" stop="20261202200000 +0000" channel="bbc1.uk">
            <title>Ends before it starts</title>
          </programme>
          <programme start="nonsense" channel="bbc1.uk"><title>No times</title></programme>
          <programme start="20261202200000 +0000" stop="20261202210000 +0000" channel="bbc1.uk"></programme>
        </tv>
    """.trimIndent()

    private val from = Instant.parse("2026-12-02T12:00:00Z").toEpochMilli()
    private val to = Instant.parse("2026-12-03T12:00:00Z").toEpochMilli()

    private fun parse(bytes: ByteArray) = XmltvParser.parse(ByteArrayInputStream(bytes), from, to)

    @Test
    fun `channels and programmes in the window are read, the rest skipped`() {
        val guide = parse(xml.toByteArray())

        assertEquals(listOf("bbc1.uk", "Channel4.uk"), guide.channels.map { it.id })
        assertEquals(listOf("BBC One HD", "BBC 1"), guide.channels.first().names)

        val bbc = guide.programmesFor("bbc1.uk")
        assertEquals(listOf("The News", "EastEnders"), bbc.map { it.title })
        assertEquals("Episode 7012", bbc[1].subTitle)
        assertEquals(Instant.parse("2026-12-02T18:00:00Z").toEpochMilli(), bbc[0].startMs)
        assertEquals(Instant.parse("2026-12-02T19:00:00Z").toEpochMilli(), bbc[0].endMs)

        // +0100 is an hour ahead of UTC.
        assertEquals(Instant.parse("2026-12-02T16:00:00Z").toEpochMilli(), guide.programmesFor("Channel4.uk").single().startMs)
    }

    @Test
    fun `categories, repeats and pictures are read for Live Now`() {
        val bbc = parse(xml.toByteArray()).programmesFor("bbc1.uk")
        assertEquals(listOf("https://img/news.jpg", null), bbc.map { it.icon })
        assertEquals(listOf("News"), bbc[0].categories)
        assertEquals(false, bbc[0].previouslyShown)
        // Each category once, whatever languages repeat it.
        assertEquals(listOf("Drama", "Soap"), bbc[1].categories)
        assertTrue(bbc[1].previouslyShown)
    }

    @Test
    fun `a gzipped guide is read the same`() {
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(xml.toByteArray()) } }.toByteArray()
        assertEquals(2, parse(zipped).programmesFor("bbc1.uk").size)
    }

    @Test
    fun `times with and without seconds or an offset`() {
        val utc = Instant.parse("2026-12-02T19:30:00Z").toEpochMilli()
        assertEquals(utc, XmltvParser.parseTime("20261202193000 +0000"))
        assertEquals(utc, XmltvParser.parseTime("20261202203000 +0100"))
        assertEquals(utc, XmltvParser.parseTime("20261202143000 -0500"))
        assertEquals(utc, XmltvParser.parseTime("20261202193000"))
        assertEquals(utc, XmltvParser.parseTime("202612021930"))
        assertNull(XmltvParser.parseTime("2026-12-02"))
        assertNull(XmltvParser.parseTime("20261302193000"))
        assertNull(XmltvParser.parseTime(null))
    }

    @Test
    fun `channels match by tvg-id, then id, then name`() {
        val guide = parse(xml.toByteArray())
        // The playlist's tvg-id, exactly or with other case and punctuation.
        assertEquals("bbc1.uk", guide.match("bbc1.uk", "iptv:whatever", "Something"))
        assertEquals("Channel4.uk", guide.match("channel4-uk", "iptv:x", "x"))
        // The part of the addon's id after its prefix.
        assertEquals("bbc1.uk", guide.match(null, "iptv:bbc1.uk", "Other"))
        // The channel's name against any display name.
        assertEquals("bbc1.uk", guide.match(null, "iptv:101", "BBC 1"))
        assertEquals("bbc1.uk", guide.match("unknown", "iptv:101", "bbc one hd"))
        assertEquals("Channel4.uk", guide.match(null, "iptv:4", "Channel 4"))
        assertNull(guide.match(null, "iptv:9", "Sky News"))
        assertNull(guide.match(null, "iptv:9", "  "))
    }

    @Test
    fun `a broken file is an error, not an empty guide`() {
        val error = runCatching { parse("<tv><programme".toByteArray()) }.exceptionOrNull()
        assertTrue(error != null)
    }
}
