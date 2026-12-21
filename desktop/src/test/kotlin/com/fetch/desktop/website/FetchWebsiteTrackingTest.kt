package com.fetch.desktop.website

import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.website.api.FetchWebsiteProgress
import com.fetch.tv.data.website.api.WebsiteSession
import com.fetch.desktop.ListProvider
import com.fetch.desktop.ListPrivacy
import com.fetch.desktop.ListsState
import com.fetch.desktop.TrackingState
import com.fetch.desktop.WatchTime
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.history.ProgressEntry
import com.fetch.tv.data.history.ProgressFile
import com.fetch.desktop.localListsFile
import com.fetch.desktop.tracking.FakeHttp
import com.fetch.desktop.tracking.TrackingOptions
import com.fetch.desktop.tracking.TrackingStore
import com.fetch.desktop.tracking.WatchProgressSourceOption
import com.fetch.desktop.tracking.LibrarySourceOption
import com.fetch.desktop.tracking.playbackForSource
import com.fetch.desktop.tracking.testCredentials
import com.fetch.tv.data.website.FetchWebsiteProgressProjection
import com.fetch.tv.data.website.FetchWebsiteTrackingSnapshot
import com.fetch.tv.data.website.WebsiteList
import com.fetch.tv.data.website.WebsiteListItem
import com.fetch.tv.data.website.WebsitePlayback
import com.fetch.tv.data.website.WebsiteWatchState
import com.fetch.tv.data.website.WebsiteWatchedEpisode
import com.fetch.tv.data.website.WebsiteWatchedMovie
import com.fetch.tv.domain.model.ContentType
import com.fetch.tv.domain.model.MetaPreview
import com.fetch.tv.domain.model.PosterShape
import com.fetch.tv.domain.model.Video
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FetchWebsiteTrackingTest {
    private val dir: File = Files.createTempDirectory("web-tracking").toFile()

    private val profilesJson = """{"profiles":[{"slot":1,"id":"p-main","name":"Me"},{"slot":2,"id":"p-kid","name":"Kid","hasPin":true}]}"""

    private val playbackJson = """{"playback":[
        {"id":"pb-1","type":"episode","imdbId":"tt0903747","season":2,"episode":7,"progress":39.9,
         "positionSeconds":1130,"durationSeconds":2832,"pausedAt":"2026-10-20T20:15:00Z","name":"Breaking Bad"},
        {"id":"pb-2","type":"movie","imdbId":"tt1","progress":42.0,"pausedAt":"2026-10-19T20:00:00Z"}
    ]}"""

    private val watchStateJson = """{"movies":[{"imdbId":"tt2","watchedAt":"2026-10-01T00:00:00Z","name":"Heat"}],
        "episodes":[{"imdbId":"tt-show","season":1,"episode":3,"watchedAt":"2026-10-21T00:00:00Z","name":"A Show"}],"dropped":[]}"""

    private val listsJson = """{"lists":[{"id":"l-custom","name":"Halloween","kind":"custom"},{"id":"l-watch","name":"Watchlist","kind":"watchlist"}]}"""

    /** The website's routes for one profile, with the list items paged as it pages them. */
    private fun routes(request: Request): Pair<Int, String> {
        val path = request.url.encodedPath
        val cursor = request.url.queryParameter("cursor")
        return when {
            path == "/devices/me/profiles" -> 200 to profilesJson
            path == "/playback" && request.method == "GET" -> 200 to playbackJson
            path == "/watch/state" -> 200 to watchStateJson
            path == "/lists" && request.method == "GET" -> 200 to listsJson
            path == "/lists" && request.method == "POST" -> 201 to """{"list":{"id":"l-new","name":"Weekend","kind":"custom"}}"""
            path == "/lists/l-watch/items" && request.method == "GET" && cursor == null ->
                200 to """{"items":[{"type":"movie","imdbId":"tt1","addedAt":"2026-10-01T00:00:00Z","metadata":{"name":"A Film","year":1999}}],"nextCursor":"c2"}"""
            path == "/lists/l-watch/items" && request.method == "GET" ->
                200 to """{"items":[{"type":"series","imdbId":"tt-show","title":"A Show"}]}"""
            path == "/lists/l-custom/items" && request.method == "GET" -> 200 to """{"items":[]}"""
            path == "/lists/l-watch" && request.method == "DELETE" -> 400 to """{"error":"The watchlist can't be deleted"}"""
            else -> 200 to "{}"
        }
    }

    private fun paired(fake: FakeHttp): FetchWebsiteState {
        val store = WebsiteStore(File(dir, "website.json"))
        store.save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC")))
        return FetchWebsiteState(store, fake.client)
    }

    private fun tracker(scope: CoroutineScope, fake: FakeHttp, slot: Int = 1, website: FetchWebsiteState = paired(fake)) =
        FetchWebsiteTracker(website, slot, scope, conflictRetryMs = 1L)

    /**
     * Waits until no work launched in this scope is left, including work that finishing work
     * launches (a stop scrobble's read-back, a conflict's retry). Joining one snapshot of the
     * children missed those and raced the assertions.
     */
    private suspend fun CoroutineScope.settle() {
        while (true) {
            val running = coroutineContext.job.children.filter { it.isActive }.toList()
            if (running.isEmpty()) return
            running.forEach { it.join() }
        }
    }

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val episode = PlaybackTarget(
        contentId = "tt0903747", contentType = "series", name = "Breaking Bad", poster = "https://img/bb.jpg", backdrop = null, logo = null,
        video = Video("tt0903747:2:7", "Ep 7", null, null, season = 2, episode = 7, overview = null)
    )
    private val film = PlaybackTarget("tt1", "movie", "A Film", null, null, null, video = null)

    private val preview = MetaPreview(
        id = "tt0111161", type = ContentType.MOVIE, name = "The Shawshank Redemption", poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = "1994", imdbRating = null, genres = emptyList()
    )

    // --- Reading ---

    @Test
    fun `a read takes the profile's resume points, watch state and every page of its lists`() = runBlocking {
        val fake = FakeHttp(::routes)
        val tracker = tracker(this, fake)

        assertTrue(tracker.refresh())

        val snapshot = tracker.snapshot!!
        assertEquals("p-main", snapshot.websiteProfileId)
        assertEquals(listOf("pb-1", "pb-2"), snapshot.playback.map { it.id })
        assertEquals(listOf("tt1", "tt-show"), snapshot.listItems["l-watch"].orEmpty().map { it.imdbId })
        assertEquals("c2", fake.sent.last { it.request.url.encodedPath == "/lists/l-watch/items" }.request.url.queryParameter("cursor"))
        assertTrue(fake.sent.filter { it.request.url.encodedPath != "/devices/me/profiles" }.all { it.request.header("x-profile-id") == "p-main" })
        // A second read within the minute is skipped; a forced one isn't.
        val sent = fake.sent.size
        assertFalse(tracker.refresh())
        assertEquals(sent, fake.sent.size)
        assertTrue(tracker.refresh(force = true))
    }

    @Test
    fun `a locked profile shows nothing, and a failed read keeps what was read`() = runBlocking {
        var failing = false
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profilesJson
                failing -> 500 to "{}"
                request.header("x-profile-id") == "p-kid" -> 401 to """{"error":"Locked","code":"profile_verification_required"}"""
                else -> routes(request)
            }
        }
        val kid = tracker(this, fake, slot = 2)
        kid.refresh()
        assertTrue(kid.snapshot!!.locked)
        assertTrue(kid.libraryLists().isEmpty())

        val main = tracker(this, fake)
        main.refresh()
        failing = true
        assertFalse(main.refresh(force = true))
        assertEquals(2, main.snapshot!!.playback.size)
    }

    @Test
    fun `nothing is read or sent while not paired`() = runBlocking {
        val fake = FakeHttp(::routes)
        val tracker = FetchWebsiteTracker(null, 1, this)
        assertFalse(tracker.refresh())
        tracker.scrobble(film, ScrobbleAction.STOP, 95f)
        tracker.savePosition(film, 60_000, 6_000_000)
        assertFalse(tracker.paired)
        assertTrue(fake.sent.isEmpty())
    }

    // --- Writing ---

    @Test
    fun `a scrobble names the episode under its series, then the website is read again`() = runBlocking {
        val fake = FakeHttp(::routes)
        val tracker = tracker(this, fake)
        tracker.scrobble(episode, ScrobbleAction.STOP, 92.5f)
        settle()

        val sent = fake.sent.single { it.request.url.encodedPath == "/scrobble/stop" }
        val body = json(sent.body)
        assertEquals("episode", body["type"]!!.jsonPrimitive.content)
        assertEquals("tt0903747", body["seriesImdbId"]!!.jsonPrimitive.content)
        assertEquals("2", body["season"]!!.jsonPrimitive.content)
        assertEquals("7", body["episode"]!!.jsonPrimitive.content)
        assertEquals("92.5", body["progress"]!!.jsonPrimitive.content)
        assertEquals("p-main", sent.request.header("x-profile-id"))
        assertTrue("a stop reads the website back", fake.sent.any { it.request.url.encodedPath == "/watch/state" })

        // Titles without an IMDb id reach the website too, under their TMDB or anime id.
        tracker.scrobble(film.copy(contentId = "tmdb:5"), ScrobbleAction.START, 1f)
        assertEquals(2, fake.sent.count { it.request.url.encodedPath.startsWith("/scrobble/") })
    }

    @Test
    fun `a finished stop the website didn't take is sent again as a watch, marked as a replay`() = runBlocking {
        var down = true
        val fake = FakeHttp { request ->
            if (down && request.method == "POST") 503 to """{"error":"down"}""" else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.scrobble(episode, ScrobbleAction.STOP, 95f)
        settle()
        assertTrue(fake.sent.any { it.request.url.encodedPath == "/scrobble/stop" })

        down = false
        fake.sent.clear()
        tracker.refresh(force = true)

        val watch = fake.sent.single { it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertEquals("true", json(watch.body)["replay"]!!.jsonPrimitive.content)
        assertEquals("7", json(watch.body)["episode"]!!.jsonPrimitive.content)
        assertNotNull(json(watch.body)["watchedAt"])

        // Sent once: the next read finds nothing waiting.
        tracker.refresh(force = true)
        assertEquals(1, fake.sent.count { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
    }

    @Test
    fun `two finishes of a title the website didn't take are two plays`() = runBlocking {
        var down = true
        var clock = 1_000_000L
        val fake = FakeHttp { request ->
            if (down && request.method == "POST") 503 to """{"error":"down"}""" else routes(request)
        }
        val tracker = FetchWebsiteTracker(paired(fake), 1, this, now = { clock }, conflictRetryMs = 1L)
        tracker.scrobble(film, ScrobbleAction.STOP, 95f)
        clock += 3 * 60 * 60_000L
        tracker.scrobble(film, ScrobbleAction.STOP, 92f)
        settle()

        down = false
        fake.sent.clear()
        tracker.refresh(force = true)
        val watches = fake.sent.filter { it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertEquals(2, watches.size)
        assertEquals(2, watches.map { json(it.body)["watchedAt"]!!.jsonPrimitive.content }.distinct().size)
        assertTrue(watches.all { json(it.body)["replay"]!!.jsonPrimitive.content == "true" })
    }

    @Test
    fun `a finish waiting is replaced by an unmark made since`() = runBlocking {
        var down = true
        val fake = FakeHttp { request ->
            val write = request.method == "POST" || request.method == "DELETE"
            if (down && write) 503 to """{"error":"down"}""" else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        tracker.scrobble(episode, ScrobbleAction.STOP, 95f)
        tracker.scrobble(episode, ScrobbleAction.STOP, 95f)
        tracker.setWatched(episode, watched = false)
        settle()

        down = false
        fake.sent.clear()
        tracker.refresh(force = true)
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
        assertEquals(1, fake.sent.count { it.request.method == "DELETE" })
    }

    @Test
    fun `a failed stop is sent again only as the website profile that played`() = runBlocking {
        var profiles = profilesJson
        lateinit var website: FetchWebsiteState
        var down = true
        val fake = FakeHttp { request ->
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profiles
                request.url.encodedPath == "/scrobble/stop" -> {
                    // A sync gives the slot to another website profile while the stop is out.
                    profiles = """{"profiles":[{"slot":1,"id":"p-other","name":"Other"}]}"""
                    runBlocking { website.sync.profiles() }
                    503 to """{"error":"down"}"""
                }
                down && request.method == "POST" -> 503 to """{"error":"down"}"""
                else -> routes(request)
            }
        }
        website = paired(fake)
        val tracker = tracker(this, fake, website = website)
        tracker.refresh(force = true)

        tracker.scrobble(film, ScrobbleAction.STOP, 95f)
        settle()
        down = false
        fake.sent.clear()
        tracker.refresh(force = true)
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
    }

    @Test
    fun `a resume point saved before a pause or stop reaches the website before it`() = runBlocking {
        val done = java.util.Collections.synchronizedList(mutableListOf<String>())
        val fake = FakeHttp { request ->
            val path = request.url.encodedPath
            if (path == "/playback" && request.method == "PUT") Thread.sleep(300)
            routes(request).also { if (request.method != "GET") done += "${request.method} $path" }
        }
        val tracker = tracker(this, fake)
        tracker.savePosition(film, 3_000_000, 6_000_000)
        tracker.scrobble(film, ScrobbleAction.STOP, 85f)
        settle()
        assertEquals(listOf("PUT /playback", "POST /scrobble/stop"), done.filter { it != "POST /watch" })
    }

    @Test
    fun `watched marks go to the website and land in the held snapshot`() = runBlocking {
        val fake = FakeHttp(::routes)
        val tracker = tracker(this, fake)
        tracker.refresh()

        tracker.setWatched(episode, watched = true)
        val watch = fake.sent.single { it.request.url.encodedPath == "/watch" }
        assertEquals("POST", watch.request.method)
        assertEquals("episode", json(watch.body)["type"]!!.jsonPrimitive.content)
        assertNotNull(json(watch.body)["watchedAt"])
        assertTrue(tracker.progress.isWatched("tt0903747", 2, 7))
        assertTrue("watching clears the resume point", tracker.snapshot!!.playback.none { it.id == "pb-1" })

        tracker.setWatched(episode, watched = false)
        assertEquals("DELETE", fake.sent.last().request.method)
        assertEquals("/series/tt0903747/season/2/episode/7/watch", fake.sent.last().request.url.encodedPath)
        assertFalse(tracker.progress.isWatched("tt0903747", 2, 7))

        tracker.setWatched(film, watched = false)
        assertEquals("/watch/movie/tt1", fake.sent.last().request.url.encodedPath)

        // Specials can't be unmarked there.
        val sent = fake.sent.size
        tracker.setWatched(episode.copy(video = episode.video!!.copy(id = "tt0903747:0:1", season = 0, episode = 1)), watched = false)
        assertEquals(sent, fake.sent.size)
    }

    @Test
    fun `a mark or unmark the website didn't take is kept, shown over every read, and sent again`() = runBlocking {
        var down = false
        val fake = FakeHttp { request ->
            val write = request.url.encodedPath == "/watch" && request.method == "POST" || request.method == "DELETE"
            if (down && write) 503 to """{"error":"down"}""" else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        val heat = PlaybackTarget("tt2", "movie", "Heat", null, null, null, video = null)
        assertTrue(tracker.progress.isWatched("tt2", null, null))

        // The server is rebooting: the unmark and a dated mark fail, but show at once.
        down = true
        tracker.setWatched(heat, watched = false)
        tracker.setWatched(episode, watched = true, time = WatchTime(atMs = 1_000L))
        assertFalse(tracker.progress.isWatched("tt2", null, null))
        assertTrue(tracker.progress.isWatched("tt0903747", 2, 7))

        // The website's next read, still without them, doesn't undo them on screen (#1523).
        tracker.refresh(force = true)
        assertFalse(tracker.progress.isWatched("tt2", null, null))
        assertTrue(tracker.progress.isWatched("tt0903747", 2, 7))

        // Back up: both go before the next read, the mark with its own time, then aren't sent again.
        down = false
        fake.sent.clear()
        tracker.refresh(force = true)
        assertEquals("/watch/movie/tt2", fake.sent.single { it.request.method == "DELETE" }.request.url.encodedPath)
        val mark = fake.sent.single { it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertEquals("1970-01-01T00:00:01Z", json(mark.body)["watchedAt"]!!.jsonPrimitive.content)
        assertNull("a mark made by hand isn't a replay", json(mark.body)["replay"])
        fake.sent.clear()
        tracker.refresh(force = true)
        assertTrue(fake.sent.none { it.request.method == "DELETE" || it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
    }

    @Test
    fun `a mark whose answer was lost keeps one client write id across its retries, and a new mark gets a new one`() = runBlocking {
        var down = true
        val fake = FakeHttp { request ->
            val write = request.url.encodedPath == "/watch" && request.method == "POST" || request.method == "DELETE"
            if (down && write) 503 to """{"error":"down"}""" else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)

        // The website takes the mark but its answer is lost (#1532): it waits, and is sent again.
        tracker.setWatched(episode, watched = true)
        down = false
        tracker.refresh(force = true)

        val attempts = fake.sent.filter { it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertEquals(2, attempts.size)
        val ids = attempts.map { json(it.body)["clientWriteId"]!!.jsonPrimitive.content }
        assertEquals("every retry of one write sends its one id", 1, ids.toSet().size)
        assertTrue(ids[0].length in 8..64)

        // A new mark of the same title is a new write: a new id, so a deliberate rewatch still counts.
        tracker.setWatched(episode, watched = true)
        val next = fake.sent.last { it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertNotEquals(ids[0], json(next.body)["clientWriteId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the last thing done to a title is what waits, and one the website refuses for good is dropped`() = runBlocking {
        var answer = 503 to """{"error":"down"}"""
        val fake = FakeHttp { request ->
            val write = request.url.encodedPath == "/watch" && request.method == "POST" || request.method == "DELETE"
            if (write) answer else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)

        tracker.setWatched(episode, watched = true)
        tracker.setWatched(episode, watched = false)
        answer = 200 to "{}"
        fake.sent.clear()
        tracker.refresh(force = true)
        // Only the unmark: the mark it replaced is never sent.
        assertEquals(1, fake.sent.count { it.request.method == "DELETE" })
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })

        answer = 400 to """{"error":"Unknown title"}"""
        tracker.setWatched(film, watched = true)
        answer = 200 to "{}"
        fake.sent.clear()
        tracker.refresh(force = true)
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
    }

    @Test
    fun `a kept mark goes only to the website profile it was made for`() = runBlocking {
        var down = false
        var profiles = profilesJson
        val fake = FakeHttp { request ->
            val write = request.url.encodedPath == "/watch" && request.method == "POST" || request.method == "DELETE"
            when {
                request.url.encodedPath == "/devices/me/profiles" -> 200 to profiles
                down && write -> 503 to """{"error":"down"}"""
                else -> routes(request)
            }
        }
        val website = paired(fake)
        val tracker = tracker(this, fake, website = website)
        tracker.refresh(force = true)

        down = true
        tracker.setWatched(film, watched = true)
        // Slot 1 is given to another website profile before the mark goes up.
        profiles = """{"profiles":[{"slot":1,"id":"p-other","name":"Other"}]}"""
        website.sync.profiles()
        down = false
        fake.sent.clear()
        tracker.refresh(force = true)
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
    }

    @Test
    fun `a kept mark undone once the website is back goes up as the unmark alone`() = runBlocking {
        var answer = 503 to """{"error":"down"}"""
        val fake = FakeHttp { request ->
            val write = request.url.encodedPath == "/watch" && request.method == "POST" || request.method == "DELETE"
            if (write) answer else routes(request)
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        tracker.setWatched(episode, watched = true)
        // Unmarked once the website is back: only the unmark is sent, by the unmark itself.
        answer = 200 to "{}"
        fake.sent.clear()
        tracker.setWatched(episode, watched = false)
        tracker.refresh(force = true)
        assertEquals(1, fake.sent.count { it.request.method == "DELETE" })
        assertTrue(fake.sent.none { it.request.url.encodedPath == "/watch" && it.request.method == "POST" })
        assertFalse(tracker.progress.isWatched("tt0903747", 2, 7))
    }

    @Test
    fun `an unmark made while a kept mark is on its way goes up after it`() = runBlocking {
        var down = true
        val markArrived = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val fake = FakeHttp { request ->
            val mark = request.url.encodedPath == "/watch" && request.method == "POST"
            val write = mark || request.method == "DELETE"
            when {
                down && write -> 503 to """{"error":"down"}"""
                mark -> {
                    markArrived.countDown()
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    200 to "{}"
                }
                else -> routes(request)
            }
        }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        tracker.setWatched(episode, watched = true)
        down = false

        val retry = launch(kotlinx.coroutines.Dispatchers.Default) { tracker.refresh(force = true) }
        assertTrue(markArrived.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val unmark = launch(kotlinx.coroutines.Dispatchers.Default) { tracker.setWatched(episode, watched = false) }
        kotlinx.coroutines.delay(200)
        assertTrue("waits for the mark already out", fake.sent.none { it.request.method == "DELETE" })
        release.countDown()
        retry.join()
        unmark.join()
        val writes = fake.sent.toList().filter { it.request.method == "DELETE" || it.request.url.encodedPath == "/watch" && it.request.method == "POST" }
        assertEquals("DELETE", writes.last().request.method)
        assertFalse(tracker.progress.isWatched("tt0903747", 2, 7))
    }

    @Test
    fun `resume points go up by the second, at most every half minute per title`() = runBlocking {
        var clock = 1_000_000L
        val fake = FakeHttp(::routes)
        val tracker = FetchWebsiteTracker(paired(fake), 1, this, now = { clock })

        tracker.savePosition(episode, 61_500, 2_700_000); settle()
        clock += 10_000
        tracker.savePosition(episode, 71_500, 2_700_000); settle()
        // Not started, or nearly done: left to the scrobbles.
        tracker.savePosition(film, 1_000, 6_000_000)
        tracker.savePosition(film, 5_000_000, 6_000_000)
        clock += 30_000
        tracker.savePosition(episode, 101_500, 2_700_000); settle()

        val puts = fake.sent.filter { it.request.url.encodedPath == "/playback" && it.request.method == "PUT" }
        assertEquals(listOf("61", "101"), puts.map { json(it.body)["positionSeconds"]!!.jsonPrimitive.content })
        assertEquals("2700", json(puts[0].body)["durationSeconds"]!!.jsonPrimitive.content)
        assertEquals("episode", json(puts[0].body)["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `leaving Continue Watching drops the title's resume points there`() = runBlocking {
        val fake = FakeHttp(::routes)
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        assertEquals(true, tracker.forgetPosition("tt0903747", null, null))

        val delete = fake.sent.single { it.request.method == "DELETE" }
        assertEquals("/playback/pb-1", delete.request.url.encodedPath)
        assertTrue(tracker.snapshot!!.playback.none { it.imdbId == "tt0903747" })
    }

    @Test
    fun `a removal the website can't take now says so, and its retry spares a point saved since`() = runBlocking {
        var offline = false
        val fake = FakeHttp { request -> if (offline) throw java.io.IOException("offline") else routes(request) }
        val tracker = tracker(this, fake)
        tracker.refresh(force = true)
        offline = true
        // Unreachable: try again later (the Apple TV keeps it in its outbox).
        assertEquals(null, tracker.forgetPosition("tt0903747", null, null))

        offline = false
        // Sent again, dated well before the point pb-1 was saved (20 Oct 2026 20:15): it stays.
        assertEquals(true, tracker.forgetPosition("tt0903747", null, null, beforeMs = java.time.Instant.parse("2026-10-20T19:00:00Z").toEpochMilli()))
        assertTrue(fake.sent.none { it.request.method == "DELETE" })
        // Dated after it: it goes.
        assertEquals(true, tracker.forgetPosition("tt0903747", null, null, beforeMs = java.time.Instant.parse("2026-10-20T21:00:00Z").toEpochMilli()))
        assertEquals("/playback/pb-1", fake.sent.single { it.request.method == "DELETE" }.request.url.encodedPath)
        // Kept for another website profile than the one in the slot now: dropped unsent.
        assertEquals(false, tracker.forgetPosition("tt1", null, null, forProfileId = "p-other"))
        assertEquals(1, fake.sent.count { it.request.method == "DELETE" })
    }

    // --- Continue Watching ---

    private fun snapshot(playback: List<WebsitePlayback> = emptyList(), watchState: WebsiteWatchState = WebsiteWatchState()) =
        FetchWebsiteTrackingSnapshot(1, "p-main", playback, watchState, fetchedAtMs = 1L)

    @Test
    fun `resume points become Continue Watching entries, by the second when the website has them`() {
        val projection = FetchWebsiteProgressProjection(
            snapshot(
                playback = listOf(
                    WebsitePlayback("pb-1", "episode", "tt-show", 2, 7, 39.9, 1130, 2832, "2026-10-20T20:15:00Z", "A Show"),
                    WebsitePlayback("pb-2", "movie", "tt1", progress = 42.0, pausedAt = "2026-10-19T20:00:00Z")
                ),
                watchState = WebsiteWatchState(movies = listOf(WebsiteWatchedMovie("tt2", "2026-10-01T00:00:00Z")))
            )
        )
        val (show, movie) = FetchWebsiteProgress.entries(projection)
        assertEquals("tt-show:2:7", show.videoId)
        assertEquals(1_130_000L, show.positionMs)
        assertEquals(2_832_000L, show.durationMs)
        assertNull(show.remotePercent)
        assertEquals("fetch_website", show.source)
        assertEquals(0L, movie.durationMs)
        assertEquals(42f, movie.remotePercent)
        assertEquals(setOf("tt2"), FetchWebsiteProgress.watchedIds(projection))
    }

    @Test
    fun `newer activity there wins, keeping the artwork held here`() {
        val local = ProgressEntry(
            contentId = "tt1", contentType = "movie", name = "A Film", poster = "https://addon/poster.jpg", backdrop = "https://addon/bg.jpg",
            videoId = "tt1", positionMs = 60_000, durationMs = 6_000_000, lastWatched = 10L
        )
        val remote = local.copy(poster = "https://metahub/p", backdrop = null, positionMs = 120_000, lastWatched = 20L, source = "fetch_website")
        val merged = FetchWebsiteProgress.merge(ProgressFile(entries = listOf(local)), listOf(remote), setOf("tt9"), emptyList())
        val entry = merged.entries.single()
        assertEquals(120_000L, entry.positionMs)
        assertEquals("https://addon/poster.jpg", entry.poster)
        assertEquals("https://addon/bg.jpg", entry.backdrop)
        assertEquals(listOf("tt9"), merged.watched)

        // Older there: what is here stays.
        assertEquals(60_000L, FetchWebsiteProgress.merge(ProgressFile(entries = listOf(local)), listOf(remote.copy(lastWatched = 5L)), emptySet(), emptyList()).entries.single().positionMs)
    }

    @Test
    fun `a film watched there since its resume point here leaves Continue Watching, a rewatch since stays`() {
        val stoppedAt = 1_800_000_000_000L
        // Stopped at 85%: past the website's 80%, short of this device's own finish line.
        val local = ProgressEntry(
            contentId = "tt1", contentType = "movie", name = "A Film", poster = null, backdrop = null,
            videoId = "tt1", positionMs = 5_100_000, durationMs = 6_000_000, lastWatched = stoppedAt
        )
        val file = ProgressFile(entries = listOf(local))
        // The website's clock a little behind this device's still reads as the same stop.
        val gone = FetchWebsiteProgress.merge(file, emptyList(), setOf("tt1"), emptyList(), mapOf("tt1" to stoppedAt - 60_000))
        assertTrue(gone.entries.isEmpty())
        assertTrue("tt1" in gone.watched)

        // Started again an hour after that watch: the rewatch's point stays.
        val rewatch = local.copy(positionMs = 600_000, lastWatched = stoppedAt + 60 * 60_000L)
        val kept = FetchWebsiteProgress.merge(ProgressFile(entries = listOf(rewatch)), emptyList(), setOf("tt1"), emptyList(), mapOf("tt1" to stoppedAt))
        assertEquals(listOf(rewatch), kept.entries)

        // An episode is left to Next Up.
        val ep = local.copy(contentId = "tt9", contentType = "series", videoId = "tt9:1:1", season = 1, episode = 1)
        assertEquals(listOf(ep), FetchWebsiteProgress.merge(ProgressFile(entries = listOf(ep)), emptyList(), emptySet(), emptyList(), mapOf("tt9" to stoppedAt)).entries)
    }

    @Test
    fun `a show watched further there becomes caught up, to come back as Next Up`() {
        val projection = FetchWebsiteProgressProjection(
            snapshot(
                watchState = WebsiteWatchState(
                    episodes = listOf(
                        WebsiteWatchedEpisode("tt-show", 1, 2, "2026-10-02T00:00:00Z", "A Show"),
                        WebsiteWatchedEpisode("tt-show", 1, 3, "2026-10-03T00:00:00Z", "A Show"),
                        WebsiteWatchedEpisode("tt-other", 1, 1, "2026-10-01T00:00:00Z", "Other")
                    )
                )
            )
        )
        val nextUp = FetchWebsiteProgress.nextUp(projection, preferFurthest = true)
        assertEquals(listOf("tt-show:1:3", "tt-other:1:1"), nextUp.map { it.lastVideoId })

        val seedAt = nextUp.first().at
        val stale = ProgressEntry("tt-show", "series", "A Show", videoId = "tt-show:1:1", season = 1, episode = 1, positionMs = 5_000, durationMs = 60_000, lastWatched = seedAt - 1)
        val fresh = ProgressEntry("tt-other", "series", "Other", videoId = "tt-other:1:2", season = 1, episode = 2, positionMs = 0, durationMs = 0, lastWatched = seedAt, upNext = true)
        val merged = FetchWebsiteProgress.merge(ProgressFile(entries = listOf(stale, fresh)), emptyList(), FetchWebsiteProgress.watchedIds(projection), nextUp)

        assertEquals(listOf("tt-other"), merged.entries.map { it.contentId })
        assertEquals(listOf("tt-show"), merged.caughtUp.map { it.contentId })
        assertTrue("tt-show:1:3" in merged.watched)
        // Read again, nothing changes.
        assertEquals(merged, FetchWebsiteProgress.merge(merged, emptyList(), FetchWebsiteProgress.watchedIds(projection), nextUp))
    }

    @Test
    fun `the website is offered as a source by the TV's names, and picks only its own resume points`() {
        assertEquals(WatchProgressSourceOption.FETCH_WEBSITE, TrackingOptions(watchProgressSource = "FETCH_WEBSITE").progress)
        assertEquals(LibrarySourceOption.FETCH_WEBSITE, TrackingOptions(librarySource = "FETCH_WEBSITE").library)
        val trakt = ProgressEntry("tt1", "movie", "A", videoId = "tt1", positionMs = 0, durationMs = 0, lastWatched = 1, remotePercent = 10f, source = "trakt")
        val web = trakt.copy(contentId = "tt2", videoId = "tt2", source = "fetch_website")
        val connected = setOf(WatchProgressSourceOption.TRAKT, WatchProgressSourceOption.FETCH_WEBSITE)
        assertEquals(listOf(web), playbackForSource(listOf(trakt, web), WatchProgressSourceOption.FETCH_WEBSITE, connected))
        assertEquals(listOf(trakt), playbackForSource(listOf(trakt, web), WatchProgressSourceOption.TRAKT, connected))
    }

    // --- Library ---

    private fun lists(scope: CoroutineScope, tracker: FetchWebsiteTracker): ListsState {
        val tracking = TrackingState(scope, TrackingStore(File(dir, "tracking.json")), testCredentials, FakeHttp.always(200, "[]").client, website = { tracker })
        return ListsState(scope, tracking, localListsFile(dir), { emptyList() }, { _, _ -> }, onMessage = {}, website = tracker)
    }

    @Test
    fun `the website's lists become Library tabs, watchlist first, in the website's order`() = runBlocking {
        val tracker = tracker(this, FakeHttp(::routes))
        val lists = lists(this, tracker)
        assertEquals(listOf(ListProvider.LOCAL, ListProvider.FETCH_WEBSITE), lists.providers)
        lists.refresh(); settle()

        val tabs = lists.lists(ListProvider.FETCH_WEBSITE)
        assertEquals(listOf("fetch:list:l-watch", "fetch:list:l-custom"), tabs.map { it.key })
        assertEquals(listOf("tt1", "tt-show"), tabs[0].items.map { it.id })
        assertEquals(listOf("movie", "series"), tabs[0].items.map { it.type })
        assertEquals("A Film", tabs[0].items[0].name)
        assertEquals("1999", tabs[0].items[0].releaseInfo)
        assertFalse("the watchlist can't be renamed or deleted", tabs[0].editable)
        assertTrue(tabs[1].editable)
    }

    @Test
    fun `titles go on and off website lists, and lists are made, renamed and deleted there`() = runBlocking {
        // The custom list holds what was added to it, as the website would.
        val custom = mutableListOf<String>()
        val fake = FakeHttp { request ->
            val path = request.url.encodedPath
            when {
                path == "/lists/l-custom/items" && request.method == "POST" -> {
                    custom += json(Buffer().also { request.body!!.writeTo(it) }.readUtf8())["imdbId"]!!.jsonPrimitive.content
                    201 to "{}"
                }
                path.startsWith("/lists/l-custom/items/") && request.method == "DELETE" -> {
                    custom.remove(path.substringAfterLast('/'))
                    204 to ""
                }
                path == "/lists/l-custom/items" -> 200 to """{"items":[${custom.joinToString(",") { """{"type":"movie","imdbId":"$it"}""" }}]}"""
                else -> routes(request)
            }
        }
        val tracker = tracker(this, fake)
        val lists = lists(this, tracker)
        lists.refresh(); settle()

        lists.apply(preview, mapOf("fetch:list:l-custom" to true)); settle()
        val add = fake.sent.single { it.request.url.encodedPath == "/lists/l-custom/items" && it.request.method == "POST" }
        assertEquals("movie", json(add.body)["type"]!!.jsonPrimitive.content)
        assertEquals("tt0111161", json(add.body)["imdbId"]!!.jsonPrimitive.content)
        assertTrue(lists.isMember(lists.lists(ListProvider.FETCH_WEBSITE)[1], preview.id))

        lists.apply(preview, mapOf("fetch:list:l-custom" to false)); settle()
        assertTrue(fake.sent.any { it.request.method == "DELETE" && it.request.url.encodedPath == "/lists/l-custom/items/movie/tt0111161" })

        lists.create(ListProvider.FETCH_WEBSITE, "Weekend", null, ListPrivacy.PRIVATE); settle()
        val created = fake.sent.single { it.request.url.encodedPath == "/lists" && it.request.method == "POST" }
        assertEquals("custom", json(created.body)["kind"]!!.jsonPrimitive.content)

        lists.update(lists.lists(ListProvider.FETCH_WEBSITE)[1], "Spooky", null, ListPrivacy.PRIVATE); settle()
        val rename = fake.sent.single { it.request.method == "PATCH" }
        assertEquals("/lists/l-custom", rename.request.url.encodedPath)
        assertEquals("Spooky", json(rename.body)["name"]!!.jsonPrimitive.content)

        var message: String? = null
        val withMessages = ListsState(this, TrackingState(this, TrackingStore(File(dir, "t2.json")), testCredentials, FakeHttp.always(200, "[]").client),
            localListsFile(dir), { emptyList() }, { _, _ -> }, onMessage = { message = it }, website = tracker)
        withMessages.delete(lists.lists(ListProvider.FETCH_WEBSITE)[0]); settle()
        assertEquals("Couldn't update your lists: The watchlist can't be deleted", message)
    }
}
