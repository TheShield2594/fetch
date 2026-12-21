package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.tracking.TraktConfig
import kotlinx.coroutines.test.TestScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Remove from Continue Watching" reaching Trakt (watch-sync.md, Apple TV), and the tracker
 * writes that didn't get through waiting in the profile's outbox until they do.
 */
class TrackerOutboxTest {

    private class FakeTrakt(var answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        var down = false
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            if (down && "oauth/" !in request.url && !request.url.endsWith("users/settings")) return HttpResponse(503, "")
            return answer(request)
        }

        fun to(method: String, path: String) = sent.filter { it.method == method && it.url.substringBefore('?').endsWith(path) }
    }

    private val startMs = 1_700_000_000_000L
    private val nowSec = startMs / 1000
    private var nowMs = startMs

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""
    private val movieMeta = """{"meta":{"id":"tt1","type":"movie","name":"A Film","releaseInfo":"2020"}}"""

    /** Trakt signed in, holding [film] as its resume point for tt1 (id 5) unless null. */
    private fun answers(film: () -> String?): (HttpRequest) -> HttpResponse = { request ->
        val url = request.url
        when {
            url.endsWith("oauth/device/code") ->
                HttpResponse(200, """{"device_code":"dc","user_code":"ABCD1234","verification_url":"https://trakt.tv/activate","expires_in":600,"interval":5}""")
            url.endsWith("oauth/device/token") ->
                HttpResponse(200, """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":7776000,"created_at":$nowSec}""")
            url.endsWith("users/settings") -> HttpResponse(200, """{"user":{"username":"sean"}}""")
            request.method == "GET" && url.endsWith("sync/playback") -> HttpResponse(200, film()?.let { "[$it]" } ?: "[]")
            url.endsWith("sync/watched/movies") || url.endsWith("sync/watched/shows") -> HttpResponse(200, "[]")
            else -> HttpResponse(201, "{}")
        }
    }

    private fun filmPausedAt(iso: String) =
        """{"id":5,"progress":40,"paused_at":"$iso","type":"movie","movie":{"title":"A Film","year":2020,"ids":{"imdb":"tt1"}}}"""

    private val secrets = MemorySecrets()

    private fun kit(scope: TestScope, trakt: FakeTrakt, files: MemoryFiles) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, movieMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, files, secrets, trakt, "Apple TV",
        now = { nowMs },
        traktConfig = TraktConfig(clientId = "trakt-id"),
        appVersion = "test"
    )

    private fun ready(scope: TestScope, kit: FetchKit) {
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta("movie", "tt1") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.signInToTrakt(onCode = {}) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        assertNotNull(kit.traktAccount())
    }

    private fun refresh(scope: TestScope, kit: FetchKit) {
        kit.refreshWatchState(force = true) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
    }

    private fun waiting(files: MemoryFiles) = files.read(KitOutbox.FILE)

    @Test
    fun `removing a card takes its resume point off Trakt too`() {
        val scope = TestScope()
        val trakt = FakeTrakt(answers { filmPausedAt("2023-11-14T12:00:00.000Z") })
        val files = MemoryFiles()
        val kit = kit(scope, trakt, files)
        ready(scope, kit)
        refresh(scope, kit)
        assertTrue(kit.continueWatching().any { it.contentId == "tt1" })

        kit.hideFromContinueWatching("tt1")
        scope.testScheduler.advanceUntilIdle()

        assertEquals(1, trakt.to("DELETE", "sync/playback/5").size)
        assertTrue(kit.continueWatching().none { it.contentId == "tt1" })
        assertNull(waiting(files))
    }

    @Test
    fun `a removal Trakt can't take now waits - and its retry spares a point saved since`() {
        val scope = TestScope()
        var film: String? = filmPausedAt("2023-11-14T12:00:00.000Z")
        val trakt = FakeTrakt(answers { film })
        val files = MemoryFiles()
        val kit = kit(scope, trakt, files)
        ready(scope, kit)
        refresh(scope, kit)

        trakt.down = true
        kit.hideFromContinueWatching("tt1")
        scope.testScheduler.advanceUntilIdle()
        assertTrue(trakt.to("DELETE", "sync/playback/5").isEmpty())
        val kept = assertNotNull(waiting(files))
        assertTrue("FORGET" in kept, kept)

        // Back after the retry spacing: the old point goes and the outbox empties.
        trakt.down = false
        nowMs += 16 * 60_000L
        refresh(scope, kit)
        assertEquals(1, trakt.to("DELETE", "sync/playback/5").size)
        assertNull(waiting(files))

        // Kept again, but the film was watched again an hour after the removal: that point stays.
        trakt.down = true
        val removedAt = nowMs
        kit.hideFromContinueWatching("tt1")
        scope.testScheduler.advanceUntilIdle()
        assertNotNull(waiting(files))
        trakt.down = false
        film = filmPausedAt(isoOf(removedAt + 60 * 60_000L))
        nowMs += 2 * 60 * 60_000L
        refresh(scope, kit)
        assertEquals(1, trakt.to("DELETE", "sync/playback/5").size)
        assertNull(waiting(files))
    }

    @Test
    fun `a finish Trakt didn't take is kept and sent to its history later - surviving a restart`() {
        val scope = TestScope()
        val trakt = FakeTrakt(answers { null })
        val files = MemoryFiles()
        val kit = kit(scope, trakt, files)
        ready(scope, kit)

        trakt.down = true
        kit.playbackStopped("tt1", "tt1", positionMs = 2_950_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()
        val kept = assertNotNull(waiting(files))
        assertTrue("PLAY" in kept, kept)
        val stoppedAt = nowMs

        // The app quits; the next start, on the same files, sends it once Trakt answers.
        kit.close()
        trakt.down = false
        val scope2 = TestScope()
        val again = kit(scope2, trakt, files)
        assertNotNull(again.traktAccount())
        nowMs += 60_000L
        refresh(scope2, again)

        val history = trakt.to("POST", "sync/history").single()
        val movie = Json.parseToJsonElement(history.body!!).jsonObject["movies"]!!.jsonArray.single().jsonObject
        assertEquals("tt1", movie["ids"]!!.jsonObject["imdb"]!!.jsonPrimitive.content)
        assertEquals(isoOf(stoppedAt).take(19), movie["watched_at"]!!.jsonPrimitive.content.take(19))
        assertNull(waiting(files))
    }

    private fun isoOf(ms: Long): String = kotlin.time.Instant.fromEpochMilliseconds(ms).toString()
}
