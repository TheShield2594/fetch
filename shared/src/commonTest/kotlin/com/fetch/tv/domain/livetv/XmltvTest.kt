package com.fetch.tv.domain.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The XMLTV reader, against the Android TV's test guide. */
class XmltvTest {
    private val xml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE tv SYSTEM "xmltv.dtd">
        <tv generator-info-name="test">
          <!-- <programme channel="commented.out"> -->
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
            <desc>Headlines &amp; weather.</desc>
            <category>News</category>
            <icon src="https://img/news.jpg?a=1&amp;b=2" width="640"/>
          </programme>
          <programme start="20261202190000 +0000" stop="20261202200000 +0000" channel="bbc1.uk">
            <title><![CDATA[EastEnders <Live>]]></title>
            <sub-title>Episode &#55;012</sub-title>
            <category lang="en">Soap</category>
            <category lang="cy">Soap</category>
            <icon src="file:///logos/eastenders.png"/>
            <previously-shown/>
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

    // 2026-12-02T12:00:00Z to 2026-12-03T12:00:00Z
    private val from = 1_796_212_800_000L
    private val to = from + 24 * 3_600_000L

    @Test
    fun channelsAndProgrammesInTheWindowAreReadTheRestSkipped() {
        val guide = XmltvParser.parse(xml, from, to)
        assertEquals(listOf("bbc1.uk", "Channel4.uk"), guide.channels.map { it.id })
        assertEquals(listOf("BBC One HD", "BBC 1"), guide.channels.first().names)
        val bbc = guide.programmesFor("bbc1.uk")
        assertEquals(listOf("The News", "EastEnders <Live>"), bbc.map { it.title })
        assertEquals("Headlines & weather.", bbc[0].description)
        assertEquals("Episode 7012", bbc[1].subTitle)
        assertEquals(from + 6 * 3_600_000L, bbc[0].startMs)
        assertEquals(from + 7 * 3_600_000L, bbc[0].endMs)
        // +0100 is an hour ahead of UTC.
        assertEquals(from + 4 * 3_600_000L, guide.programmesFor("Channel4.uk").single().startMs)
        assertEquals("EastEnders <Live>: Episode 7012", bbc[1].toProgramme("k").title)
    }

    @Test
    fun picturesCategoriesAndRepeatsAreRead() {
        val (news, soap) = XmltvParser.parse(xml, from, to).programmesFor("bbc1.uk").map { it.toProgramme("k") }
        assertEquals("https://img/news.jpg?a=1&b=2", news.image)
        assertEquals(listOf("News"), news.categories)
        assertEquals(false, news.previouslyShown)
        // A picture on the guide maker's own disk is no use here.
        assertNull(soap.image)
        assertEquals(listOf("Soap"), soap.categories)
        assertEquals(true, soap.previouslyShown)
    }

    @Test
    fun timesWithAndWithoutSecondsOrAnOffset() {
        val utc = from + 7 * 3_600_000L + 30 * 60_000L
        assertEquals(utc, XmltvParser.parseTime("20261202193000 +0000"))
        assertEquals(utc, XmltvParser.parseTime("20261202203000 +0100"))
        assertEquals(utc, XmltvParser.parseTime("20261202143000 -0500"))
        assertEquals(utc, XmltvParser.parseTime("20261202203000 +01:00"))
        assertEquals(utc, XmltvParser.parseTime("20261202193000"))
        assertEquals(utc, XmltvParser.parseTime("202612021930"))
        assertEquals(0L, XmltvParser.parseTime("19700101000000"))
        assertEquals(951_782_400_000L, XmltvParser.parseTime("20000229000000"))
        assertNull(XmltvParser.parseTime("20010229000000"))
        assertNull(XmltvParser.parseTime("2026-12-02"))
        assertNull(XmltvParser.parseTime("20261302193000"))
        assertNull(XmltvParser.parseTime("20261202193000 BST"))
        assertNull(XmltvParser.parseTime(null))
    }

    @Test
    fun channelsMatchByTvgIdThenIdThenName() {
        val guide = XmltvParser.parse(xml, from, to)
        assertEquals("bbc1.uk", guide.match("bbc1.uk", "iptv:whatever", "Something"))
        assertEquals("Channel4.uk", guide.match("channel4-uk", "iptv:x", "x"))
        assertEquals("bbc1.uk", guide.match(null, "iptv:bbc1.uk", "Other"))
        assertEquals("bbc1.uk", guide.match(null, "iptv:101", "BBC 1"))
        assertEquals("bbc1.uk", guide.match("unknown", "iptv:101", "bbc one hd"))
        assertEquals("Channel4.uk", guide.match(null, "iptv:4", "Channel 4"))
        assertNull(guide.match(null, "iptv:9", "Sky News"))
        assertNull(guide.match(null, "iptv:9", "  "))
    }

    @Test
    fun aBrokenFileOrAnotherPageIsAnErrorNotAnEmptyGuide() {
        assertFailsWith<IllegalArgumentException> { XmltvParser.parse("<tv><programme", from, to) }
        assertFailsWith<IllegalArgumentException> { XmltvParser.parse("<html><body>Sign in</body></html>", from, to) }
        assertEquals(0, XmltvParser.parse("<tv/>", from, to).channels.size)
    }
}
