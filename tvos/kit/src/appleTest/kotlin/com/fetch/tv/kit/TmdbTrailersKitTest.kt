package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A title page's trailers on the Apple TV, as the Android TV picks them: TMDB's first, in the
 * profile's TMDB language (with its key from the website), then the addon's.
 */
class TmdbTrailersKitTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["movie"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val meta = """{"meta":{"id":"tt1","type":"movie","name":"One","trailers":[{"source":"addonTrail1","type":"Trailer"}]}}"""

    private class Network(val settings: String) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        var tmdbUp = true
        /** Whether TMDB's `find` knows tt1 yet. */
        var findKnows = true

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            val url = request.url
            if (url.startsWith("https://api.themoviedb.org/")) {
                if (!tmdbUp) return HttpResponse(500, "")
                return when {
                    "find/tt1" in url && findKnows -> HttpResponse(200, """{"movie_results":[{"id":11}],"tv_results":[]}""")
                    "find/tt1" in url -> HttpResponse(200, """{"movie_results":[],"tv_results":[]}""")
                    "movie/11/videos?language=fr&" in url -> HttpResponse(
                        200,
                        """{"results":[{"iso_639_1":"fr","key":"frTrailer01","site":"YouTube","type":"Trailer","official":true},
                            {"iso_639_1":"fr","key":"addonTrail1","site":"YouTube","type":"Teaser"}]}"""
                    )
                    else -> HttpResponse(404, "")
                }
            }
            return when (val path = url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                "/profiles/p1/addons" -> HttpResponse(200, """{"addons":[{"manifestUrl":"https://addon.example/manifest.json"}],"updatedAt":"x","version":2}""")
                "/profiles/p1/home-layout" -> HttpResponse(200, """{"rows":[],"version":0}""")
                "/profiles/p1/settings/tv" -> HttpResponse(200, settings)
                "/profiles/p1/provider-keys" -> HttpResponse(200, """{"keys":{"tmdb_api_key":"tmdb-key"},"readable":true,"version":1}""")
                "/devices/me/report" -> HttpResponse(200, "{}")
                else -> HttpResponse(404, """{"error":"$path"}""")
            }
        }

        fun tmdb() = sent.filter { it.url.startsWith("https://api.themoviedb.org/") }
    }

    private fun kit(scope: TestScope, network: Network, paired: Boolean = true): FetchKit {
        val secrets = MemorySecrets()
        if (paired) secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { url -> AddonHttpResponse(200, if (url.endsWith("manifest.json")) manifest else meta) }),
            scope, MemoryFiles(), secrets, network, "Apple TV", appVersion = "test"
        )
        // Paired, the addon comes from the profile; unpaired, it's installed here.
        if (paired) kit.sync("test") { _, error -> assertNull(error) } else kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        // A paired profile's addons load from its synced list.
        if (paired) kit.loadAddons { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.meta("movie", "tt1") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    private fun trailerIds(scope: TestScope, kit: FetchKit): List<String> {
        var ids: List<String>? = null
        kit.trailerIds("tt1") { result, error -> assertNull(error); ids = result }
        scope.testScheduler.advanceUntilIdle()
        return ids!!
    }

    private fun settings(useTrailers: Boolean) =
        """{"settings":{"features":{"tmdb_settings":{"tmdb_use_trailers":{"value":$useTrailers},"tmdb_language":{"value":"fr"}}}},"version":1}"""

    @Test
    fun `TMDB's trailers in the profile's language come first - then the addon's - once each`() {
        val scope = TestScope()
        val network = Network(settings(useTrailers = true))
        val kit = kit(scope, network)
        assertEquals(listOf("frTrailer01", "addonTrail1"), trailerIds(scope, kit))
        assertTrue(network.tmdb().any { "movie/11/videos?language=fr&" in it.url })

        // Kept for the session.
        val asked = network.tmdb().size
        trailerIds(scope, kit)
        assertEquals(asked, network.tmdb().size)
    }

    @Test
    fun `a title TMDB doesn't know yet is asked about again next time`() {
        val scope = TestScope()
        val network = Network(settings(useTrailers = true)).apply { findKnows = false }
        val kit = kit(scope, network)
        assertEquals(listOf("addonTrail1"), trailerIds(scope, kit))
        network.findKnows = true
        assertEquals(listOf("frTrailer01", "addonTrail1"), trailerIds(scope, kit))
    }

    @Test
    fun `only the addon's when the profile turns TMDB trailers off - unpaired - or when TMDB fails`() {
        val scope = TestScope()
        val off = Network(settings(useTrailers = false))
        assertEquals(listOf("addonTrail1"), trailerIds(scope, kit(scope, off)))
        assertTrue(off.tmdb().isEmpty())

        val unpaired = Network(settings(useTrailers = true))
        assertEquals(listOf("addonTrail1"), trailerIds(scope, kit(scope, unpaired, paired = false)))
        assertTrue(unpaired.tmdb().isEmpty())

        val down = Network(settings(useTrailers = true)).apply { tmdbUp = false }
        assertEquals(listOf("addonTrail1"), trailerIds(scope, kit(scope, down)))
    }
}
