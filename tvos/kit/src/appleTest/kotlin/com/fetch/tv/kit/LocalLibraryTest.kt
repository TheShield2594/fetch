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
}
