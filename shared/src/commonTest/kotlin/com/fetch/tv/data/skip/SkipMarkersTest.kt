package com.fetch.tv.data.skip

import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkipMarkersTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private fun body(request: HttpRequest): JsonObject = Json.parseToJsonElement(request.body.orEmpty()).jsonObject

    @Test
    fun `the target takes the IMDb id from the video then the title`() {
        assertEquals(SkipMarkerTarget("tt1", 2, 3), SkipMarkerRules.target("tt1", "tt1:2:3", null, isMovie = false, season = 2, episode = 3))
        assertEquals(SkipMarkerTarget("tt9", 1, 4), SkipMarkerRules.target("kitsu:5", "kitsu:5:4", "tt9", isMovie = false, season = 1, episode = 4))
        assertEquals(SkipMarkerTarget("tt7", null, null), SkipMarkerRules.target("tt7", "tt7", null, isMovie = true, season = null, episode = null))
    }

    @Test
    fun `no IMDb id or no episode number means no target`() {
        assertNull(SkipMarkerRules.target("kitsu:5", "kitsu:5:4", null, isMovie = false, season = 1, episode = 4))
        assertNull(SkipMarkerRules.target("kitsu:5", "kitsu:5:4", "not-imdb", isMovie = false, season = 1, episode = 4))
        assertNull(SkipMarkerRules.target("tt1", "tt1", null, isMovie = false, season = null, episode = null))
    }

    @Test
    fun `the first press records the start and the next sends it`() {
        assertEquals(SkipMarkerRules.Press.Start(10.0), SkipMarkerRules.press(null, 10.0))
        assertEquals(SkipMarkerRules.Press.Submit(10.0, 80.0), SkipMarkerRules.press(10.0, 80.0))
        // Back before the start: that's the new start.
        assertEquals(SkipMarkerRules.Press.Start(5.0), SkipMarkerRules.press(10.0, 5.0))
    }

    @Test
    fun `episodes mark the intro and movies the credits`() {
        assertEquals(SkipSegmentKind.INTRO, SkipMarkerRules.markedKind(isMovie = false))
        assertEquals(SkipSegmentKind.MOVIE_CREDITS, SkipMarkerRules.markedKind(isMovie = true))
        assertEquals("Mark intro start", SkipMarkerRules.markLabel(isMovie = false, marking = false))
        assertEquals("Mark credits end", SkipMarkerRules.markLabel(isMovie = true, marking = true))
        assertEquals("outro", SkipMarkerRules.submissionType(SkipSegmentKind.MOVIE_CREDITS, isMovie = true))
        assertNull(SkipMarkerRules.submissionType(SkipSegmentKind.INTRO, isMovie = true))
    }

    @Test
    fun `only AniSkip markers with an id can be reported`() {
        assertTrue(SkipMarkerRules.canReport(SkipSegment(SkipSegmentKind.INTRO, 1.0, 2.0, AniSkipSegments.PROVIDER, sourceId = "abc-1")))
        assertFalse(SkipMarkerRules.canReport(SkipSegment(SkipSegmentKind.INTRO, 1.0, 2.0, AniSkipSegments.PROVIDER)))
        assertFalse(SkipMarkerRules.canReport(SkipSegment(SkipSegmentKind.INTRO, 1.0, 2.0, IntroDbSegments.PROVIDER, sourceId = "x")))
    }

    @Test
    fun `a server is normalised as the Android TV does`() {
        assertEquals("https://introdb.example.com/", SkipMarkerRules.normalizeServer(" introdb.example.com "))
        assertEquals("http://10.0.0.2:8080/api/", SkipMarkerRules.normalizeServer("http://10.0.0.2:8080/api//"))
        assertNull(SkipMarkerRules.normalizeServer("ftp://x.com"))
        assertNull(SkipMarkerRules.normalizeServer("https://"))
        assertNull(SkipMarkerRules.normalizeServer(""))
        assertNull(SkipMarkerRules.normalizeServer("https://introdb.example/api/#settings"))
        assertNull(SkipMarkerRules.normalizeServer("https://introdb.example/api?x=1"))
    }

    @Test
    fun `an episode's marker goes to IntroDB's submit with the key`() = runTest {
        val fake = Fake { HttpResponse(201, "{}") }
        val ok = IntroDbSegments(fake).submit(" idb_key ", SkipMarkerTarget("tt1", 2, 3), SkipSegmentKind.INTRO, 12.5, 80.0)
        assertTrue(ok)
        val request = fake.sent.single()
        assertEquals("POST", request.method)
        assertEquals(IntroDbSegments.DEFAULT_URL + "submit", request.url)
        assertEquals("idb_key", request.headers["X-API-Key"])
        val sent = body(request)
        assertEquals(JsonPrimitive("intro"), sent["segment_type"])
        assertEquals(JsonPrimitive("tt1"), sent["imdb_id"])
        assertEquals(JsonPrimitive(2), sent["season"])
        assertEquals(JsonPrimitive(3), sent["episode"])
        assertEquals(JsonPrimitive(12.5), sent["start_sec"])
        assertEquals(JsonPrimitive(80.0), sent["end_sec"])
        assertNull(sent["is_movie"])
    }

    @Test
    fun `a movie's credits go as is_movie outro to the server set`() = runTest {
        val fake = Fake { HttpResponse(200, "") }
        var server = "https://one.example/"
        val introDb = IntroDbSegments(fake) { server }
        server = "https://two.example/api"
        assertTrue(introDb.submit("k", SkipMarkerTarget("tt7", null, null), SkipSegmentKind.MOVIE_CREDITS, 6000.0, 6300.0))
        val request = fake.sent.single()
        assertEquals("https://two.example/api/submit", request.url)
        assertEquals(JsonPrimitive("outro"), body(request)["segment_type"])
        assertEquals(JsonPrimitive(true), body(request)["is_movie"])
    }

    @Test
    fun `a marker isn't sent without a key or with an end before its start`() = runTest {
        val fake = Fake { HttpResponse(200, "") }
        val introDb = IntroDbSegments(fake)
        assertFalse(introDb.submit(" ", SkipMarkerTarget("tt1", 1, 1), SkipSegmentKind.INTRO, 1.0, 2.0))
        assertFalse(introDb.submit("k", SkipMarkerTarget("tt1", 1, 1), SkipSegmentKind.INTRO, 5.0, 5.0))
        assertFalse(introDb.submit("k", SkipMarkerTarget("tt1", null, null), SkipSegmentKind.INTRO, 1.0, 2.0))
        assertTrue(fake.sent.isEmpty())
    }

    @Test
    fun `a refused or failed submit is false`() = runTest {
        assertFalse(IntroDbSegments(Fake { HttpResponse(401, "") }).submit("k", SkipMarkerTarget("tt1", 1, 1), SkipSegmentKind.INTRO, 1.0, 2.0))
        assertFalse(IntroDbSegments(Fake { error("offline") }).submit("k", SkipMarkerTarget("tt1", 1, 1), SkipSegmentKind.INTRO, 1.0, 2.0))
    }

    @Test
    fun `a wrong AniSkip marker is downvoted`() = runTest {
        val fake = Fake { HttpResponse(200, "") }
        val sources = SkipSegmentSources(IntroDbSegments(fake), AniSkipSegments(fake), AnimeSkipSegments(fake), null)
        assertTrue(sources.reportWrong(SkipSegment(SkipSegmentKind.INTRO, 1.0, 90.0, AniSkipSegments.PROVIDER, sourceId = "6b1a-22")))
        val request = fake.sent.single()
        assertEquals(AniSkipSegments.DEFAULT_URL + "skip-times/6b1a-22/votes", request.url)
        assertEquals(JsonPrimitive("downvote"), body(request)["voteType"])
        // IntroDB's markers can't be reported from the player.
        assertFalse(sources.reportWrong(SkipSegment(SkipSegmentKind.INTRO, 1.0, 90.0, IntroDbSegments.PROVIDER)))
        assertFalse(AniSkipSegments(fake).reportWrong("../x"))
        assertEquals(1, fake.sent.size)
    }

    @Test
    fun `a sent marker makes the title's next lookup ask again`() = runTest {
        val fake = Fake { request ->
            if (request.method == "POST") HttpResponse(201, "") else HttpResponse(200, """{"intro":{"start_sec":1,"end_sec":2}}""")
        }
        val sources = SkipSegmentSources(IntroDbSegments(fake), AniSkipSegments(fake), AnimeSkipSegments(fake), null)
        sources.segments("tt1", "tt1:1:1", 1, 1, isMovie = false)
        sources.segments("tt1", "tt1:1:1", 1, 1, isMovie = false)
        assertEquals(1, fake.sent.size)
        assertTrue(sources.submitMarker("k", "tt1", SkipMarkerTarget("tt1", 1, 1), SkipSegmentKind.INTRO, 1.0, 30.0))
        sources.segments("tt1", "tt1:1:1", 1, 1, isMovie = false)
        assertEquals(3, fake.sent.count { it.method == "GET" } + fake.sent.count { it.method == "POST" })
        assertEquals(2, fake.sent.count { it.method == "GET" })
    }
}
