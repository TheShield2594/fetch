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

class TrailersTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["movie"],"idPrefixes":["tt"],"catalogs":[]}"""

    private val meta = """{"meta":{"id":"tt1","type":"movie","name":"One",
        "trailers":[{"source":"dQw4w9WgXcQ","type":"Trailer"},{"source":"not a video id","type":"Trailer"}],
        "trailerStreams":[{"ytId":"aaaaaaaaaaa"},{"ytId":"dQw4w9WgXcQ"}]}}"""

    private fun kit(scope: TestScope, youtube: HttpTransport) = FetchKit(
        AddonClient(AddonTransport { url -> AddonHttpResponse(200, if (url.endsWith("manifest.json")) manifest else meta) }),
        scope, MemoryFiles(), MemorySecrets(), youtube, "Apple TV",
    )

    @Test
    fun `a title's YouTube trailers are listed once each - malformed ids left out`() {
        val scope = TestScope()
        val kit = kit(scope) { error("offline") }
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        var detail: MetaDetail? = null
        kit.meta("movie", "tt1") { result, _ -> detail = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(listOf("dQw4w9WgXcQ", "aaaaaaaaaaa"), detail!!.trailerIds)
        // Unpaired: the Android TV's default, on.
        assertTrue(kit.showsTrailerButton)
    }

    @Test
    fun `a trailer resolves to YouTube's HLS manifest - or to why it can't play`() {
        val scope = TestScope()
        var asked = ""
        val kit = kit(scope) { request ->
            if (request.method == "GET") HttpResponse(200, """"INNERTUBE_API_KEY":"KEY"""")
            else {
                asked = request.body.orEmpty()
                HttpResponse(200, """{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"https://manifest.example/hls.m3u8"}}""")
            }
        }
        var trailer: TrailerSummary? = null
        kit.trailer("dQw4w9WgXcQ", "fr", "CA") { result, error -> assertNull(error); trailer = result }
        scope.testScheduler.advanceUntilIdle()
        assertEquals("https://manifest.example/hls.m3u8", trailer!!.url)
        assertTrue(trailer!!.isHls)
        assertTrue("\"gl\":\"CA\"" in asked)

        kit.trailer("bad", "fr", "CA") { result, _ -> trailer = result }
        scope.testScheduler.advanceUntilIdle()
        assertNull(trailer!!.url)
        assertFalse(trailer!!.isHls)
        assertEquals("This trailer is no longer on YouTube.", trailer!!.error)
    }
}
