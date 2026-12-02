package com.fetch.tv.core.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The XMLTV guide address kept for each live-TV addon (#684). */
class LiveTvSettingsXmltvTest {
    @Test
    fun `addresses round trip and a blank one removes the addon's guide`() {
        val one = LiveTvSettingsDataStore.withXmltvUrl(emptyMap(), "https://iptv.example", "  https://epg.example/guide.xml.gz ")
        assertEquals(mapOf("https://iptv.example" to "https://epg.example/guide.xml.gz"), one)
        val decoded = LiveTvSettingsDataStore.decodeUrls(LiveTvSettingsDataStore.encodeUrls(one))
        assertEquals(one, decoded)
        assertEquals(emptyMap<String, String>(), LiveTvSettingsDataStore.withXmltvUrl(decoded, "https://iptv.example", " "))
        assertEquals(emptyMap<String, String>(), LiveTvSettingsDataStore.withXmltvUrl(decoded, "https://iptv.example", null))
    }

    @Test
    fun `missing or broken stored values read as none`() {
        assertEquals(emptyMap<String, String>(), LiveTvSettingsDataStore.decodeUrls(null))
        assertEquals(emptyMap<String, String>(), LiveTvSettingsDataStore.decodeUrls("not json"))
    }

    @Test
    fun `only http links are guide addresses`() {
        assertTrue(LiveTvSettingsDataStore.isValidXmltvUrl("https://epg.example/guide.xml"))
        assertTrue(LiveTvSettingsDataStore.isValidXmltvUrl(" http://192.168.1.5:8080/epg.xml.gz "))
        assertFalse(LiveTvSettingsDataStore.isValidXmltvUrl("epg.example/guide.xml"))
        assertFalse(LiveTvSettingsDataStore.isValidXmltvUrl("file:///sdcard/guide.xml"))
        assertFalse(LiveTvSettingsDataStore.isValidXmltvUrl("https://epg.example/a b.xml"))
        assertFalse(LiveTvSettingsDataStore.isValidXmltvUrl("https://"))
    }
}
