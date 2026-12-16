package com.fetch.tv.data.skip

import com.fetch.tv.core.player.SkipSegmentKind
import com.fetch.tv.data.anime.SimklAnimeIds
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkipSegmentSourcesTest {

    private class Fake(val wait: (HttpRequest) -> Long = { 0L }, val answer: (HttpRequest) -> HttpResponse?) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            delay(wait(request))
            return answer(request) ?: HttpResponse(404, "")
        }
    }

    private fun sources(http: HttpTransport, simklId: String = "") = SkipSegmentSources(
        IntroDbSegments(http),
        AniSkipSegments(http),
        AnimeSkipSegments(http),
        SimklAnimeIds(http, simklId, "test").takeIf { it.available },
    )

    @Test
    fun `an episode with an IMDb id reads IntroDB's intro recap and credits`() = runTest {
        val fake = Fake { request ->
            if (request.url.startsWith(IntroDbSegments.DEFAULT_URL + "segments?imdb_id=tt0903747&season=1&episode=2")) HttpResponse(
                200,
                """{"intro":{"start_sec":10,"end_sec":70.5},"recap":{"start_ms":0,"end_ms":9000},"outro":{"start_sec":2500,"end_sec":2400}}"""
            ) else null
        }
        val found = sources(fake).segments("tt0903747", "tt0903747:1:2", 1, 2, isMovie = false)
        assertEquals(
            listOf(
                SkipSegment(SkipSegmentKind.INTRO, 10.0, 70.5, IntroDbSegments.PROVIDER),
                SkipSegment(SkipSegmentKind.RECAP, 0.0, 9.0, IntroDbSegments.PROVIDER),
            ),
            found
        )
    }

    @Test
    fun `a movie's credits jump to the post-credits scene after them`() = runTest {
        val fake = Fake { request ->
            if ("is_movie=true" in request.url) HttpResponse(
                200,
                """{"outro":{"start_sec":6000,"end_sec":6300},"post_credits":{"start_sec":6400,"end_sec":6500}}"""
            ) else null
        }
        val found = sources(fake).segments("tt0848228", null, null, null, isMovie = true)
        assertEquals(6400.0, found.first { it.kind == SkipSegmentKind.MOVIE_CREDITS }.targetSec)
        assertTrue(found.any { it.kind == SkipSegmentKind.POST_CREDITS })
    }

    @Test
    fun `a failed lookup is asked again but an answer is kept`() = runTest {
        var up = false
        val fake = Fake { if (up) HttpResponse(200, """{"intro":{"start_sec":1,"end_sec":2}}""") else HttpResponse(503, "") }
        val sources = sources(fake)
        assertEquals(emptyList(), sources.segments("tt1", null, 1, 1, isMovie = false))
        up = true
        assertEquals(1, sources.segments("tt1", null, 1, 1, isMovie = false).size)
        sources.segments("tt1", null, 1, 1, isMovie = false)
        assertEquals(2, fake.sent.size)
    }

    @Test
    fun `an anime episode merges IntroDB then Anime-Skip then AniSkip`() = runTest {
        val fake = Fake { request ->
            val url = request.url
            when {
                url.startsWith("https://api.simkl.com/search/id") -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":99}}]""")
                url.startsWith("https://api.simkl.com/anime/episodes/99") ->
                    HttpResponse(200, """[{"episode":3,"tvdb":{"season":1,"episode":3}}]""")
                url.startsWith("https://api.simkl.com/anime/99") ->
                    HttpResponse(200, """{"ids":{"mal":"5114","anilist":5114,"imdb":"tt1355642"},"season":1}""")
                url.startsWith(IntroDbSegments.DEFAULT_URL) -> HttpResponse(200, """{"recap":{"start_sec":0,"end_sec":30}}""")
                url.startsWith(AniSkipSegments.DEFAULT_URL + "skip-times/5114/3") -> HttpResponse(
                    200,
                    """{"found":true,"results":[{"interval":{"startTime":90,"endTime":180},"skipType":"op","skipId":"a1"},
                       {"interval":{"startTime":1300,"endTime":1390},"skipType":"ed","skipId":"a2"}]}"""
                )
                url == AnimeSkipSegments.DEFAULT_URL + "graphql" && "findShowsByExternalId" in request.body!! ->
                    HttpResponse(200, """{"data":{"findShowsByExternalId":[{"id":"show-1"}]}}""")
                url == AnimeSkipSegments.DEFAULT_URL + "graphql" -> HttpResponse(
                    200,
                    """{"data":{"findEpisodesByShowId":[{"season":"1","number":"3","timestamps":[
                       {"at":85,"type":{"name":"Intro"}},{"at":175,"type":{"name":"Canon"}}]}]}}"""
                )
                else -> null
            }
        }
        val found = sources(fake, simklId = "client").segments("kitsu:1376", "kitsu:1376:3", null, null, isMovie = false, animeSkipClientId = "cid")
        assertEquals(
            listOf(
                SkipSegment(SkipSegmentKind.RECAP, 0.0, 30.0, IntroDbSegments.PROVIDER),
                SkipSegment(SkipSegmentKind.INTRO, 85.0, 175.0, AnimeSkipSegments.PROVIDER),
                SkipSegment(SkipSegmentKind.OUTRO, 1300.0, 1390.0, AniSkipSegments.PROVIDER, sourceId = "a2"),
            ),
            found
        )
        assertEquals("cid", fake.sent.first { it.url.endsWith("graphql") }.headers["X-Client-ID"])
    }

    @Test
    fun `an IMDb episode whose season Simkl can't place gets no anime markers`() = runTest {
        val fake = Fake { request ->
            val url = request.url
            when {
                url.startsWith("https://api.simkl.com/search/id") -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":99}}]""")
                // The show's entry is season 1's, has no sibling for season 2 and no mapping for it.
                url.startsWith("https://api.simkl.com/anime/episodes/99") ->
                    HttpResponse(200, """[{"episode":3,"tvdb":{"season":1,"episode":3}}]""")
                url.startsWith("https://api.simkl.com/anime/99") ->
                    HttpResponse(200, """{"ids":{"mal":"5114","anilist":5114},"season":1}""")
                url.startsWith(IntroDbSegments.DEFAULT_URL) -> HttpResponse(200, """{"intro":{"start_sec":10,"end_sec":70}}""")
                else -> null
            }
        }
        val found = sources(fake, simklId = "client").segments("tt1355642", "tt1355642:2:3", 2, 3, isMovie = false, animeSkipClientId = "cid")
        assertEquals(listOf(SkipSegment(SkipSegmentKind.INTRO, 10.0, 70.0, IntroDbSegments.PROVIDER)), found)
        assertTrue(fake.sent.none { it.url.startsWith(AniSkipSegments.DEFAULT_URL) || it.url.endsWith("graphql") })
    }

    @Test
    fun `an addon's own id reaches IntroDB through the title's IMDb id`() = runTest {
        val fake = Fake { request ->
            if (request.url.startsWith(IntroDbSegments.DEFAULT_URL + "segments?imdb_id=tt0903747&season=1&episode=2")) HttpResponse(
                200,
                """{"intro":{"start_sec":10,"end_sec":70}}"""
            ) else null
        }
        val found = sources(fake).segments("custom:123", "custom:123:1:2", 1, 2, isMovie = false, imdbId = "tt0903747")
        assertEquals(listOf(SkipSegment(SkipSegmentKind.INTRO, 10.0, 70.0, IntroDbSegments.PROVIDER)), found)
    }

    @Test
    fun `a slow Simkl and a slow AniSkip share one deadline and keep IntroDB's answer`() = runTest {
        val fake = Fake(wait = { if (it.url.startsWith("https://api.simkl.com/")) 3_000L else if (it.url.startsWith(AniSkipSegments.DEFAULT_URL)) 6_000L else 0L }) { request ->
            val url = request.url
            when {
                url.startsWith("https://api.simkl.com/search/id") -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":99}}]""")
                url.startsWith("https://api.simkl.com/anime/99") -> HttpResponse(200, """{"ids":{"mal":"5114"},"season":1}""")
                url.startsWith(IntroDbSegments.DEFAULT_URL) -> HttpResponse(200, """{"intro":{"start_sec":10,"end_sec":70}}""")
                url.startsWith(AniSkipSegments.DEFAULT_URL) -> HttpResponse(
                    200,
                    """{"found":true,"results":[{"interval":{"startTime":1300,"endTime":1390},"skipType":"ed","skipId":"a2"}]}"""
                )
                else -> null
            }
        }
        val found = sources(fake, simklId = "client").segments("tt1355642", "tt1355642:1:3", 1, 3, isMovie = false)
        // Simkl's two calls (6 s) then AniSkip (6 s) would take 12 s: AniSkip is dropped at 10 s, IntroDB kept.
        assertEquals(listOf(SkipSegment(SkipSegmentKind.INTRO, 10.0, 70.0, IntroDbSegments.PROVIDER)), found)
        assertTrue(testScheduler.currentTime <= SkipSegmentSources.PROVIDER_TIMEOUT_MS)
    }

    @Test
    fun `without Simkl or an Anime-Skip id only IntroDB is asked`() = runTest {
        val fake = Fake { null }
        assertEquals(emptyList(), sources(fake).segments("kitsu:1", "kitsu:1:1", null, null, isMovie = false, animeSkipClientId = "cid"))
        assertTrue(fake.sent.isEmpty())
        sources(fake).segments("tt5", null, 1, 1, isMovie = false, animeSkipClientId = null)
        assertTrue(fake.sent.all { it.url.startsWith(IntroDbSegments.DEFAULT_URL) })
    }

    @Test
    fun `Anime-Skip's marks run to the next one and the last to the end`() {
        val segments = AnimeSkipSegments.timestampsToSegments(listOf(300.0 to "Credits", 0.0 to "Recap", 40.0 to "New Intro", 120.0 to "Canon"))
        assertEquals(listOf(SkipSegmentKind.RECAP, SkipSegmentKind.INTRO, SkipSegmentKind.OUTRO), segments.map { it.kind })
        assertEquals(120.0, segments[1].endSec)
        assertEquals(SkipSegment.OPEN_END, segments[2].endSec)
    }

    @Test
    fun `the planner skips each auto-skipped segment once and never a post-credits scene`() {
        val planner = SkipPlanner(
            listOf(
                SkipSegment(SkipSegmentKind.INTRO, 10.0, 70.0, "introdb"),
                SkipSegment(SkipSegmentKind.RECAP, 0.0, 9.0, "introdb"),
                SkipSegment(SkipSegmentKind.POST_CREDITS, 100.0, 200.0, "introdb"),
            ),
            setOf(SkipSegmentKind.INTRO, SkipSegmentKind.POST_CREDITS)
        )
        assertNull(planner.at(5.0))
        assertEquals(SkipSegmentKind.INTRO, planner.at(11.0)?.kind)
        assertNull(planner.at(12.0))
        assertNull(planner.at(150.0))
        assertTrue(planner.isEmpty)
    }

    @Test
    fun `only IMDb ids reach IntroDB`() = runTest {
        val fake = Fake { null }
        assertEquals(emptyList(), IntroDbSegments(fake).segments("tt12&x=1", 1, 1))
        assertTrue(fake.sent.isEmpty())
    }
}
