package com.fetch.tv.data.tracking

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shared Simkl client on a fake transport, so it runs on every target (the desktop's
 * `SimklClientTest` covers the rest on OkHttp).
 */
class SimklClientCommonTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val tokens = TrackingTokens("access-1", null, null)

    private fun client(fake: Fake, config: SimklConfig = SimklConfig("simkl-id")) =
        SimklClient(fake, config, appVersion = "1.2 beta")

    @Test
    fun `pin sign-in - code then poll`() = runTest {
        val start = Fake {
            HttpResponse(200, """{"result":"OK","user_code":"ABCDE","verification_url":"https://simkl.com/pin/","expires_in":900,"interval":5}""")
        }
        assertEquals(DeviceCode("ABCDE", "https://simkl.com/pin/", "ABCDE", 5, 900), client(start).startPinAuth())
        assertEquals(
            "https://api.simkl.com/oauth/pin?client_id=simkl-id&app-name=fetch&app-version=1.2+beta",
            start.sent.single().url,
        )

        assertEquals(TokenPoll.Pending, client(Fake { HttpResponse(200, """{"result":"KO","message":"Authorization pending"}""") }).pollPin("ABCDE"))
        assertTrue(client(Fake { throw IllegalStateException("offline") }).pollPin("ABCDE") is TokenPoll.Failed)
        val ok = Fake { HttpResponse(200, """{"result":"OK","access_token":"tok"}""") }
        assertEquals(TokenPoll.Success(TrackingTokens("tok", null, null)), client(ok).pollPin("ABCDE"))
        assertTrue(ok.sent.single().url.startsWith("https://api.simkl.com/oauth/pin/ABCDE?"))
    }

    @Test
    fun `calls carry the key - the sign-in and an encoded app name`() = runTest {
        val fake = Fake { HttpResponse(200, """{"user":{"name":"sean"}}""") }
        assertEquals("sean", client(fake, SimklConfig("simkl-id", "my app")).userName(tokens))
        val sent = fake.sent.single()
        assertTrue(sent.url.contains("app-name=my+app"), sent.url)
        assertEquals("simkl-id", sent.headers["simkl-api-key"])
        assertEquals("Bearer access-1", sent.headers["Authorization"])
        assertEquals("Fetch/1.2 beta", sent.headers["User-Agent"])
    }

    @Test
    fun `episode scrobble body`() = runTest {
        val fake = Fake { HttpResponse(201, "{}") }
        client(fake).scrobble(
            tokens, ScrobbleAction.STOP,
            TrackedItem("tt0903747", "series", 1, 2, title = "Breaking Bad", year = 2008), 91.234f,
        )
        val sent = fake.sent.single()
        assertEquals("POST", sent.method)
        assertTrue(sent.url.startsWith("https://api.simkl.com/scrobble/stop?"))
        assertEquals(
            Json.parseToJsonElement(
                """{"progress":91.23,"show":{"title":"Breaking Bad","year":2008,"ids":{"imdb":"tt0903747"}},"episode":{"season":1,"number":2}}"""
            ),
            Json.parseToJsonElement(sent.body!!),
        )
    }

    @Test
    fun `history add carries the watched time`() = runTest {
        val fake = Fake { HttpResponse(201, "{}") }
        client(fake).addToHistory(tokens, TrackedItem("tt1375666", "movie"), watchedAtMs = 1_700_000_000_000L)
        val sent = fake.sent.single()
        assertTrue(sent.url.startsWith("https://api.simkl.com/sync/history?"))
        assertTrue(sent.body!!.contains("2023-11-14T22:13:20"), sent.body)
    }

    @Test
    fun `ratings - read from the library - rate and remove`() = runTest {
        val read = Fake { request ->
            if (request.url.contains("/movies")) HttpResponse(200, """{"movies":[{"user_rating":9,"movie":{"title":"M","ids":{"imdb":"tt1"}}}]}""")
            else HttpResponse(200, "null")
        }
        assertEquals(9, client(read).rating(tokens, "tt1", isMovie = true))
        assertEquals(null, client(read).rating(tokens, "tt5", isMovie = true))

        val write = Fake { HttpResponse(201, "{}") }
        assertTrue(client(write).setRating(tokens, TrackedItem("tt1", TrackedItem.TYPE_MOVIE, title = "M"), 9, nowMs = 0))
        assertTrue(write.sent.last().url.startsWith("https://api.simkl.com/sync/ratings?"))
        assertEquals(
            Json.parseToJsonElement("""{"movies":[{"title":"M","ids":{"imdb":"tt1"},"rating":9,"rated_at":"1970-01-01T00:00:00Z"}]}"""),
            Json.parseToJsonElement(write.sent.last().body!!)
        )
        assertTrue(client(write).setRating(tokens, TrackedItem("tt2", TrackedItem.TYPE_SERIES), null, nowMs = 0))
        assertTrue(write.sent.last().url.startsWith("https://api.simkl.com/sync/ratings/remove?"))
        assertEquals(Json.parseToJsonElement("""{"shows":[{"ids":{"imdb":"tt2"}}]}"""), Json.parseToJsonElement(write.sent.last().body!!))
    }

    @Test
    fun `a resume point keeps its id and is removed by it`() = runTest {
        val read = client(Fake {
            HttpResponse(200, """[{"id":7,"progress":40,"paused_at":"2026-11-01T20:00:00Z","movie":{"title":"One","ids":{"imdb":"tt1"}}}]""")
        }).playback(tokens)
        assertEquals(7L, read.single().playbackId)
        val fake = Fake { HttpResponse(204, "") }
        client(fake).deletePlayback(tokens, 7L)
        assertEquals("DELETE", fake.sent.single().method)
        assertTrue(fake.sent.single().url.startsWith("https://api.simkl.com/sync/playback/7?"))
        client(Fake { HttpResponse(404, "") }).deletePlayback(tokens, 7L)
    }
}
