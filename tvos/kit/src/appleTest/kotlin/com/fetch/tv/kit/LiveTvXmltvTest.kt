package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An addon's XMLTV guide in Live TV, as on the Android TV. */
class LiveTvXmltvTest {

    private val manifest = """{"id":"org.example.iptv","version":"1.0.0","name":"IPTV","resources":["catalog","meta","stream"],"types":["tv"],
        "catalogs":[{"type":"tv","id":"all","name":"All"}]}"""

    private val guideXml = """<?xml version="1.0"?>
        <tv>
          <channel id="bbc1.uk"><display-name>BBC One</display-name></channel>
          <programme start="20231114220000 +0000" stop="20231114230000 +0000" channel="bbc1.uk">
            <title>The News</title><sub-title>Late</sub-title>
          </programme>
          <programme start="20231114230000 +0000" stop="20231115000000 +0000" channel="bbc1.uk"><title>Film</title></programme>
        </tv>"""

    private val nowMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z
    private var guideReads = 0
    private var guideFails = false

    private fun install(scope: TestScope): FetchKit {
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    url.contains("/catalog/tv/all") -> AddonHttpResponse(
                        200,
                        """{"metas":[{"id":"iptv:bbc1.uk","type":"tv","name":"BBC 1"},{"id":"iptv:other","type":"tv","name":"Other"}]}"""
                    )
                    url.contains("/meta/tv/iptv%3Aother.json") || url.contains("/meta/tv/iptv:other.json") ->
                        AddonHttpResponse(200, """{"meta":{"id":"iptv:other","type":"tv","name":"Other","videos":[
                          {"id":"p1","title":"From the meta","released":"2023-11-14T22:00:00Z","runtime":"60 min"}]}}""")
                    else -> AddonHttpResponse(404, "")
                }
            }),
            scope, MemoryFiles(), MemorySecrets(),
            HttpTransport { request ->
                if (request.url == "https://epg.example/guide.xml") {
                    guideReads++
                    if (guideFails) HttpResponse(500, "") else HttpResponse(200, guideXml)
                } else {
                    error("offline")
                }
            },
            "Apple TV",
            now = { nowMs }
        )
        kit.guideDispatcher = Dispatchers.Unconfined
        kit.install("https://iptv.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun guide(scope: TestScope, kit: FetchKit, key: String): List<String> {
        var titles: List<String>? = null
        kit.liveTvProgrammes(key) { result, error -> assertNull(error); titles = result?.map { it.title } }
        scope.testScheduler.advanceUntilIdle()
        return titles!!
    }

    @Test
    fun `channels the guide names take its programmes and the rest keep their meta`() {
        val scope = TestScope()
        val kit = install(scope)
        assertTrue(kit.setLiveTvEnabled(on = true))
        val addon = kit.liveTvGuideAddons().single()
        assertNull(addon.guideUrl)
        assertFalse(kit.setLiveTvGuideUrl(addon.baseUrl, "ftp://epg.example/guide.xml"))
        assertTrue(kit.setLiveTvGuideUrl(addon.baseUrl, " https://epg.example/guide.xml "))
        assertEquals("https://epg.example/guide.xml", kit.liveTvGuideAddons().single().guideUrl)

        var list: LiveChannelList? = null
        kit.liveTvChannels(kit.liveTvSources().single().key, null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        val (bbc, other) = list!!.channels
        assertEquals(listOf("The News: Late", "Film"), guide(scope, kit, bbc.key))
        assertEquals(listOf("From the meta"), guide(scope, kit, other.key))
        // The file was read once for both.
        assertEquals(1, guideReads)

        // Taken away, the guide comes from the meta again.
        assertTrue(kit.setLiveTvGuideUrl(addon.baseUrl, ""))
        assertNull(kit.liveTvGuideAddons().single().guideUrl)
    }

    @Test
    fun `a guide that fails to load is not asked again on every row`() {
        val scope = TestScope()
        val kit = install(scope)
        assertTrue(kit.setLiveTvEnabled(on = true))
        guideFails = true
        assertTrue(kit.setLiveTvGuideUrl(kit.liveTvGuideAddons().single().baseUrl, "https://epg.example/guide.xml"))
        var list: LiveChannelList? = null
        kit.liveTvChannels(kit.liveTvSources().single().key, null) { result, error -> assertNull(error); list = result }
        scope.testScheduler.advanceUntilIdle()
        val (bbc, other) = list!!.channels
        assertTrue(guide(scope, kit, bbc.key).isEmpty())
        assertEquals(listOf("From the meta"), guide(scope, kit, other.key))
        assertEquals(1, guideReads)
    }
}
