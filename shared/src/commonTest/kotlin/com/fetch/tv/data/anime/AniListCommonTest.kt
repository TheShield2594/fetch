package com.fetch.tv.data.anime

import com.fetch.tv.core.tracking.buildTrackingMediaReference
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import com.fetch.tv.data.tracking.TrackingException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AniListCommonTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private fun variables(request: HttpRequest) = Json.parseToJsonElement(request.body!!).jsonObject["variables"]!!.jsonObject

    @Test
    fun `the viewer comes from the token and a refused token is an auth failure`() = runTest {
        val fake = Fake { HttpResponse(200, """{"data":{"Viewer":{"id":7,"name":"Rin"}}}""") }
        assertEquals(AniListViewer(7, "Rin"), AniListClient(fake).viewer("tok"))
        assertEquals("Bearer tok", fake.sent.single().headers["Authorization"])
        assertEquals(AniListClient.ENDPOINT, fake.sent.single().url)

        val refused = AniListClient(Fake { HttpResponse(400, """{"errors":[{"message":"Invalid token","status":401}],"data":null}""") })
        assertFailsWith<TrackingAuthException> { refused.viewer("bad") }
        val down = AniListClient(Fake { HttpResponse(503, "<html>") })
        val error = assertFailsWith<TrackingException> { down.viewer("tok") }
        assertTrue(error !is TrackingAuthException)
    }

    @Test
    fun `an entry reads its status progress and count and saving sends them`() = runTest {
        val fake = Fake { request ->
            if ("SaveMediaListEntry" in request.body!!) HttpResponse(200, """{"data":{"SaveMediaListEntry":{"id":1}}}""")
            else HttpResponse(200, """{"data":{"Media":{"id":21,"episodes":12,"mediaListEntry":{"status":"PAUSED","progress":4}}}}""")
        }
        val client = AniListClient(fake)
        assertEquals(AnimeEntry(AnimeListStatus.PAUSED, 4, 12), client.entry("tok", 21))
        client.saveProgress("tok", 21, 5, AnimeListStatus.CURRENT)
        val saved = variables(fake.sent.last())
        assertEquals("21", saved["mediaId"]!!.jsonPrimitive.content)
        assertEquals("5", saved["progress"]!!.jsonPrimitive.content)
        assertEquals("CURRENT", saved["status"]!!.jsonPrimitive.content)

        // Not on the list, and still airing with no count.
        val fresh = AniListClient(Fake { HttpResponse(200, """{"data":{"Media":{"id":21,"episodes":null,"mediaListEntry":null}}}""") })
        assertEquals(AnimeEntry(null, 0, null), fresh.entry("tok", 21))
        // AniList has no such anime.
        val missing = AniListClient(Fake { HttpResponse(404, """{"errors":[{"message":"Not Found.","status":404}],"data":{"Media":null}}""") })
        assertNull(missing.entry("tok", 99))
    }

    @Test
    fun `the sign-in address uses the implicit grant`() {
        assertEquals(
            "https://anilist.co/api/v2/oauth/authorize?client_id=123&response_type=token",
            AniListClient.authorizeUrl(" 123 ")
        )
    }

    @Test
    fun `progress moves forward and completes on the last episode`() {
        assertEquals(AnimeProgressUpdate(1, AnimeListStatus.CURRENT), nextAnimeProgress(null, 1))
        assertEquals(AnimeProgressUpdate(12, AnimeListStatus.COMPLETED), nextAnimeProgress(AnimeEntry(AnimeListStatus.CURRENT, 11, 12), 12))
        assertEquals(AnimeProgressUpdate(12, AnimeListStatus.COMPLETED), nextAnimeProgress(AnimeEntry(AnimeListStatus.CURRENT, 10, 12), 13))
        assertEquals(AnimeProgressUpdate(4, AnimeListStatus.REPEATING), nextAnimeProgress(AnimeEntry(AnimeListStatus.REPEATING, 3, 12), 4))
        assertNull(nextAnimeProgress(AnimeEntry(AnimeListStatus.CURRENT, 6, 12), 4))
        assertNull(nextAnimeProgress(AnimeEntry(AnimeListStatus.COMPLETED, 12, 12), 3))
    }

    @Test
    fun `anime catalog video ids name the entry and its own episode`() {
        val kitsu = buildTrackingMediaReference("series", "kitsu:1376", videoId = "kitsu:1376:7", seasonNumber = 1, episodeNumber = 7)
        assertEquals(FlatAnimeEpisode("kitsu", 1376, 7), flatAnimeEpisode(kitsu))
        assertNull(flatAnimeEpisode(buildTrackingMediaReference("series", "tt0388629", videoId = "tt0388629:1:7", seasonNumber = 1, episodeNumber = 7)))
    }

    /** Simkl's answers for One Piece-like show tt0388629: season 1 is entry 1, season 2 entry 2. */
    private fun simkl(mapping: String = """[{"episode":3,"tvdb":{"season":2,"episode":3}}]""", season2Known: Boolean = true) = Fake { request ->
        val path = request.url.substringAfter("api.simkl.com/").substringBefore('?')
        when {
            path == "search/id" && "imdb=tt0388629" in request.url -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":1}}]""")
            path == "search/id" && "kitsu=1376" in request.url -> HttpResponse(200, """[{"type":"anime","ids":{"simkl":2}}]""")
            path == "search/id" -> HttpResponse(200, "[]")
            path == "anime/1" && "full_anime_seasons" in request.url ->
                HttpResponse(200, if (season2Known) """{"mapped_tvdb_seasons":[{"simkl_id":1,"tvdb_season":1},{"simkl_id":2,"tvdb_season":2}]}""" else "{}")
            path == "anime/1" -> HttpResponse(200, """{"season":1,"ids":{"anilist":"100","mal":"10"}}""")
            path == "anime/2" -> HttpResponse(200, """{"season":2,"ids":{"anilist":"200","mal":"20","kitsu":"1376"}}""")
            path == "anime/episodes/2" -> HttpResponse(200, mapping)
            path == "anime/episodes/1" -> HttpResponse(200, "[]")
            else -> HttpResponse(404, "")
        }
    }

    private fun episode(season: Int, number: Int) =
        buildTrackingMediaReference("series", "tt0388629", videoId = "tt0388629:$season:$number", seasonNumber = season, episodeNumber = number)

    private val noAniList = AniListClient(Fake { HttpResponse(500, "") })

    @Test
    fun `an IMDb episode goes to the entry that owns its season`() = runTest {
        val fake = simkl()
        val lookup = AnimeEntryLookup(noAniList, SimklAnimeIds(fake, "simkl-id", "1.0"))
        assertEquals(AnimeTarget(200, 20, 3), lookup.forAniList(episode(2, 3), token = null))
        assertTrue(fake.sent.all { "client_id=simkl-id" in it.url })
        // Asked once: the answers are kept.
        val asked = fake.sent.size
        lookup.forAniList(episode(2, 3), token = null)
        assertEquals(asked, fake.sent.size)
    }

    @Test
    fun `an entry known to own the season keeps the episode number without a mapping`() = runTest {
        val lookup = AnimeEntryLookup(noAniList, SimklAnimeIds(simkl(mapping = "[]"), "simkl-id", "1.0"))
        assertEquals(AnimeTarget(200, 20, 3), lookup.forAniList(episode(2, 3), token = null))
    }

    @Test
    fun `Simkl's fallback to the first entry is not trusted for a later season`() = runTest {
        val lookup = AnimeEntryLookup(noAniList, SimklAnimeIds(simkl(season2Known = false), "simkl-id", "1.0"))
        assertNull(lookup.forAniList(episode(2, 3), token = null))
    }

    @Test
    fun `anime catalog titles need no Simkl and kitsu ids go through it`() = runTest {
        val withoutSimkl = AnimeEntryLookup(noAniList, null)
        val anilist = buildTrackingMediaReference("series", "anilist:21", videoId = "anilist:21:5", seasonNumber = 1, episodeNumber = 5)
        assertEquals(AnimeTarget(21, null, 5), withoutSimkl.forAniList(anilist, token = null))
        assertNull(withoutSimkl.forAniList(episode(2, 3), token = null))

        val kitsu = buildTrackingMediaReference("series", "kitsu:1376", videoId = "kitsu:1376:7", seasonNumber = 1, episodeNumber = 7)
        assertEquals(AnimeTarget(200, 20, 7), AnimeEntryLookup(noAniList, SimklAnimeIds(simkl(), "simkl-id", "1.0")).forAniList(kitsu, token = null))
    }

    @Test
    fun `a MyAnimeList id is turned into AniList's`() = runTest {
        val aniList = AniListClient(Fake { HttpResponse(200, """{"data":{"Media":{"id":21}}}""") })
        val mal = buildTrackingMediaReference("series", "mal:21", videoId = "mal:21:2", seasonNumber = 1, episodeNumber = 2)
        assertEquals(AnimeTarget(21, 21, 2), AnimeEntryLookup(aniList, null).forAniList(mal, token = "tok"))
    }

    @Test
    fun `what Simkl doesn't know as anime is left alone`() = runTest {
        val notAnime = Fake { request ->
            if ("search/id" in request.url) HttpResponse(200, """[{"type":"show","ids":{"simkl":5}}]""")
            else HttpResponse(200, """{"season":1,"ids":{}}""")
        }
        assertNull(AnimeEntryLookup(noAniList, SimklAnimeIds(notAnime, "simkl-id", "1.0")).forAniList(episode(1, 1), token = null))
    }
}
