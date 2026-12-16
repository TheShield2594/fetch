package com.fetch.tv.data.anime

import com.fetch.tv.data.mal.MalClient
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TrackingAuthException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AnimeListImportTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private fun entry(
        malId: Long? = 1,
        aniListId: Long? = null,
        status: AnimeListStatus? = AnimeListStatus.CURRENT,
        progress: Int = 0,
        movie: Boolean = false
    ) = AnimeListEntry(aniListId, malId, "Title", movie, status, progress, updatedAt = 0, coverUrl = null)

    @Test
    fun `progress marks every episode up to it by its MyAnimeList id and AniList id otherwise`() {
        val ids = animeListWatchedIds(
            listOf(
                entry(malId = 5, progress = 3),
                entry(malId = null, aniListId = 9, progress = 2),
                entry(malId = 6, status = AnimeListStatus.PLANNING, progress = 4),
                entry(malId = 7, progress = 0),
                entry(malId = null, aniListId = null, progress = 4)
            )
        )
        assertEquals(listOf("mal:5:1", "mal:5:2", "mal:5:3", "anilist:9:1", "anilist:9:2"), ids)
    }

    @Test
    fun `a film counts once completed or started and bad counts are capped`() {
        val ids = animeListWatchedIds(
            listOf(
                entry(malId = 1, movie = true, status = AnimeListStatus.COMPLETED),
                entry(malId = 2, movie = true, progress = 1),
                entry(malId = 3, movie = true, status = AnimeListStatus.DROPPED),
                entry(malId = 4, progress = 1_000_000)
            )
        )
        assertEquals(listOf("mal:1", "mal:2"), ids.take(2))
        assertEquals(2 + 5_000, ids.size)
        assertEquals("mal:4:5000", ids.last())
    }

    @Test
    fun `AniList lists are read for the user once per anime`() = runTest {
        val body = """{"data":{"MediaListCollection":{"lists":[
            {"entries":[{"status":"CURRENT","progress":4,"updatedAt":1700000000,
              "media":{"id":21,"idMal":20,"format":"TV","title":{"userPreferred":"One"},"coverImage":{"large":"https://c/1.jpg"}}},
              {"status":"COMPLETED","progress":1,"updatedAt":0,
              "media":{"id":30,"idMal":null,"format":"MOVIE","title":{"userPreferred":"Film"},"coverImage":{"large":""}}}]},
            {"entries":[{"status":"CURRENT","progress":4,"updatedAt":1700000000,
              "media":{"id":21,"idMal":20,"format":"TV","title":{"userPreferred":"One"},"coverImage":null}}]}
        ]}}}"""
        val fake = Fake { HttpResponse(200, body) }
        val entries = AniListClient(fake).animeLists("tok", 77)
        assertEquals(
            listOf(
                AnimeListEntry(21, 20, "One", false, AnimeListStatus.CURRENT, 4, 1_700_000_000, "https://c/1.jpg"),
                AnimeListEntry(30, null, "Film", true, AnimeListStatus.COMPLETED, 1, 0, null)
            ),
            entries
        )
        val variables = Json.parseToJsonElement(fake.sent.single().body!!).jsonObject["variables"]!!.jsonObject
        assertEquals("77", variables["userId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `MyAnimeList pages are followed only back to its API and read once per anime`() = runTest {
        val first = """{"data":[
            {"node":{"id":20,"title":"One","media_type":"tv","main_picture":{"large":"https://m/1.jpg"}},
             "list_status":{"status":"watching","num_episodes_watched":4,"is_rewatching":false,"updated_at":"2023-11-14T22:13:20+00:00"}},
            {"node":{"id":31,"title":"Film","media_type":"movie"},
             "list_status":{"status":"completed","num_episodes_watched":0,"is_rewatching":true,"updated_at":"not a time"}}
          ],"paging":{"next":"https://api.myanimelist.net/v2/users/@me/animelist?offset=1000"}}"""
        val second = """{"data":[{"node":{"id":20,"title":"One","media_type":"tv"},"list_status":{"status":"watching","num_episodes_watched":4}}],
            "paging":{"next":"https://elsewhere.example/v2/next"}}"""
        val fake = Fake { request -> HttpResponse(200, if ("offset" in request.url) second else first) }
        val entries = MalClient(fake, "client").animeList("tok")
        assertEquals(
            listOf(
                AnimeListEntry(null, 20, "One", false, AnimeListStatus.CURRENT, 4, 1_700_000_000, "https://m/1.jpg"),
                AnimeListEntry(null, 31, "Film", true, AnimeListStatus.REPEATING, 0, 0, null)
            ),
            entries
        )
        assertEquals(2, fake.sent.size)
        assertEquals("Bearer tok", fake.sent.first().headers["Authorization"])

        val refused = MalClient(Fake { HttpResponse(401, "") }, "client")
        assertFailsWith<TrackingAuthException> { refused.animeList("bad") }
    }
}
