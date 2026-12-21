package com.fetch.tv.data.tracking

import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared Trakt client on a fake transport, so it runs on every target (the desktop's
 * `TraktClientTest` covers the rest on OkHttp).
 */
class TraktClientCommonTest {

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val config = TraktConfig(clientId = "trakt-id")
    private val tokens = TrackingTokens("access-1", "refresh-1", 2_000_000_000L)

    private fun client(fake: Fake) = TraktClient(fake, config, appVersion = "test")

    @Test
    fun `device sign-in - code then poll statuses`() = runTest {
        val code = client(Fake {
            HttpResponse(200, """{"device_code":"dc","user_code":"5055CC52","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""")
        }).startDeviceAuth()
        assertEquals(DeviceCode("5055CC52", "https://trakt.tv/activate", "dc", 5, 600), code)

        assertEquals(TokenPoll.Pending, client(Fake { HttpResponse(400, "") }).pollDeviceToken("dc"))
        assertEquals(TokenPoll.SlowDown, client(Fake { HttpResponse(429, "") }).pollDeviceToken("dc"))
        assertEquals(TokenPoll.Expired, client(Fake { HttpResponse(410, "") }).pollDeviceToken("dc"))
        assertEquals(TokenPoll.Denied, client(Fake { HttpResponse(418, "") }).pollDeviceToken("dc"))
        assertTrue(client(Fake { throw IllegalStateException("offline") }).pollDeviceToken("dc") is TokenPoll.Failed)

        val ok = Fake { HttpResponse(200, """{"access_token":"a","refresh_token":"r","expires_in":10,"created_at":5}""") }
        assertEquals(TokenPoll.Success(TrackingTokens("a", "r", 15)), client(ok).pollDeviceToken("dc"))
        val sent = ok.sent.single()
        assertEquals("https://auth.trakt.tv/oauth/device/token", sent.url)
        // No secret in this build: the field is left out.
        assertEquals(Json.parseToJsonElement("""{"code":"dc","client_id":"trakt-id"}"""), Json.parseToJsonElement(sent.body!!))
        assertNull(sent.headers["Authorization"])
    }

    @Test
    fun `every call carries the API key - version and the sign-in`() = runTest {
        val fake = Fake { HttpResponse(200, """{"user":{"username":"sean"}}""") }
        assertEquals("sean", client(fake).userName(tokens))
        val sent = fake.sent.single()
        assertEquals("GET", sent.method)
        assertEquals("https://api.trakt.tv/users/settings", sent.url)
        assertEquals("trakt-id", sent.headers["trakt-api-key"])
        assertEquals("2", sent.headers["trakt-api-version"])
        assertEquals("Bearer access-1", sent.headers["Authorization"])
        assertEquals("Fetch/test", sent.headers["User-Agent"])
        assertNull(sent.body)
    }

    @Test
    fun `an empty answer for resume points is an error - an empty list is nothing to resume`() = runTest {
        assertFailsWith<TrackingException> { client(Fake { HttpResponse(200, "") }).playback(tokens) }
        assertFailsWith<TrackingException> { client(Fake { HttpResponse(200, " ") }).watched(tokens) }
        assertEquals(emptyList(), client(Fake { HttpResponse(200, "[]") }).playback(tokens))
    }

    @Test
    fun `the watched history for stats asks for full details and reads them`() = runTest {
        val fake = Fake { request ->
            if (request.url.contains("/movies")) {
                HttpResponse(200, """[{"plays":2,"last_watched_at":"2026-11-01T20:00:00.000Z","movie":{"title":"One","ids":{"imdb":"tt1"},"runtime":110,"rating":7.9,"genres":["drama"],"images":{"poster":["walter-r2.trakt.tv/p.jpg"]}}}]""")
            } else {
                HttpResponse(200, """[{"show":{"title":"Two","ids":{"imdb":"tt2"},"genres":["comedy"]},"seasons":[{"number":1,"episodes":[{"number":1,"plays":1,"last_watched_at":"2026-10-01T20:00:00.000Z"}]}]}]""")
            }
        }
        val history = client(fake).watchedHistory(tokens)
        assertEquals(
            listOf("https://api.trakt.tv/sync/watched/movies?extended=full,images", "https://api.trakt.tv/sync/watched/shows?extended=full,images"),
            fake.sent.map { it.url }
        )
        assertEquals("https://walter-r2.trakt.tv/p.jpg", history.titles.getValue("tt1").poster)
        assertEquals(listOf("comedy"), history.titles.getValue("tt2").genres)
        assertEquals(2, history.watches.size)
        assertTrue(history.watches.all { it.watchedAtMs > 0 })
    }

    @Test
    fun `an episode scrobbles under its show - and 409 counts as done`() = runTest {
        val fake = Fake { HttpResponse(409, "") }
        client(fake).scrobble(tokens, ScrobbleAction.STOP, TrackedItem("tt0903747", TrackedItem.TYPE_SERIES, 1, 2), 92.346f)
        val sent = fake.sent.single()
        assertEquals("https://api.trakt.tv/scrobble/stop", sent.url)
        assertEquals(
            Json.parseToJsonElement("""{"show":{"ids":{"imdb":"tt0903747"}},"episode":{"season":1,"number":2},"progress":92.35}"""),
            Json.parseToJsonElement(sent.body!!)
        )
    }

    @Test
    fun `playback reads movies and episodes newest first`() = runTest {
        val fake = Fake {
            HttpResponse(
                200,
                """[{"progress":10.5,"paused_at":"2015-01-25T22:01:32.000Z","type":"movie","movie":{"title":"Batman Begins","year":2005,"ids":{"imdb":"tt0372784"}}},
                    {"progress":65.5,"paused_at":"2015-02-25T22:01:32.000Z","type":"episode","episode":{"season":1,"number":3,"title":"Ep"},
                     "show":{"title":"Breaking Bad","year":2008,"ids":{"imdb":"tt0903747"}}},
                    {"progress":5,"type":"movie","movie":{"title":"No imdb","ids":{"tmdb":1}}}]"""
            )
        }
        val playback = client(fake).playback(tokens)
        assertEquals(listOf("tt0903747", "tt0372784"), playback.map { it.item.imdbId })
        assertEquals(1_424_901_692_000L, playback[0].pausedAtEpochMs)
        assertEquals(3, playback[0].item.episode)
    }

    @Test
    fun `a rejected sign-in throws the auth error`() = runTest {
        assertFailsWith<TrackingAuthException> { client(Fake { HttpResponse(401, "") }).playback(tokens) }
        val error = assertFailsWith<TrackingException> { client(Fake { HttpResponse(503, "") }).playback(tokens) }
        assertEquals(503, error.status)
    }

    @Test
    fun `an add to history at a time names it in ISO`() = runTest {
        val fake = Fake { HttpResponse(201, "{}") }
        client(fake).addToHistory(tokens, TrackedItem("tt0372784", TrackedItem.TYPE_MOVIE), watchedAtMs = 1_700_000_000_000L)
        assertEquals(
            Json.parseToJsonElement("""{"movies":[{"ids":{"imdb":"tt0372784"},"watched_at":"2023-11-14T22:13:20Z"}]}"""),
            Json.parseToJsonElement(fake.sent.single().body!!)
        )
    }

    @Test
    fun `an add Trakt answers with not_found reports the title unknown - a removal and a match don't`() = runTest {
        val unknown = """{"added":{"movies":0,"shows":0},"existing":{"movies":0,"shows":0},"not_found":{"movies":[{"ids":{"imdb":"tt1"}}],"shows":[]}}"""
        val added = """{"added":{"movies":1,"shows":0},"existing":{"movies":0,"shows":0},"not_found":{"movies":[],"shows":[]}}"""
        val movie = TrackedItem("tt1", TrackedItem.TYPE_MOVIE)

        assertEquals(false, client(Fake { HttpResponse(201, unknown) }).setWatchlisted(tokens, movie, on = true))
        assertEquals(false, client(Fake { HttpResponse(201, unknown) }).setListed(tokens, 7L, movie, on = true))
        assertEquals(true, client(Fake { HttpResponse(201, added) }).setWatchlisted(tokens, movie, on = true))
        assertEquals(true, client(Fake { HttpResponse(201, added) }).setListed(tokens, 7L, movie, on = true))
        // Another title not found, and an answer that can't be read, don't count against this one.
        assertEquals(true, client(Fake { HttpResponse(201, unknown.replace("tt1", "tt2")) }).setWatchlisted(tokens, movie, on = true))
        assertEquals(true, client(Fake { HttpResponse(201, "") }).setWatchlisted(tokens, movie, on = true))
        assertEquals(true, client(Fake { HttpResponse(200, unknown) }).setWatchlisted(tokens, movie, on = false))
    }

    @Test
    fun `ratings - read yours, rate and remove`() = runTest {
        val read = Fake {
            HttpResponse(200, """[{"rating":8,"type":"show","show":{"title":"S","ids":{"imdb":"tt2"}}},{"rating":6,"type":"show","show":{"ids":{"imdb":"tt3"}}}]""")
        }
        assertEquals(8, client(read).rating(tokens, "tt2", isMovie = false))
        assertEquals("https://api.trakt.tv/sync/ratings/shows", read.sent.single().url)
        assertNull(client(read).rating(tokens, "tt9", isMovie = false))

        val write = Fake { HttpResponse(201, """{"added":{"movies":1},"not_found":{"movies":[]}}""") }
        assertTrue(client(write).setRating(tokens, TrackedItem("tt1", TrackedItem.TYPE_MOVIE), 7))
        assertEquals("https://api.trakt.tv/sync/ratings", write.sent.last().url)
        assertEquals(Json.parseToJsonElement("""{"movies":[{"ids":{"imdb":"tt1"},"rating":7}]}"""), Json.parseToJsonElement(write.sent.last().body!!))
        assertTrue(client(write).setRating(tokens, TrackedItem("tt2", TrackedItem.TYPE_SERIES), null))
        assertEquals("https://api.trakt.tv/sync/ratings/remove", write.sent.last().url)
        assertEquals(Json.parseToJsonElement("""{"shows":[{"ids":{"imdb":"tt2"}}]}"""), Json.parseToJsonElement(write.sent.last().body!!))

        val unknown = Fake { HttpResponse(201, """{"added":{"movies":0},"not_found":{"movies":[{"ids":{"imdb":"tt1"}}]}}""") }
        assertEquals(false, client(unknown).setRating(tokens, TrackedItem("tt1", TrackedItem.TYPE_MOVIE), 7))
    }

    @Test
    fun `a resume point keeps its id and is removed by it`() = runTest {
        val read = client(Fake {
            HttpResponse(200, """[{"id":42,"progress":30.5,"paused_at":"2026-11-01T20:00:00.000Z","type":"movie","movie":{"title":"One","ids":{"imdb":"tt1"}}}]""")
        }).playback(tokens)
        assertEquals(42L, read.single().playbackId)

        val fake = Fake { HttpResponse(204, "") }
        client(fake).deletePlayback(tokens, 42L)
        assertEquals("DELETE", fake.sent.single().method)
        assertEquals("https://api.trakt.tv/sync/playback/42", fake.sent.single().url)
        // Already gone is what was asked for; any other failure isn't.
        client(Fake { HttpResponse(404, "") }).deletePlayback(tokens, 42L)
        assertFailsWith<TrackingException> { client(Fake { HttpResponse(503, "") }).deletePlayback(tokens, 42L) }
    }

    @Test
    fun `a show's episodes as Trakt numbers them leave specials out`() = runTest {
        val fake = Fake {
            HttpResponse(200, """[{"number":0,"episodes":[{"season":0,"number":1,"title":"Special"}]},{"number":1,"episodes":[{"season":1,"number":1,"title":"Pilot"},{"season":1,"number":2,"title":"Two"}]}]""")
        }
        assertEquals(
            listOf(com.fetch.tv.data.repository.EpisodeMappingEntry(1, 1, "Pilot"), com.fetch.tv.data.repository.EpisodeMappingEntry(1, 2, "Two")),
            client(fake).showEpisodes(tokens, "tt1")
        )
        assertEquals("https://api.trakt.tv/shows/tt1/seasons?extended=episodes", fake.sent.single().url)
    }

    @Test
    fun `an episode's comments come from its own page - none when Trakt doesn't know it`() = runTest {
        val fake = Fake { HttpResponse(200, """[{"id":5,"comment":"Great one","spoiler":true,"likes":3,"user":{"username":"ann"}}]""") }
        val comments = client(fake).episodeComments(null, "tt2", season = 1, episode = 4)
        assertEquals("https://api.trakt.tv/shows/tt2/seasons/1/episodes/4/comments/likes?limit=20&extended=full", fake.sent.single().url)
        assertEquals("Great one", comments.single().text)
        assertTrue(comments.single().spoiler)
        assertTrue(client(Fake { HttpResponse(404, "") }).episodeComments(null, "tt2", 9, 9).isEmpty())
    }
}
