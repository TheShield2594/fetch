package com.fetch.tv.data.ratings

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpisodeRatingsClientTest {
    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val body = """[{"episodes":[{"season_number":1,"episode_number":1,"vote_average":8.4},{"season_number":1,"episode_number":2}]},{"episodes":[{"season_number":2,"episode_number":1,"vote_average":9.1}]}]"""

    @Test
    fun `IMDb's service first - SeriesGraph when it has none - kept half an hour`() = runTest {
        var clock = 0L
        val fake = Fake { if (it.url.startsWith("https://imdb.example")) HttpResponse(500, "") else HttpResponse(200, body) }
        val client = EpisodeRatingsClient(fake, "https://imdb.example/", "https://graph.example", now = { clock })
        val ratings = client.ratings("tt5:1:2", 77)
        assertEquals(mapOf((1 to 1) to 8.4, (2 to 1) to 9.1), ratings)
        assertEquals(
            listOf("https://imdb.example/api/shows/tt5/season-ratings", "https://graph.example/api/shows/77/season-ratings"),
            fake.sent.map { it.url }
        )
        client.ratings("tt5", 77)
        assertEquals(2, fake.sent.size)
        clock += EpisodeRatingsClient.TTL_MS + 1
        client.ratings("tt5", 77)
        assertEquals(4, fake.sent.size)
    }

    @Test
    fun `without addresses from the build it asks nothing`() = runTest {
        val fake = Fake { HttpResponse(200, body) }
        val client = EpisodeRatingsClient(fake, "", "\${IMDB}", now = { 0L })
        assertFalse(client.available)
        assertTrue(client.ratings("tt5", 77).isEmpty())
        assertTrue(fake.sent.isEmpty())
        assertTrue(EpisodeRatingsClient.parse("not json").isEmpty())
    }
}
