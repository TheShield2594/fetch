package com.fetch.desktop.tracking

import com.fetch.desktop.TrackingService
import com.fetch.desktop.TrackingState
import com.fetch.desktop.TrackingState.Companion.nextUp
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A show the addon splits in two seasons and Trakt keeps in one (docs/architecture/watch-sync.md). */
class TrackingStateNumberingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private fun video(season: Int, episode: Int) =
        Video(id = "tt9:$season:$episode", title = "", released = null, thumbnail = null, season = season, episode = episode, overview = null)

    private val addon = listOf(video(1, 1), video(1, 2), video(2, 1), video(2, 2))
    private var addonAnswers: List<Video>? = addon
    private var historyFails = false
    private var traktListFails = false
    private var partial = false
    private var open: List<Video>? = null

    private val http = FakeHttp { request ->
        when (request.url.encodedPath) {
            "/shows/tt9/seasons" -> if (traktListFails) 500 to "{}" else
                200 to """[{"number":1,"episodes":[{"season":1,"number":1},{"season":1,"number":2},{"season":1,"number":3},{"season":1,"number":4}]}]"""
            "/sync/playback" -> 200 to """[{"progress":42,"paused_at":"2024-02-01T10:00:00.000Z","id":2,"type":"episode",
                "episode":{"season":1,"number":4},"show":{"title":"Show","ids":{"imdb":"tt9"}}}]"""
            "/sync/watched/shows" -> 200 to """[{"last_watched_at":"2024-01-03T00:00:00.000Z","show":{"title":"Show","ids":{"imdb":"tt9"}},
                "seasons":[{"number":1,"episodes":[{"number":3,"last_watched_at":"2024-01-03T00:00:00.000Z"}]}]}]"""
            "/sync/history" -> if (historyFails) 503 to "{}" else 200 to "{}"
            "/scrobble/stop" -> if (historyFails) 503 to "{}" else 200 to "{}"
            else -> 200 to if (request.method == "GET") "[]" else "{}"
        }
    }

    private val tracking by lazy {
        TrackingState(
            scope,
            TrackingStore(tmp.root.resolve("tracking.json")).apply { save(TrackingAccounts(trakt = TrackingAccount(testTokens, "me"))) },
            testCredentials, http.client, outboxFile = trackerOutboxFile(tmp.root), addonEpisodes = { _, _ -> addonAnswers }, openEpisodes = { open }, partialEpisodes = { partial }
        )
    }

    /** The addon's season 2, episode 1: Trakt's season 1, episode 3. */
    private fun target(episodes: List<Video> = addon) = PlaybackTarget("tt9", "series", "Show", null, null, null, video(2, 1), episodes)

    private fun until(what: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!what()) delay(10) } }
    private fun bodies(path: String) = synchronized(http.sent) { http.sent.filter { it.request.url.encodedPath == path }.map { it.body.replace(" ", "") } }

    @Test
    fun `a scrobble names the episode by Trakt's numbers`() = runBlocking {
        tracking.scrobble(target(), ScrobbleAction.STOP, 100f).forEach { it.join() }
        val body = bodies("/scrobble/stop").single()
        assertTrue(body, "\"season\":1" in body && "\"number\":3" in body)
    }

    @Test
    fun `marks and unmarks go by Trakt's numbers, asking for the episode lists once`() {
        // A mark made where the page's episode list isn't known asks the addons.
        tracking.setWatched(target(emptyList()), true)
        until { bodies("/sync/history").size == 1 }
        tracking.setWatched(target(emptyList()), false)
        until { bodies("/sync/history/remove").size == 1 }
        (bodies("/sync/history") + bodies("/sync/history/remove")).forEach { assertTrue(it, "\"number\":3" in it && "\"number\":1" in it) }
        assertEquals(1, bodies("/shows/tt9/seasons").size)
    }

    @Test
    fun `resume points, marks and Next Up come back by the addon's numbers`() = runBlocking {
        val snapshot = tracking.sync()!!
        assertEquals("tt9:2:2", snapshot.playback.single().videoId)
        assertEquals(setOf("tt9:2:1"), snapshot.watchedIds)
        val seed = snapshot.synced.getValue(TrackingService.TRAKT).nextUp(true).single()
        assertEquals("tt9:2:1", seed.lastVideoId)
    }

    @Test
    fun `a show whose lists can't be read keeps Trakt's numbers`() = runBlocking {
        addonAnswers = null
        assertEquals("tt9:1:4", tracking.sync()!!.playback.single().videoId)
        addonAnswers = addon
        traktListFails = true
        assertEquals("tt9:1:4", tracking.sync()!!.playback.single().videoId)
        // Asked again next time rather than remembered as unknown.
        traktListFails = false
        assertEquals("tt9:2:2", tracking.sync()!!.playback.single().videoId)
    }

    @Test
    fun `other addons number the show anew`() = runBlocking {
        assertEquals("tt9:2:2", tracking.sync()!!.playback.single().videoId)
        addonAnswers = (1..4).map { video(1, it) }
        tracking.addonsChanged()
        assertEquals("tt9:1:4", tracking.sync()!!.playback.single().videoId)
    }

    @Test
    fun `a media server's list of what it has is no numbering`() = runBlocking {
        partial = true
        // The server has only this episode; by position it would be Trakt's first.
        tracking.scrobble(target(listOf(video(2, 1))), ScrobbleAction.STOP, 100f).forEach { it.join() }
        assertTrue(bodies("/scrobble/stop").single(), "\"number\":3" in bodies("/scrobble/stop").single())
    }

    @Test
    fun `nor is it while its page is open, for reads or for marks`() {
        partial = true
        open = listOf(video(2, 1))
        assertEquals("tt9:2:2", runBlocking { tracking.sync() }!!.playback.single().videoId)
        tracking.setWatched(target(emptyList()), true)
        until { bodies("/sync/history").size == 1 }
        assertTrue(bodies("/sync/history").single(), "\"number\":3" in bodies("/sync/history").single())
    }

    @Test
    fun `an addon's open page saves asking the addons`() = runBlocking {
        open = addon
        addonAnswers = null
        assertEquals("tt9:2:2", tracking.sync()!!.playback.single().videoId)
    }

    @Test
    fun `a finish kept with Trakt's numbers known is that episode whatever addons come`() = runBlocking {
        historyFails = true
        tracking.scrobble(target(), ScrobbleAction.STOP, 100f).forEach { it.join() }
        historyFails = false
        // Now season 2 starts at the fifth.
        addonAnswers = (1..4).map { video(1, it) } + video(2, 1)
        tracking.addonsChanged()
        tracking.outbox!!.drain()!!.join()
        assertTrue(bodies("/sync/history").single(), "\"number\":3" in bodies("/sync/history").single())
    }

    @Test
    fun `a special keeps its numbers and doesn't wait for a list`() = runBlocking {
        historyFails = true
        val special = video(0, 1)
        addonAnswers = listOf(special)
        tracking.scrobble(PlaybackTarget("tt9", "series", "Show", null, null, null, special, listOf(special)), ScrobbleAction.STOP, 100f).forEach { it.join() }
        historyFails = false
        tracking.outbox!!.drain()!!.join()
        assertTrue(tracking.outbox!!.entries.isEmpty())
        assertTrue(bodies("/sync/history").single(), "\"number\":0" in bodies("/sync/history").single())
    }

    @Test
    fun `a finish that waited is mapped when it is sent, and waits on while no addon lists the show`() = runBlocking {
        historyFails = true
        traktListFails = true
        tracking.scrobble(target(), ScrobbleAction.STOP, 100f).forEach { it.join() }
        val kept = tracking.outbox!!.entries.single()
        assertEquals("kept by the addon's numbers", 2 to 1, kept.season to kept.episode)
        assertEquals("Trakt's weren't known", null, kept.serviceEpisode)
        historyFails = false
        traktListFails = false
        addonAnswers = null
        tracking.outbox!!.drain()!!.join()
        assertEquals(1, tracking.outbox!!.entries.size)
        assertEquals("waiting isn't an attempt", 0, tracking.outbox!!.entries.single().attempts)
        assertTrue(bodies("/sync/history").isEmpty())
        addonAnswers = addon
        tracking.outbox!!.drain()!!.join()
        assertTrue(tracking.outbox!!.entries.isEmpty())
        assertTrue("\"number\":3" in bodies("/sync/history").single())
    }
}
