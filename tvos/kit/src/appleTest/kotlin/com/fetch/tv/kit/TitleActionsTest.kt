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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A show's Play with nothing to continue (the Android TV's next-to-watch), a poster's watched
 * mark, and Rate without a tracker.
 */
class TitleActionsTest {

    private val manifest = """{"id":"org.example","version":"1.0.0","name":"Example","resources":["meta"],"types":["series","movie"],"idPrefixes":["tt"],"catalogs":[]}"""
    private val show = """{"meta":{"id":"tt9","type":"series","name":"The Show","videos":[
        {"id":"tt9:0:1","title":"Special","season":0,"episode":1},
        {"id":"tt9:1:1","title":"Pilot","season":1,"episode":1},
        {"id":"tt9:1:2","title":"Two","season":1,"episode":2},
        {"id":"tt9:1:3","title":"Three","season":1,"episode":3}]}}"""
    private val movie = """{"meta":{"id":"tt5","type":"movie","name":"The Film"}}"""

    private object Offline : HttpTransport {
        override suspend fun execute(request: HttpRequest): HttpResponse = HttpResponse(404, "{}")
    }

    private fun kit(scope: TestScope): FetchKit {
        val addons = AddonClient(AddonTransport { url ->
            AddonHttpResponse(200, when {
                url.endsWith("manifest.json") -> manifest
                url.contains("tt9") -> show
                else -> movie
            })
        })
        val kit = FetchKit(addons, scope, MemoryFiles(), MemorySecrets(), Offline, "Apple TV", appVersion = "test")
        kit.install("https://addon.example/manifest.json") { _, _ -> }
        scope.testScheduler.advanceUntilIdle()
        kit.meta("series", "tt9") { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        return kit
    }

    @Test
    fun `a show not started plays its first episode - then the next one`() {
        val scope = TestScope()
        val kit = kit(scope)
        val first = kit.nextToWatch("tt9")!!
        assertEquals("tt9:1:1", first.videoId)
        assertEquals(NextToWatchSummary.KIND_PLAY, first.kind)
        assertEquals(1, first.season)

        kit.setWatched("tt9", listOf("tt9:1:1"), watched = true)
        // Removed from Continue Watching: the page still knows what comes next.
        kit.hideFromContinueWatching("tt9")
        val next = kit.nextToWatch("tt9")!!
        assertEquals("tt9:1:2", next.videoId)
        assertTrue(next.isNext)
    }

    @Test
    fun `a page not opened has no pick`() {
        assertNull(kit(TestScope()).nextToWatch("tt1"))
    }

    @Test
    fun `a poster marks a whole show watched`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertFalse(kit.titleWatched("series", "tt9"))
        var done: Boolean? = null
        kit.setTitleWatched("series", "tt9", watched = true) { value, error -> assertNull(error); done = value }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(true, done)
        assertTrue(kit.titleWatched("series", "tt9"))
        // Specials aside: the special stays unwatched.
        assertEquals(NextToWatchSummary.KIND_PLAY, kit.nextToWatch("tt9")!!.kind)

        kit.setTitleWatched("movie", "tt5", watched = true) { _, error -> assertNull(error) }
        scope.testScheduler.advanceUntilIdle()
        assertTrue(kit.titleWatched("movie", "tt5"))
    }

    @Test
    fun `rating needs a tracker`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.ratingProviders.isEmpty())
        var message: String? = null
        kit.rateTitle("series", "tt9", "The Show", 8) { _, error -> message = error }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(RatingMessages.NOT_CONNECTED, message)
    }

    @Test
    fun `a catalog row turns into a Top 10 chart and back`() {
        val kit = kit(TestScope())
        val catalog = CatalogSummary("org.example", "movie", "top", "Top")
        assertTrue(kit.canChartRows)
        assertFalse(kit.isChartRow(catalog))
        kit.setChartRow(catalog, chart = true)
        assertTrue(kit.isChartRow(catalog))
        kit.setChartRow(catalog, chart = false)
        assertFalse(kit.isChartRow(catalog))
    }

    @Test
    fun `an episode marked watched on a day counts as watched - without a ratings service there are no ratings`() {
        val scope = TestScope()
        val kit = kit(scope)
        assertTrue(kit.setWatchedOn("tt9", listOf("tt9:1:1"), WatchedOnChoice.DAY, "2026-01-02") != null)
        assertEquals("tt9:1:2", kit.nextToWatch("tt9")!!.videoId)
        assertNull(kit.setWatchedOn("tt9", listOf("tt9:1:2"), WatchedOnChoice.DAY, "not a day"))
        assertFalse(kit.hasReleaseDate("tt9", "tt9:1:2"))
        assertFalse(kit.episodeRatingsAvailable)
        var ratings: List<EpisodeRatingSummary>? = null
        kit.episodeRatings("tt9") { value, error -> assertNull(error); ratings = value }
        scope.testScheduler.advanceUntilIdle()
        assertEquals(emptyList(), ratings)
    }
}
