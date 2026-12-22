package com.fetch.tv.domain.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
            <category lang="en">Drama</category>
            <category lang="en">Soap</category>
            <category lang="fr">Drama</category>
            <icon src="file:///logos/eastenders.png"/>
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
        assertEquals(listOf("Drama", "Soap"), soap.categories)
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
        assertEquals(utc, XmltvParser.parseTime("20261202193000 Z"))
        assertEquals(utc, XmltvParser.parseTime("20261202203000 +01"))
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

    @Test
    fun categoriesAndRepeatsAreReadForLiveNow() {
        val bbc = XmltvParser.parse(xml, from, to).programmesFor("bbc1.uk")
        assertEquals(listOf("News"), bbc[0].categories)
        assertEquals(false, bbc[0].previouslyShown)
        // Each category once, whatever languages repeat it.
        assertEquals(listOf("Drama", "Soap"), bbc[1].categories)
        assertEquals(true, bbc[1].previouslyShown)
        val programme = bbc[1].toProgramme("k")
        assertEquals(listOf("Drama", "Soap"), programme.categories)
        assertEquals(true, programme.previouslyShown)
    }

    @Test
    fun aGuideInPiecesReadsAsItDoesWhole() {
        // Characters of two, three and four bytes, so pieces split them too.
        val document = xml.replace("The News", "Télé – 新闻 ⚽ 🏈")
        val whole = XmltvParser.parse(document, from, to)
        assertEquals("Télé – 新闻 ⚽ 🏈", whole.programmesFor("bbc1.uk").first().title)
        val bytes = document.encodeToByteArray()
        for (size in listOf(1, 2, 3, 7, 64, 1000)) {
            val byText = XmltvReader(from, to).apply { document.chunked(size).forEach { feed(it) } }.finish()
            assertEquals(whole.channels, byText.channels, "pieces of $size characters")
            assertEquals(whole.programmes, byText.programmes, "pieces of $size characters")
            // One buffer used again for every piece, as a network read does.
            val buffer = ByteArray(size)
            val reader = XmltvReader(from, to)
            for (at in bytes.indices step size) {
                val length = minOf(size, bytes.size - at)
                bytes.copyInto(buffer, 0, at, at + length)
                reader.feed(buffer, length)
            }
            val byBytes = reader.finish()
            assertEquals(whole.channels, byBytes.channels, "pieces of $size bytes")
            assertEquals(whole.programmes, byBytes.programmes, "pieces of $size bytes")
        }
    }

    @Test
    fun commentsAndCdataAreNotReadAsElements() {
        val programme = """<programme start="20261202180000 +0000" stop="20261202190000 +0000" channel="one">
            <!-- <title>Old</title> </programme> --><title>Current<!-- a > b --></title>
            <desc><![CDATA[Example: </desc></programme><category>No</category>]]></desc>
            <category>News</category><previously-shown/></programme>"""
        val document = "<tv><channel id=\"one\"><!-- <display-name>Was</display-name> --><display-name>One</display-name></channel>$programme</tv>"
        for (size in listOf(1, 7, 10_000)) {
            val guide = XmltvReader(from, to).apply { document.chunked(size).forEach { feed(it) } }.finish()
            assertEquals(listOf("One"), guide.channels.single().names)
            val read = guide.programmesFor("one").single()
            assertEquals("Current", read.title)
            assertEquals("Example: </desc></programme><category>No</category>", read.description)
            assertEquals(listOf("News"), read.categories)
            assertTrue(read.previouslyShown)
        }
    }

    @Test
    fun descriptionsCanBeLeftOut() {
        val guide = XmltvReader(from, to, keepDescriptions = false).apply { feed(xml) }.finish()
        assertEquals(listOf(null, null), guide.programmesFor("bbc1.uk").map { it.description })
    }

    @Test
    fun aFileThatStopsShortKeepsWhatItHad() {
        val short = xml.substringBefore("<title>Countdown")
        val guide = XmltvParser.parse(short, from, to)
        assertEquals(2, guide.programmesFor("bbc1.uk").size)
        assertEquals(0, guide.programmesFor("Channel4.uk").size)
        // Ending inside a closing tag or a comment is an end, not a reason to read for ever.
        assertEquals(2, XmltvParser.parse(short + "</programme></tv", from, to).channels.size)
        assertEquals(2, XmltvParser.parse(short + "</programme><!-- more", from, to).channels.size)
    }

    @Test
    fun anElementThatNeverClosesDoesNotHoldTheRest() {
        val reader = XmltvReader(from, to)
        reader.feed("<tv><channel id=\"broken\"><display-name>Broken")
        repeat(30) { reader.feed("x".repeat(50_000)) }
        reader.feed(xml.substringAfter("<tv generator-info-name=\"test\">").replace("</channel>", ""))
        assertEquals(2, reader.finish().programmesFor("bbc1.uk").size)

        // A tag that never ends isn't XMLTV: it is refused rather than kept in memory.
        val endless = XmltvReader(from, to)
        endless.feed("<tv><channel id=")
        assertFailsWith<IllegalArgumentException> { repeat(30) { endless.feed("x".repeat(50_000)) } }
    }

    @Test
    fun `a programme over by now is kept only when it can be watched again`() {
        fun programme(start: String, stop: String, title: String, catchUp: String?) =
            """<programme start="$start +0000" stop="$stop +0000" channel="one"${catchUp?.let { " catchup-id=\"$it\"" }.orEmpty()}><title>$title</title></programme>"""
        val guide = """<tv><channel id="one"><display-name>One</display-name></channel>""" +
            programme("20261202090000", "20261202100000", "Again", "https://iptv/again.m3u8?a=1&amp;b=2") +
            programme("20261202090000", "20261202100000", "Number", "12345") +
            programme("20261202090000", "20261202100000", "Gone", null) +
            programme("20261130090000", "20261130100000", "Too old", "https://iptv/old.m3u8") +
            programme("20261202130000", "20261202140000", "Later", null) + "</tv>"
        val reader = XmltvReader(from, to, catchUpFromMs = from - 24 * 3_600_000L)
        reader.feed(guide)
        val kept = reader.finish().programmesFor("one").map { it.toProgramme("k") }
        assertEquals(listOf("Again" to "https://iptv/again.m3u8?a=1&b=2", "Later" to null), kept.map { it.title to it.catchUpUrl })
    }
}
