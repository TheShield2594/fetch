package com.fetch.tv.kit

import com.fetch.tv.data.remote.addon.AddonClient
import com.fetch.tv.data.remote.addon.AddonHttpResponse
import com.fetch.tv.data.remote.addon.AddonTransport
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import kotlinx.coroutines.test.TestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lists kept on this Apple TV and the calendar worked out here, for a profile without the website. */
class LocalLibraryTest {

    private class FakeHttp(var answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val nowMs = 1_700_000_000_000L // 14 Nov 2023

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["catalog","meta","stream"],
        "types":["movie","series"],"idPrefixes":["tt"],"catalogs":[{"type":"movie","id":"top","name":"Popular"}]}"""
    private val seriesMeta = """{"meta":{"id":"tt9","type":"series","name":"The Show","poster":"https://img/9.jpg","videos":[
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1,"released":"2023-11-01T00:00:00.000Z"},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2023-11-08T00:00:00.000Z"}]}}"""

    private fun kit(scope: TestScope, http: FakeHttp, files: MemoryFiles = MemoryFiles()) = FetchKit(
        AddonClient(AddonTransport { url ->
            when {
                url.endsWith("manifest.json") -> AddonHttpResponse(200, manifest)
                "/meta/" in url -> AddonHttpResponse(200, seriesMeta)
                else -> AddonHttpResponse(200, """{"metas":[]}""")
            }
        }),
        scope, files, MemorySecrets(), http, "Apple TV",
        now = { nowMs },
        appVersion = "test"
    )

    private fun <T : Any> answer(scope: TestScope, call: ((T?, String?) -> Unit) -> Unit): Pair<T?, String?> {
        var result: T? = null
        var failure: String? = null
        call { value, error -> result = value; failure = error }
        scope.testScheduler.advanceUntilIdle()
        return result to failure
    }

    @Test
    fun `a profile without the website makes its own lists here - and puts titles on them`() {
        val scope = TestScope()
        val files = MemoryFiles()
        val kit = kit(scope, FakeHttp { HttpResponse(404, "") }, files)
        assertTrue(kit.usesLocalLists())

        answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.LOCAL, "Weekend", "", ListPrivacy.PRIVATE, it) }
        val (made, _) = answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.LOCAL, "Later", "For later", ListPrivacy.PRIVATE, it) }
        assertEquals(listOf("Weekend", "Later"), made!!.lists.map { it.name })
        assertTrue(made.supportsReordering)
        // Only private lists here.
        assertNotNull(answer<ListManagement>(scope) { kit.createLibraryList(LibrarySources.LOCAL, "Shared", "", ListPrivacy.PUBLIC, it) }.second)

        val weekend = made.lists.first().id
        val on = assertNotNull(kit.setLocalListed(weekend, "series", "tt9", "The Show", null, on = true))
        assertTrue(on.lists.single { it.key == weekend }.contains)
        assertFalse(kit.localListMembership("series", "tt9").lists.single { it.name == "Later" }.contains)
        assertNull(kit.setLocalListed("gone", "series", "tt9", "The Show", null, on = true))

        val lists = answer<List<LibraryListSummary>>(scope) { kit.libraryLists(it) }.first!!
        assertEquals(listOf("Weekend", "Later"), lists.filter { it.source == LibrarySources.LOCAL }.map { it.name })
        val items = answer<List<LibraryItemSummary>>(scope) { kit.libraryItems(LibrarySources.LOCAL, weekend, it) }.first!!
        assertEquals("The Show", items.single().name)
        assertEquals(nowMs, items.single().addedAt)

        val moved = answer<ListManagement>(scope) { kit.moveLibraryList(LibrarySources.LOCAL, weekend, false, it) }.first!!
        assertEquals(listOf("Later", "Weekend"), moved.lists.map { it.name })
        val left = answer<ListManagement>(scope) { kit.deleteLibraryList(LibrarySources.LOCAL, weekend, it) }.first!!
        assertEquals(listOf("Later"), left.lists.map { it.name })
        // Kept in the profile's folder.
        assertTrue(files.read("local_lists.json")!!.contains("Later"))
    }

    @Test
    fun `the calendar of a profile without the website comes from its history and TMDB`() {
        val scope = TestScope()
        val http = FakeHttp { request ->
            val url = request.url
            when {
                "/find/tt9" in url -> HttpResponse(200, """{"tv_results":[{"id":99}],"movie_results":[]}""")
                "/tv/99" in url -> HttpResponse(200, """{"id":99,"name":"The Show","status":"Returning Series",
                    "last_episode_to_air":{"season_number":1,"episode_number":2,"name":"Two","air_date":"2023-11-08"},
                    "next_episode_to_air":{"season_number":1,"episode_number":3,"name":"Three","air_date":"2023-11-20","episode_type":"finale"}}""")
                else -> HttpResponse(404, "")
            }
        }
        val kit = kit(scope, http)
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        kit.playbackStopped("tt9", "tt9:1:2", positionMs = 2_950_000, durationMs = 3_000_000)
        scope.testScheduler.advanceUntilIdle()

        // Without a TMDB key, it says the calendar is the website's.
        assertNotNull(answer<List<CalendarDaySummary>>(scope) { kit.calendar(30, it) }.second)

        kit.buildTmdbKey = "build-key"
        val (days, error) = answer<List<CalendarDaySummary>>(scope) { kit.calendar(30, it) }
        assertNull(error)
        val entries = days!!.flatMap { it.entries }
        assertEquals(listOf(3, 2), entries.map { it.episode })
        assertEquals(CalendarBadges.SEASON_FINALE, entries.first().badge)
        assertTrue(entries.last().watched)
        assertTrue(http.sent.all { "api_key=build-key" in it.url })
    }

    @Test
    fun `a profile with nothing connected imports into this Apple TV - and has nowhere to import from`() {
        val scope = TestScope()
        val kit = kit(scope, FakeHttp { HttpResponse(404, "") })
        val choices = kit.importChoices()
        assertEquals(ImportPlaces.DEVICE, choices.target.id)
        assertEquals(ImportPlaces.DEVICE_NAME, choices.target.name)
        assertTrue(choices.sources.isEmpty())
        val (summary, failure) = answer<ImportSummary>(scope) { kit.importHistory(ImportPlaces.TRAKT, it) }
        assertNull(summary)
        assertNotNull(failure)
    }

    @Test
    fun `a Stremio account imports into this Apple TV once approved - and is signed out`() {
        val scope = TestScope()
        var approved = false
        val http = FakeHttp { request ->
            val url = request.url
            when {
                "/api/v2/create" in url -> HttpResponse(200, """{"result":{"code":"ABCD","link":"https://link.stremio.com/?code=ABCD"}}""")
                "/api/v2/read" in url -> if (approved) {
                    HttpResponse(200, """{"result":{"authKey":"key"}}""")
                } else {
                    approved = true
                    HttpResponse(200, """{"error":{"code":1,"message":"invalid or expired"}}""")
                }
                url.endsWith("/api/datastoreGet") -> HttpResponse(200, """{"result":[
                    {"_id":"tt1","type":"movie","name":"A Film","state":{"timesWatched":1,"lastWatched":"2023-11-01T00:00:00.000Z"}},
                    {"_id":"tt9","type":"series","name":"The Show","state":{"watched":"tt9:1:2:2:eJxjBgAABAAE"}}]}""")
                url.endsWith("/api/logout") -> HttpResponse(200, """{"result":{"success":true}}""")
                else -> HttpResponse(404, "")
            }
        }
        val kit = kit(scope, http)
        kit.install("https://addon.example/manifest.json") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()

        val (code, codeFailure) = answer<StremioCodeSummary>(scope) { kit.stremioLinkCode(it) }
        assertNull(codeFailure)
        assertEquals("ABCD", code!!.code)
        val (summary, failure) = answer<ImportSummary>(scope) { kit.importFromStremio(code.code, it) }

        assertNull(failure)
        assertEquals(ImportPlaces.STREMIO, summary!!.source.id)
        assertEquals(ImportPlaces.DEVICE, summary.target.id)
        // The film and both episodes, placed by the addon's episode list.
        assertEquals(3, summary.watchedImported)
        assertEquals(0, summary.unreadable)
        assertTrue(http.sent.any { it.url.endsWith("/api/logout") && "\"authKey\":\"key\"" in it.body.orEmpty() })
        assertFalse(summary.signOutUnconfirmed)
    }

    @Test
    fun `a Stremio sign-out Stremio refuses keeps the import - and says so`() {
        val scope = TestScope()
        val http = FakeHttp { request ->
            val url = request.url
            when {
                "/api/v2/read" in url -> HttpResponse(200, """{"result":{"authKey":"key"}}""")
                url.endsWith("/api/datastoreGet") -> HttpResponse(200, """{"result":[
                    {"_id":"tt1","type":"movie","name":"A Film","state":{"timesWatched":1,"lastWatched":"2023-11-01T00:00:00.000Z"}}]}""")
                // Stremio's refusal comes as a 200 with an error object.
                url.endsWith("/api/logout") -> HttpResponse(200, """{"error":{"code":1,"message":"Session does not exist"}}""")
                else -> HttpResponse(404, "")
            }
        }
        val kit = kit(scope, http)

        val (summary, failure) = answer<ImportSummary>(scope) { kit.importFromStremio("ABCD", it) }

        assertNull(failure)
        assertEquals(1, summary!!.watchedImported)
        assertTrue(summary.signOutUnconfirmed)
    }

    @Test
    fun `a Stremio resume point the website doesn't take counts as failed - not imported`() {
        val scope = TestScope()
        val secrets = MemorySecrets()
        secrets.values["website.session"] = """{"serverUrl":"https://fetch.example.com/api","deviceToken":"dt","deviceName":"Apple TV"}"""
        val http = FakeHttp { request ->
            val url = request.url
            when {
                "/api/v2/read" in url -> HttpResponse(200, """{"result":{"authKey":"key"}}""")
                url.endsWith("/api/datastoreGet") -> HttpResponse(200, """{"result":[
                    {"_id":"tt1","type":"movie","name":"Taken","state":{"video_id":"tt1","timeOffset":1200000,"duration":3000000,"lastWatched":"2023-11-10T00:00:00.000Z"}},
                    {"_id":"tt2","type":"movie","name":"Refused","state":{"video_id":"tt2","timeOffset":1200000,"duration":3000000,"lastWatched":"2023-11-10T00:00:00.000Z"}}]}""")
                url.endsWith("/api/logout") -> HttpResponse(200, """{"result":{"success":true}}""")
                url.startsWith("https://fetch.example.com/api") -> when (url.removePrefix("https://fetch.example.com/api").substringBefore('?')) {
                    "/devices/me/profiles" -> HttpResponse(200, """{"profiles":[{"slot":1,"id":"p1","name":"Sam"}]}""")
                    // The website doesn't take the second film's point: it is lost, not kept to send again.
                    "/playback" -> when {
                        request.method != "PUT" -> HttpResponse(200, """{"playback":[]}""")
                        "tt2" in request.body.orEmpty() -> HttpResponse(503, """{"error":"Unavailable"}""")
                        else -> HttpResponse(200, "{}")
                    }
                    "/watch/state" -> HttpResponse(200, """{"movies":[],"episodes":[],"dropped":[]}""")
                    // Nothing is playing on the website, so it takes no pause.
                    "/scrobble/pause" -> HttpResponse(404, """{"error":"Not found"}""")
                    else -> HttpResponse(200, "{}")
                }
                else -> HttpResponse(404, "")
            }
        }
        val kit = FetchKit(
            AddonClient(AddonTransport { url ->
                if (url.endsWith("manifest.json")) AddonHttpResponse(200, manifest) else AddonHttpResponse(200, """{"metas":[]}""")
            }),
            scope, MemoryFiles(), secrets, http, "Apple TV",
            now = { nowMs },
            appVersion = "test"
        )
        kit.sync("1.0") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(ImportPlaces.FETCH, kit.importChoices().target.id)

        val (summary, failure) = answer<ImportSummary>(scope) { kit.importFromStremio("ABCD", it) }

        assertNull(failure)
        assertEquals(ImportPlaces.FETCH, summary!!.target.id)
        assertTrue(http.sent.any { it.method == "PUT" && it.url.endsWith("/playback") && "tt1" in it.body.orEmpty() })
        assertTrue(http.sent.any { it.method == "PUT" && it.url.endsWith("/playback") && "tt2" in it.body.orEmpty() })
        assertEquals(1, summary.progressImported)
        assertEquals(1, summary.failed)
    }

    @Test
    fun `a Stremio code that is never approved fails without reading the library`() {
        val scope = TestScope()
        val http = FakeHttp { request ->
            if ("/api/v2/read" in request.url) HttpResponse(200, """{"error":{"code":1,"message":"invalid or expired"}}""")
            else HttpResponse(404, "")
        }
        val kit = kit(scope, http)

        val (summary, failure) = answer<ImportSummary>(scope) { kit.importFromStremio("ABCD", it) }

        assertNull(summary)
        assertEquals(FetchKit.STREMIO_EXPIRED, failure)
        assertTrue(http.sent.none { "datastoreGet" in it.url || "logout" in it.url })
    }
}
