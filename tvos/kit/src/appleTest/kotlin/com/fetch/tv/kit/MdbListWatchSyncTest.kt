package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MDBList as a tracker on the Apple TV, as on the desktop: scrobbles, "Mark watched" and
 * Continue Watching, by the same rules as Trakt's and Simkl's.
 */
class MdbListWatchSyncTest {

    /** MDBList with a film 40% in, an episode 95% in, one in a dropped show, and one episode watched. */
    private class FakeMdbList : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        /** Answers every request with this instead, when set. */
        var refuseAll = false

        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            if (refuseAll) return HttpResponse(401, """{"error":"invalid_token"}""")
            return when (request.url.removePrefix("https://api.mdblist.com").substringBefore('?')) {
                "/oauth/device-authorization/" -> HttpResponse(
                    200,
                    """{"device_code":"dc","user_code":"MDB123","verification_uri":"https://mdblist.com/device/","expires_in":600,"interval":5}"""
                )
                "/oauth/token/" -> HttpResponse(
                    200,
                    """{"access_token":"mdb-access","refresh_token":"mdb-refresh","token_type":"Bearer","expires_in":3600,"scope":"write"}"""
                )
                "/oauth/revoke_token/" -> HttpResponse(200, "{}")
                "/user" -> HttpResponse(200, """{"user_id":5,"username":"sam"}""")
                "/sync/playback" -> HttpResponse(
                    200,
                    """[{"type":"movie","progress":40,"paused_at":"2023-11-14T12:00:00Z","movie":{"title":"A Film","ids":{"imdb":"tt1"}}},
                       {"type":"episode","progress":95,"paused_at":"2023-11-14T11:00:00Z","show":{"title":"The Show","ids":{"imdb":"tt9"}},
                        "episode":{"season":1,"number":2,"title":"Two"}},
                       {"type":"episode","progress":30,"paused_at":"2023-11-14T10:00:00Z","show":{"title":"Dropped Show","ids":{"imdb":"tt8"}},
                        "episode":{"season":1,"number":1,"title":"One"}},
                       {"type":"movie","progress":30,"paused_at":"2023-11-14T10:00:00Z","movie":{"title":"No IMDb","ids":{"tmdb":42}}}]"""
                )
                "/sync/dropped" -> HttpResponse(200, """{"shows":[{"show":{"title":"Dropped Show","ids":{"imdb":"tt8"}}}]}""")
                "/sync/seasons/dropped" -> HttpResponse(200, """{"seasons":[]}""")
                "/sync/watched" -> HttpResponse(
                    200,
                    """{"movies":[],"episodes":[{"show":{"title":"The Show","ids":{"imdb":"tt9"}},"episode":{"season":1,"number":1}}]}"""
                )
                else -> HttpResponse(200, "{}")
            }
        }

        fun to(path: String) = sent.filter { it.url.removePrefix("https://api.mdblist.com").substringBefore('?') == path }
    }

    private fun HttpRequest.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    private val nowMs = 1_700_000_000_000L

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""

    private val seriesMeta = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08T00:00:00.000Z"}]}}"""

    private val movieMeta = """{"meta":{"id":"tt1","type":"movie","name":"A Film","releaseInfo":"2020"}}"""

    private fun kit(scope: TestScope, http: FakeMdbList) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/movie/" in url -> AddonHttpResponse(200, movieMeta)
                "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, MemoryFiles(), MemorySecrets(), http, "Apple TV",
        now = { nowMs },
        appVersion = "test",
        mdbListClientId = "mdb-id"
    )

    private fun open(scope: TestScope, kit: FetchKit, type: String, id: String) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta(type, id) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun signIn(scope: TestScope, kit: FetchKit) {
        kit.signInToMdbList(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun refresh(scope: TestScope, kit: FetchKit) {
        kit.refreshWatchState(force = true) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun `MDBList fills Continue Watching when it is the only tracker - and leaves with the sign-out`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signIn(scope, kit)

        refresh(scope, kit)

        val rows = kit.continueWatching()
        assertEquals(0.4, rows.single { it.contentId == "tt1" }.fraction, 0.001)
        // 95% in counts as watched, a dropped show stays out, and a title without an IMDb id isn't one this finds.
        assertTrue(rows.none { it.videoId == "tt9:1:2" && !it.upNext })
        assertTrue(rows.none { it.contentId == "tt8" })
        assertTrue(rows.none { it.contentId.startsWith("tmdb:") })
        // Its watched history counts.
        kit.meta("series", "tt9") { detail, error ->
            assertNull(error)
            assertTrue(detail!!.seasons.single().episodes.first { it.id == "tt9:1:1" }.watched)
        }
        scope.testScheduler.advanceUntilIdle()

        // Read again within five minutes: MDBList isn't asked again.
        val reads = http.to("/sync/playback").size
        refresh(scope, kit)
        assertEquals(reads, http.to("/sync/playback").size)

        kit.signOutOfMdbList()
        scope.testScheduler.advanceUntilIdle()
        assertNull(kit.mdbListAccount())
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
    }

    @Test
    fun `playback scrobbles to MDBList by the show's IMDb id and episode`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signIn(scope, kit)

        kit.playbackStarted("tt9", "tt9:1:1", positionMs = 60_000, durationMs = 3_000_000)
        kit.playbackStopped("tt9", "tt9:1:1", positionMs = 2_950_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        val show = http.to("/scrobble/start").single().json()["show"]!!.jsonObject
        assertEquals("tt9", show["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)
        assertEquals(1, show["season"]!!.jsonPrimitive.int)
        assertEquals(1, show["episode"]!!.jsonPrimitive.int)
        // Finished by the TV's own rule: MDBList hears 100%, so it records the watch.
        assertEquals(100.0, http.to("/scrobble/stop").single().json()["progress"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun `marking watched by hand goes to MDBList's history - unmarking takes it out`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        open(scope, kit, "movie", "tt1")

        // Not connected yet: nothing goes to MDBList.
        kit.setWatched("tt1", emptyList(), true)
        kit.setWatched("tt1", emptyList(), false)
        scope.testScheduler.advanceUntilIdle()
        assertTrue(http.sent.isEmpty())

        signIn(scope, kit)
        assertTrue(kit.setWatched("tt1", emptyList(), true)!!.watched)
        scope.testScheduler.advanceUntilIdle()
        val added = http.to("/sync/watched").single { it.body != null }.json()
        assertEquals("tt1", added["movies"]!!.jsonArray[0].jsonObject["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)

        assertFalse(kit.setWatched("tt1", emptyList(), false)!!.watched)
        scope.testScheduler.advanceUntilIdle()
        assertEquals(1, http.to("/sync/watched/remove").size)
    }

    @Test
    fun `MDBList refusing the sign-in and its refresh disconnects the profile`() {
        val scope = TestScope()
        val http = FakeMdbList()
        val kit = kit(scope, http)
        open(scope, kit, "series", "tt9")
        signIn(scope, kit)

        http.refuseAll = true
        kit.playbackPaused("tt9", "tt9:1:1", positionMs = 600_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        assertNull(kit.mdbListAccount())
    }
}
