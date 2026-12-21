package com.fetch.tv.data.youtube

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouTubeTrailersTest {

    private val watchPage = """<script>ytcfg.set({"INNERTUBE_API_KEY":"KEY123","VISITOR_DATA":"VIS456"})</script>"""

    private fun ok(status: String = "OK", extra: String = "") = """{"playabilityStatus":{"status":"$status"}$extra}"""

    /** Answers the watch page with [watch], then each player request in turn with [players]. */
    private class Fake(val watch: HttpResponse, players: List<HttpResponse>) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        private val queue = ArrayDeque(players)
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return if (request.method == "GET") watch else queue.removeFirst()
        }
    }

    private var clock = 1_000_000L
    private fun trailers(http: HttpTransport) = YouTubeTrailers(http, now = { clock })

    @Test
    fun `the visionOS client's HLS manifest plays - asked with the watch page's key and visitor id`() = runTest {
        val http = Fake(
            HttpResponse(200, watchPage),
            listOf(HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/hls.m3u8"}"""))),
        )
        assertEquals(TrailerResult.Playable("https://manifest.googlevideo.com/hls.m3u8", isHls = true), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
        val player = http.sent.last()
        assertEquals("https://www.youtube.com/youtubei/v1/player?key=KEY123", player.url)
        assertEquals("VIS456", player.headers["x-goog-visitor-id"])
        assertEquals("101", player.headers["x-youtube-client-name"])
        val client = Json.parseToJsonElement(player.body!!).jsonObject["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("\"VISIONOS\"", client["clientName"].toString())
        assertEquals("\"de\"", client["hl"].toString())
        assertEquals("\"DE\"", client["gl"].toString())
        // No account reaches YouTube.
        assertFalse(http.sent.any { "authorization" in it.headers.keys.map(String::lowercase) || "cookie" in it.headers.keys.map(String::lowercase) })
    }

    @Test
    fun `the iOS client is asked when visionOS refuses - and the watch page is read once`() = runTest {
        val http = Fake(
            HttpResponse(200, watchPage),
            listOf(
                HttpResponse(200, ok("UNPLAYABLE")),
                HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}""")),
                HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://second/hls.m3u8"}""")),
            ),
        )
        val trailers = trailers(http)
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(TrailerResult.Playable("https://second/hls.m3u8", true), trailers.resolve("aaaaaaaaaaa", "de", "DE"))
        assertEquals(1, http.sent.count { it.method == "GET" })
    }

    @Test
    fun `without HLS the tallest plain MP4 plays - never a ciphered one or one needing the n transform`() = runTest {
        val formats = """"streamingData":{"formats":[
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":360,"url":"https://v/360.mp4"},
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":720,"url":"https://v/720.mp4?x=1&n=abc"},
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"signatureCipher":"s=1"}]}"""
        val http = Fake(HttpResponse(200, watchPage), listOf(HttpResponse(200, ok(extra = ",$formats")), HttpResponse(200, ok("UNPLAYABLE"))))
        assertEquals(TrailerResult.Playable("https://v/360.mp4", isHls = false), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
    }

    @Test
    fun `the most specific refusal is reported`() = runTest {
        val region = ""","microformat":{"playerMicroformatRenderer":{"availableCountries":["US","CA"]}}"""
        val http = Fake(HttpResponse(200, watchPage), listOf(HttpResponse(200, ok("UNPLAYABLE")), HttpResponse(200, ok("UNPLAYABLE", region))))
        assertEquals(TrailerResult.Failed(TrailerFailure.REGION_BLOCKED), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
    }

    @Test
    fun `every client asking to sign in reads a fresh watch page once`() = runTest {
        val login = HttpResponse(200, ok("LOGIN_REQUIRED"))
        val http = Fake(HttpResponse(200, watchPage), listOf(login, login, login, login))
        assertEquals(TrailerResult.Failed(TrailerFailure.SIGN_IN_REQUIRED), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(2, http.sent.count { it.method == "GET" })
    }

    @Test
    fun `a 429 pauses YouTube for a while without asking again`() = runTest {
        val http = Fake(HttpResponse(200, watchPage), listOf(HttpResponse(429, "")))
        val trailers = trailers(http)
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        val asked = http.sent.size
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(asked, http.sent.size)
        clock += YouTubeTrailers.BASE_COOLDOWN_MS
        // Paused no more: it asks again (and the fake has nothing left to answer: a failed attempt).
        assertEquals(TrailerResult.Failed(TrailerFailure.FAILED), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertTrue(http.sent.size > asked)
    }

    @Test
    fun `a watch page that can't be read falls back to the published key`() = runTest {
        val http = Fake(HttpResponse(503, ""), listOf(HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://h"}"""))))
        trailers(http).resolve("dQw4w9WgXcQ", "de", "DE")
        assertEquals("https://www.youtube.com/youtubei/v1/player?key=${YouTubeTrailers.FALLBACK_API_KEY}", http.sent.last().url)
        assertEquals(null, http.sent.last().headers["x-goog-visitor-id"])
    }

    @Test
    fun `a client that fails leaves the other to try - and a plain MP4 already found still plays`() = runTest {
        val hls = HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}"""))
        assertEquals(
            TrailerResult.Playable("https://ios/hls.m3u8", true),
            trailers(Fake(HttpResponse(200, watchPage), listOf(HttpResponse(500, ""), hls))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        assertEquals(
            TrailerResult.Playable("https://ios/hls.m3u8", true),
            trailers(Fake(HttpResponse(200, watchPage), listOf(HttpResponse(200, "not json"), hls))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        val mp4 = HttpResponse(200, ok(extra = ""","streamingData":{"formats":[{"mimeType":"video/mp4","height":360,"url":"https://v/360.mp4"}]}"""))
        assertEquals(
            TrailerResult.Playable("https://v/360.mp4", false),
            trailers(Fake(HttpResponse(200, watchPage), listOf(mp4, HttpResponse(500, "")))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        // Both failing is the network's fault.
        assertEquals(
            TrailerResult.Failed(TrailerFailure.FAILED),
            trailers(Fake(HttpResponse(200, watchPage), listOf(HttpResponse(500, ""), HttpResponse(502, "")))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
    }

    @Test
    fun `one client turned away as a bot leaves the other to try - both pause YouTube`() = runTest {
        val bot = HttpResponse(200, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
        val hls = HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}"""))
        val trailers = trailers(Fake(HttpResponse(200, watchPage), listOf(bot, hls, hls)))
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        // No pause followed: the next one is asked.
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))

        val http = Fake(HttpResponse(200, watchPage), listOf(bot, bot))
        val refused = trailers(http)
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), refused.resolve("dQw4w9WgXcQ", "de", "DE"))
        val asked = http.sent.size
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), refused.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(asked, http.sent.size)
    }

    @Test
    fun `a malformed id isn't sent`() = runTest {
        val http = Fake(HttpResponse(200, watchPage), emptyList())
        assertEquals(TrailerResult.Failed(TrailerFailure.UNAVAILABLE), trailers(http).resolve("not an id", "de", "DE"))
        assertTrue(http.sent.isEmpty())
    }

    @Test
    fun `refusals are classified by status first - then the reason's words`() {
        fun failure(body: String) = YouTubeTrailers.failureFor(Json.parseToJsonElement(body).jsonObject, "US")
        assertEquals(null, failure(ok()))
        assertEquals(TrailerFailure.LIVE_NOT_STARTED, failure(ok("LIVE_STREAM_OFFLINE")))
        assertEquals(TrailerFailure.AGE_RESTRICTED, failure("""{"playabilityStatus":{"status":"UNPLAYABLE","desktopLegacyAgeGateReason":1}}"""))
        assertEquals(TrailerFailure.RATE_LIMITED, failure("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}"""))
        assertEquals(TrailerFailure.SIGN_IN_REQUIRED, failure("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Bitte melde dich an"}}"""))
        assertEquals(TrailerFailure.SIGN_IN_REQUIRED, failure("""{"playabilityStatus":{"status":"ERROR","reason":"This video is private"}}"""))
        assertEquals(TrailerFailure.UNAVAILABLE, failure("""{"playabilityStatus":{"status":"ERROR","reason":"Video unavailable"}}"""))
        // "bottle" isn't "bot".
        assertEquals(TrailerFailure.SIGN_IN_REQUIRED, failure("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"bottle"}}"""))
    }

    @Test
    fun `video ids and page values are read without regular expressions`() {
        assertTrue(YouTubeTrailers.isVideoId("dQw4w9WgXcQ"))
        assertFalse(YouTubeTrailers.isVideoId("dQw4w9WgXc"))
        assertFalse(YouTubeTrailers.isVideoId("dQw4w9WgXc!"))
        assertEquals("KEY123", YouTubeTrailers.quoted(watchPage, "\"INNERTUBE_API_KEY\":\""))
        assertEquals(null, YouTubeTrailers.quoted(watchPage, "\"MISSING\":\""))
    }

    @Test
    fun `the Trailer button is on unless the profile turned it off`() {
        fun enabled(body: String) = SyncedTrailerButton.enabled(Json.parseToJsonElement(body).jsonObject)
        assertTrue(enabled("{}"))
        assertTrue(enabled("""{"features":{"layout_settings":{"detail_page_trailer_button_enabled":{"value":true}}}}"""))
        assertFalse(enabled("""{"features":{"layout_settings":{"detail_page_trailer_button_enabled":{"value":false}}}}"""))
    }

    @Test
    fun `trailer autoplay follows the profile's trailer settings - and the TV's defaults without them`() {
        fun of(body: String) = SyncedTrailerAutoplay.of(Json.parseToJsonElement(body).jsonObject)
        assertEquals(TrailerAutoplay(enabled = true, delaySeconds = 7, playInBackground = false, pauseOnScroll = true), of("{}"))
        val set = of(
            """{"features":{"trailer_settings":{"trailer_enabled":{"type":"boolean","value":false},
               "trailer_delay_seconds":{"type":"int","value":10},"trailer_play_in_background":{"type":"boolean","value":true},
               "trailer_pause_on_scroll":{"type":"boolean","value":false}}}}"""
        )
        assertEquals(TrailerAutoplay(enabled = false, delaySeconds = 10, playInBackground = true, pauseOnScroll = false), set)
        assertEquals(0, of("""{"features":{"trailer_settings":{"trailer_delay_seconds":{"value":-4}}}}""").delaySeconds)
    }

    @Test
    fun `the hero trailer is off and muted unless the profile says otherwise`() {
        fun of(body: String) = SyncedHeroTrailer.of(Json.parseToJsonElement(body).jsonObject)
        assertEquals(HeroTrailer(enabled = false, muted = true), of("{}"))
        val on = """{"features":{"layout_settings":{"focused_poster_backdrop_trailer_enabled":{"value":true},
            "focused_poster_backdrop_trailer_muted":{"value":false}}}}"""
        assertEquals(HeroTrailer(enabled = true, muted = false), of(on))
        val inCard = """{"features":{"layout_settings":{"focused_poster_backdrop_trailer_enabled":{"value":true},
            "focused_poster_backdrop_trailer_playback_target":{"value":"EXPANDED_CARD"}}}}"""
        assertEquals(HeroTrailer(enabled = false, muted = true, inCard = true), of(inCard))
        val cardOff = inCard.replace("\"value\":true", "\"value\":false")
        assertEquals(HeroTrailer(enabled = false, muted = true, inCard = false), of(cardOff))
    }
}
