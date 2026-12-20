package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The note on the title page's Best match line when the ranking doesn't pick the file, as the
 * Android TV's `BestMatchPreviewer.decider`: "Reuse last link" replays the saved link, and with
 * "Reuse binge group" the show's last release group is taken; neither asks the addons.
 */
class BestMatchDeciderTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta","stream"],
        "types":["series"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val meta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""
    private val streams = """{"streams":[
        {"name":"1080p","title":"Show.S01E01.1080p.WEB-DL.mkv","url":"https://cdn.example/hd.mkv","behaviorHints":{"bingeGroup":"same"}}]}"""

    private fun settings(reuseLink: Boolean, reuseGroup: Boolean) = """{"settings":{"features":{"player_settings":{
        "stream_reuse_last_link_enabled":{"type":"boolean","value":$reuseLink},
        "stream_auto_play_reuse_binge_group":{"type":"boolean","value":$reuseGroup},
        "stream_auto_play_prefer_bingegroup_next_episode":{"type":"boolean","value":true}}}},"version":1}"""

    private class Website(val settings: String) : HttpTransport {
        var streamAsks = 0
        override suspend fun execute(request: com.fetch.tv.data.remote.http.HttpRequest): HttpResponse =
            when (val path = request.url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, settings)
                "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{},"readable":true,"version":0}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
    }

    private class Opened(val kit: FetchKit, val scope: TestScope, val streamAsks: () -> Int)

    private fun opened(reuseLink: Boolean, reuseGroup: Boolean): Opened {
        val scope = TestScope()
        var asks = 0
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                when {
                    url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                    "/meta/" in url -> AddonHttpResponse(200, meta)
                    else -> {
                        asks++
                        AddonHttpResponse(200, streams)
                    }
                }
            }),
            scope, MemoryFiles(), secrets, Website(settings(reuseLink, reuseGroup)), "Apple TV", appVersion = "test"
        )
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return Opened(kit, scope) { asks }
    }

    /** Plays the pilot's source, as Play does, so its link and release group are kept. */
    private fun playPilot(opened: Opened) {
        var source: StreamSummary? = null
        opened.kit.streams("series", "tt9:1:1", { answer -> source = source ?: answer.streams.firstOrNull { it.url != null } }, {})
        opened.scope.testScheduler.advanceUntilIdle()
        opened.kit.sourceStarted("tt9", "tt9:1:1", assertNotNull(source), 0L)
    }

    private fun preview(opened: Opened, videoId: String): BestMatchPreviewSummary? {
        var last: BestMatchPreviewSummary? = null
        opened.kit.previewBestMatch("series", "tt9", videoId, { last = it }, {})
        opened.scope.testScheduler.advanceUntilIdle()
        return last
    }

    @Test
    fun `with nothing kept the ranking picks and the note is empty`() {
        val opened = opened(reuseLink = true, reuseGroup = true)
        val shown = assertNotNull(preview(opened, "tt9:1:2"))
        assertNull(shown.decidedBy)
        assertTrue(shown.labels.isNotEmpty())
    }

    @Test
    fun `a saved link says it plays the last link without asking the addons`() {
        val opened = opened(reuseLink = true, reuseGroup = false)
        playPilot(opened)
        val asked = opened.streamAsks()
        val shown = assertNotNull(preview(opened, "tt9:1:1"))
        assertEquals("Plays your last link", shown.decidedBy)
        assertTrue(shown.labels.isEmpty())
        assertTrue(shown.isFinal)
        assertEquals(asked, opened.streamAsks())
        assertEquals("Plays your last link", opened.kit.cachedBestMatchPreview("series", "tt9", "tt9:1:1")?.decidedBy)
    }

    @Test
    fun `the show's release group is named for the next episode`() {
        val opened = opened(reuseLink = false, reuseGroup = true)
        playPilot(opened)
        assertEquals("Same release as last episode", preview(opened, "tt9:1:2")?.decidedBy)
        assertEquals("Same release as last episode", opened.kit.cachedBestMatchPreview("series", "tt9", "tt9:1:2")?.decidedBy)
    }

    @Test
    fun `with both settings off the ranking still picks after a play`() {
        val opened = opened(reuseLink = false, reuseGroup = false)
        playPilot(opened)
        assertNull(preview(opened, "tt9:1:2")?.decidedBy)
        assertNull(preview(opened, "tt9:1:1")?.decidedBy)
    }
}
