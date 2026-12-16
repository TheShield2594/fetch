package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerExtrasTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta","stream"],
        "types":["series"],"idPrefixes":["tt"],"catalogs":[]}"""

    private val meta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"},
        {"id":"tt9:1:3","title":"Later","season":1,"episode":3,"released":"2999-01-01T00:00:00.000Z"},
        {"id":"tt9:0:1","title":"Special","season":0,"episode":1}]}}"""

    private val streams = """{"streams":[
        {"name":"4K","title":"Show.S01E02.2160p.mkv","url":"https://cdn.example/4k.mkv","behaviorHints":{"bingeGroup":"other"}},
        {"name":"1080p","title":"Show.S01E02.1080p.mkv","url":"https://cdn.example/hd.mkv","behaviorHints":{"bingeGroup":"same"}}]}"""

    private fun kit(scope: TestScope, http: HttpTransport) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, meta)
                else -> AddonHttpResponse(200, streams)
            }
        }),
        scope, MemoryFiles(), MemorySecrets(), http, "Apple TV"
    )

    private fun opened(scope: TestScope, http: HttpTransport = HttpTransport { error("offline") }): FetchKit {
        val kit = kit(scope, http)
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        kit.meta("series", "tt9") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    @Test
    fun `the next episode is the following one that has aired`() {
        val scope = TestScope()
        val kit = opened(scope)
        assertEquals("tt9:1:2", kit.nextEpisode("tt9", "tt9:1:1")?.id)
        assertEquals("Episode 2", kit.nextEpisode("tt9", "tt9:1:1")?.title)
        assertNull(kit.nextEpisode("tt9", "tt9:1:2"))
        assertNull(kit.nextEpisode("tt8", "tt8:1:1"))
    }

    @Test
    fun `unpaired the Android TV's defaults apply`() {
        val kit = opened(TestScope())
        assertTrue(kit.playerExtras().autoPlayNextEpisode)
        assertEquals(8, kit.playerExtras().countdownSeconds)
    }

    @Test
    fun `IntroDB's intro gives a Skip button and Up Next follows the threshold`() {
        val scope = TestScope()
        val kit = opened(scope, HttpTransport { request ->
            if ("api.introdb.app" in request.url && "episode=1" in request.url) HttpResponse(200, """{"intro":{"start_sec":60,"end_sec":150}}""")
            else HttpResponse(404, "")
        })
        var session: PlaybackExtrasSession? = null
        kit.playbackExtras("tt9", "tt9:1:1") { result, _ -> session = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, session!!.segmentCount)

        val intro = session!!.at(70.0, 2400.0)
        assertTrue(intro.hasButton)
        assertEquals("Skip Intro", intro.buttonLabel)
        assertEquals(150.0, intro.buttonTarget)
        assertFalse(intro.autoSkip)
        assertFalse(intro.upNext)
        // Two minutes before the end, the Android TV's default.
        assertTrue(session!!.at(2290.0, 2400.0).upNext)

        var last: PlaybackExtrasSession? = null
        kit.playbackExtras("tt9", "tt9:1:2") { result, _ -> last = result }
        scope.testScheduler.advanceUntilIdle()
        assertFalse(last!!.at(2399.0, 2400.0).upNext)
    }

    @Test
    fun `the next episode plays from the same release when there is one`() {
        val scope = TestScope()
        val kit = opened(scope)
        val answers = mutableListOf<AddonStreams>()
        kit.streams("series", "tt9:1:2", onAnswer = { answers += it }, onDone = {})
        scope.testScheduler.advanceUntilIdle()
        val same = answers.single().streams.single { it.name == "1080p" }
        assertEquals("https://cdn.example/hd.mkv", kit.nextEpisodeSource(answers, previous = same)?.url)
        assertEquals("https://cdn.example/4k.mkv", kit.nextEpisodeSource(answers, previous = null)?.url)
    }
}
