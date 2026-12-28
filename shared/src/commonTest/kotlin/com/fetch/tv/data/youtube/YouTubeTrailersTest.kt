package com.fetch.tv.data.youtube

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class YouTubeTrailersTest {

    private fun visitor(id: String) = HttpResponse(200, """{"responseContext":{"visitorData":"$id"}}""")
    private val bot = HttpResponse(200, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""")
    private val hls = HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}"""))

    private fun ok(status: String = "OK", extra: String = "") = """{"playabilityStatus":{"status":"$status"}$extra}"""

    /** Answers visitor id requests in turn with [visitors] (the last one repeats), and player requests with [players]. */
    private class Fake(visitors: List<HttpResponse>, players: List<HttpResponse>) : HttpTransport {
        constructor(visitor: HttpResponse, players: List<HttpResponse>) : this(listOf(visitor), players)

        val sent = mutableListOf<HttpRequest>()
        val players get() = sent.filter { "/player?" in it.url }
        val idRequests get() = sent.count { it.url == YouTubeVisitorId.URL }
        private val ids = ArrayDeque(visitors)
        private val queue = ArrayDeque(players)
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            if (request.url != YouTubeVisitorId.URL) return queue.removeFirst()
            return if (ids.size > 1) ids.removeFirst() else ids.first()
        }
    }

    private var clock = 1_000_000L
    private fun trailers(http: HttpTransport) = YouTubeTrailers(http, now = { clock })

    @Test
    fun `the visionOS client's HLS manifest plays - asked with YouTube's visitor id`() = runTest {
        val http = Fake(
            visitor("VIS456"),
            listOf(HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://manifest.googlevideo.com/hls.m3u8"}"""))),
        )
        assertEquals(TrailerResult.Playable("https://manifest.googlevideo.com/hls.m3u8", isHls = true), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
        val player = http.sent.last()
        assertEquals("https://www.youtube.com/youtubei/v1/player?key=${YouTubeTrailers.API_KEY}", player.url)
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
    fun `the iOS client is asked when visionOS refuses - and the visitor id is asked for once`() = runTest {
        val http = Fake(
            visitor("VIS456"),
            listOf(
                HttpResponse(200, ok("UNPLAYABLE")),
                HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}""")),
                HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://second/hls.m3u8"}""")),
            ),
        )
        val trailers = trailers(http)
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(TrailerResult.Playable("https://second/hls.m3u8", true), trailers.resolve("aaaaaaaaaaa", "de", "DE"))
        assertEquals(1, http.sent.count { it.url == YouTubeVisitorId.URL })
    }

    @Test
    fun `without HLS the tallest plain MP4 plays - never a ciphered one or one needing the n transform`() = runTest {
        val formats = """"streamingData":{"formats":[
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":360,"url":"https://v/360.mp4"},
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":720,"url":"https://v/720.mp4?x=1&n=abc"},
            {"mimeType":"video/mp4; codecs=\"avc1\"","height":1080,"signatureCipher":"s=1"}]}"""
        val http = Fake(visitor("VIS456"), listOf(HttpResponse(200, ok(extra = ",$formats")), HttpResponse(200, ok("UNPLAYABLE"))))
        assertEquals(TrailerResult.Playable("https://v/360.mp4", isHls = false), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
    }

    @Test
    fun `the most specific refusal is reported`() = runTest {
        val region = ""","microformat":{"playerMicroformatRenderer":{"availableCountries":["US","CA"]}}"""
        val http = Fake(visitor("VIS456"), listOf(HttpResponse(200, ok("UNPLAYABLE")), HttpResponse(200, ok("UNPLAYABLE", region))))
        assertEquals(TrailerResult.Failed(TrailerFailure.REGION_BLOCKED), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
    }

    @Test
    fun `every client asking to sign in asks for a new visitor id once`() = runTest {
        val login = HttpResponse(200, ok("LOGIN_REQUIRED"))
        val http = Fake(visitor("VIS456"), listOf(login, login, login, login))
        assertEquals(TrailerResult.Failed(TrailerFailure.SIGN_IN_REQUIRED), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(2, http.sent.count { it.url == YouTubeVisitorId.URL })
    }

    @Test
    fun `a 429 pauses YouTube for a while without asking again`() = runTest {
        val http = Fake(visitor("VIS456"), listOf(HttpResponse(429, "")))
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
    fun `without a visitor id the player is still asked`() = runTest {
        val http = Fake(HttpResponse(503, ""), listOf(HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://h"}"""))))
        trailers(http).resolve("dQw4w9WgXcQ", "de", "DE")
        assertEquals("https://www.youtube.com/youtubei/v1/player?key=${YouTubeTrailers.API_KEY}", http.sent.last().url)
        assertEquals(null, http.sent.last().headers["x-goog-visitor-id"])
    }

    @Test
    fun `a client that fails leaves the other to try - and a plain MP4 already found still plays`() = runTest {
        val hls = HttpResponse(200, ok(extra = ""","streamingData":{"hlsManifestUrl":"https://ios/hls.m3u8"}"""))
        assertEquals(
            TrailerResult.Playable("https://ios/hls.m3u8", true),
            trailers(Fake(visitor("VIS456"), listOf(HttpResponse(500, ""), hls))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        assertEquals(
            TrailerResult.Playable("https://ios/hls.m3u8", true),
            trailers(Fake(visitor("VIS456"), listOf(HttpResponse(200, "not json"), hls))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        val mp4 = HttpResponse(200, ok(extra = ""","streamingData":{"formats":[{"mimeType":"video/mp4","height":360,"url":"https://v/360.mp4"}]}"""))
        assertEquals(
            TrailerResult.Playable("https://v/360.mp4", false),
            trailers(Fake(visitor("VIS456"), listOf(mp4, HttpResponse(500, "")))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
        // Both failing is the network's fault.
        assertEquals(
            TrailerResult.Failed(TrailerFailure.FAILED),
            trailers(Fake(visitor("VIS456"), listOf(HttpResponse(500, ""), HttpResponse(502, "")))).resolve("dQw4w9WgXcQ", "de", "DE"),
        )
    }

    @Test
    fun `a bot check is retried with a new visitor id - which later plays keep`() = runTest {
        val http = Fake(listOf(visitor("OLD"), visitor("NEW")), listOf(bot, hls, hls))
        val trailers = trailers(http)
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(listOf<String?>("OLD", "NEW", "NEW"), http.players.map { it.headers["x-goog-visitor-id"] })
        assertEquals(2, http.idRequests)
    }

    @Test
    fun `two new ids refused ask the other client - and all refused pause YouTube`() = runTest {
        val ids = listOf(visitor("A"), visitor("B"), visitor("C"), visitor("D"))
        val other = Fake(ids, listOf(bot, bot, bot, hls))
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers(other).resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(listOf<String?>("A", "B", "C", "C"), other.players.map { it.headers["x-goog-visitor-id"] })

        val http = Fake(ids, listOf(bot, bot, bot, bot, hls))
        val refused = trailers(http)
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), refused.resolve("dQw4w9WgXcQ", "de", "DE"))
        val asked = http.sent.size
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), refused.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(asked, http.sent.size)
        // Once the pause is over it starts from a new id, not the refused one.
        clock += YouTubeTrailers.BASE_COOLDOWN_MS
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), refused.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals("D", http.sent.last().headers["x-goog-visitor-id"])
    }

    @Test
    fun `a bot check without a new id to be had asks each client once more at most`() = runTest {
        val http = Fake(HttpResponse(429, ""), listOf(bot, bot, bot))
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), trailers(http).resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(3, http.players.size)
    }

    @Test
    fun `a failed request for a new id leaves the other client to try`() = runTest {
        val fake = Fake(visitor("A"), listOf(bot, bot, hls))
        val offline = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                if (request.url == YouTubeVisitorId.URL && fake.idRequests == 1) error("offline")
                return fake.execute(request)
            }
        }
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers(offline).resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(listOf<String?>("A", "A", "A"), fake.players.map { it.headers["x-goog-visitor-id"] })
    }

    @Test
    fun `after a pause the refused id isn't used - even when no new one can be had`() = runTest {
        val http = Fake(listOf(visitor("A"), visitor("B"), visitor("C"), HttpResponse(503, "")), listOf(bot, bot, bot, bot, hls))
        val trailers = trailers(http)
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        clock += YouTubeTrailers.BASE_COOLDOWN_MS
        assertEquals(TrailerResult.Playable("https://ios/hls.m3u8", true), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertEquals(listOf<String?>("A", "B", "C", "C", null), http.players.map { it.headers["x-goog-visitor-id"] })
    }

    @Test
    fun `a refusal pauses at once while another play waits for an id`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val fake = Fake(listOf(visitor("A"), visitor("B"), visitor("C")), listOf(hls, bot, bot, bot, bot))
        var holdNextId = false
        val http = object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                if (request.url == YouTubeVisitorId.URL && holdNextId) { holdNextId = false; gate.await() }
                val last = "/player?" in request.url && fake.players.size == 4
                if (last) {
                    // Another play finds the id expired and holds the lock on its request for one.
                    clock += 4 * 60 * 60 * 1000L
                    holdNextId = true
                    other = launch { trailers.resolve("aaaaaaaaaaa", "de", "DE") }
                    yield()
                }
                return fake.execute(request)
            }
            var other: Job? = null
            lateinit var trailers: YouTubeTrailers
        }
        val trailers = trailers(http).also { http.trailers = it }
        trailers.resolve("dQw4w9WgXcQ", "de", "DE")
        assertEquals(TrailerResult.Failed(TrailerFailure.RATE_LIMITED), trailers.resolve("dQw4w9WgXcQ", "de", "DE"))
        assertTrue(http.other!!.isActive)
        http.other!!.cancelAndJoin()
    }

    @Test
    fun `the visitor id is read from the endpoint's answer`() {
        assertEquals("Cgt%3D", YouTubeVisitorId.parse("""{"responseContext": {"visitorData": "Cgt%3D"}}"""))
        assertEquals(null, YouTubeVisitorId.parse("""{"responseContext":{}}"""))
        assertEquals(null, YouTubeVisitorId.parse("<html>sorry</html>"))
    }

    @Test
    fun `a malformed id isn't sent`() = runTest {
        val http = Fake(visitor("VIS456"), emptyList())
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
    fun `video ids are checked`() {
        assertTrue(YouTubeTrailers.isVideoId("dQw4w9WgXcQ"))
        assertFalse(YouTubeTrailers.isVideoId("dQw4w9WgXc"))
        assertFalse(YouTubeTrailers.isVideoId("dQw4w9WgXc!"))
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
