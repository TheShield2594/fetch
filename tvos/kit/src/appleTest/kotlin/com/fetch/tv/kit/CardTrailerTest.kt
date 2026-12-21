package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Home's trailer in the focused card (the Android TV's `EXPANDED_CARD`): set on the website,
 * it plays in a catalog row's landscape card and never behind the hero.
 */
class CardTrailerTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["movie"],"idPrefixes":["tt"],"catalogs":[]}"""

    private class Website(val settings: String) : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse =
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

    private fun trailer(target: String, landscape: Boolean): HeroTrailerSummary {
        val settings = """{"settings":{"features":{"layout_settings":{
            "focused_poster_backdrop_trailer_enabled":{"type":"boolean","value":true},
            "focused_poster_backdrop_trailer_playback_target":{"type":"string","value":"$target"},
            "modern_landscape_posters_enabled":{"type":"boolean","value":$landscape}}}},"version":1}"""
        val scope = TestScope()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val kit = FetchKit(
            AddonClient(AddonTransport { AddonHttpResponse(200, manifest) }),
            scope, MemoryFiles(), secrets, Website(settings), "Apple TV", appVersion = "test"
        )
        kit.sync("test") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit.heroTrailer
    }

    @Test
    fun `set to the card it plays in a landscape card and not behind the hero`() {
        val shown = trailer("EXPANDED_CARD", landscape = true)
        assertTrue(shown.inCard)
        assertFalse(shown.enabled)
    }

    @Test
    fun `set to the card with posters it plays nowhere - a poster does not grow into a backdrop here`() {
        val shown = trailer("EXPANDED_CARD", landscape = false)
        assertFalse(shown.inCard)
        assertFalse(shown.enabled)
    }

    @Test
    fun `set to the hero it never plays in the card`() {
        val shown = trailer("HERO_MEDIA", landscape = true)
        assertFalse(shown.inCard)
    }
}
