package com.fetch.desktop.tracking

import com.fetch.desktop.TrackingState
import com.fetch.desktop.TrackingService
import com.fetch.tv.data.mdblist.MdbListAccountClient
import com.fetch.desktop.mdblist.MdbListAccountState
import com.fetch.desktop.mdblist.MdbListFakeHttp
import com.fetch.desktop.mdblist.MdbListSyncClient
import com.fetch.desktop.mdblist.MdbListTracker
import com.fetch.desktop.mdblist.mdbListAccountFile
import com.fetch.desktop.website.FetchWebsiteState
import com.fetch.desktop.website.FetchWebsiteTracker
import com.fetch.desktop.website.WebsiteFile
import com.fetch.desktop.website.WebsiteStore
import com.fetch.tv.core.tracking.HistoryImportResult
import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.stremio.StremioAccountClient
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.website.api.WebsiteSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.roundToInt

/** Settings › Tracking › Import from another source (#1704). */
class HistoryImportStateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var progress = ProgressFile()
    private var synced = 0
    private var available = setOf(WatchProgressSourceOption.TRAKT)
    private var effective = WatchProgressSourceOption.FETCH_WEBSITE

    private lateinit var tracking: TrackingState
    private var onTraktWrite: () -> Pair<Int, String>? = { null }

    private val trakt = FakeHttp { request ->
        val path = request.url.encodedPath
        val written = if (request.method == "POST") onTraktWrite() else null
        when {
            written != null -> written
            path.contains("sync/watched/movies") -> 200 to """[{"last_watched_at":"2026-10-01T00:00:00Z","movie":{"title":"Heat","ids":{"imdb":"tt0113277"}}}]"""
            path.contains("sync/playback") && request.url.queryParameter("page").let { it == null || it == "1" } ->
                200 to """[{"progress":40.0,"paused_at":"2026-10-02T00:00:00Z","id":1,"type":"movie","movie":{"title":"Up","ids":{"imdb":"tt1049413"}}}]"""
            request.method == "POST" -> 201 to """{"not_found":{"movies":[],"shows":[]}}"""
            else -> 200 to "[]"
        }
    }

    private var websiteUp = true
    private var websiteReads = true
    private var refuseMarks = false
    private var keepsFinish = false
    private var websitePlayback = "[]"
    private val website = FakeHttp { request ->
        when {
            request.method != "GET" && !websiteUp -> 500 to "{}"
            request.method == "GET" && !websiteReads -> 500 to "{}"
            refuseMarks && request.method == "POST" && request.url.encodedPath.startsWith("/watch") -> 422 to "{}"
            // As the website answers when the title isn't playing.
            request.url.encodedPath == "/scrobble/pause" -> 404 to """{"error":"No active scrobble session found"}"""
            request.url.encodedPath == "/devices/me/profiles" -> 200 to """{"profiles":[{"slot":1,"id":"p-main","name":"Me"}]}"""
            request.url.encodedPath == "/playback" && request.method == "GET" -> 200 to """{"playback":$websitePlayback}"""
            keepsFinish && request.url.encodedPath == "/playback" -> 200 to """{"playback":null}"""
            request.url.encodedPath == "/watch/state" -> 200 to """{"movies":[],"episodes":[],"dropped":[]}"""
            request.url.encodedPath == "/lists" -> 200 to """{"lists":[]}"""
            else -> 200 to "{}"
        }
    }

    private var approve = true
    private val stremio = FakeHttp { request ->
        val path = request.url.encodedPath
        when {
            path.endsWith("/create") -> 200 to """{"result":{"code":"ABCD","link":"https://link.stremio.com/?code=ABCD"}}"""
            path.endsWith("/read") && approve -> 200 to """{"result":{"authKey":"key"}}"""
            path.endsWith("/read") -> 200 to """{"error":{"code":1,"message":"pending"}}"""
            path.contains("logout") -> 200 to """{"result":{"success":true}}"""
            else -> 200 to """{"result":[{"_id":"tt1","type":"movie","name":"A","state":{"timesWatched":1,"lastWatched":"2026-10-01T00:00:00Z"}}]}"""
        }
    }

    private fun state(scope: CoroutineScope): HistoryImportState {
        tracking = TrackingState(
            scope,
            TrackingStore(tmp.root.resolve("tracking.json")).apply { save(TrackingAccounts(trakt = TrackingAccount(testTokens, "me"))) },
            testCredentials,
            trakt = TraktClient(OkHttpTransport(trakt.client), testCredentials.trakt, appVersion = "test")
        )
        val mdbHttp = MdbListFakeHttp.routes().http()
        val mdbList = MdbListTracker(
            MdbListAccountState(scope, mdbListAccountFile(tmp.root), MdbListAccountClient(mdbHttp, clientId = "")),
            MdbListSyncClient(mdbHttp)
        )
        val store = WebsiteStore(tmp.root.resolve("website.json")).apply { save(WebsiteFile(WebsiteSession("http://web.test", "tok", "PC"))) }
        return HistoryImportState(
            scope, tracking, mdbList,
            FetchWebsiteTracker(FetchWebsiteState(store, website.client), 1, scope, conflictRetryMs = 1L),
            StremioAccountClient(OkHttpTransport(stremio.client)),
            available = { available },
            effectiveSource = { effective },
            progress = { progress },
            saveProgress = { progress = it },
            episodes = { null },
            onImported = { synced++ }
        )
    }

    private suspend fun CoroutineScope.settle() = withTimeout(20_000) {
        while (true) {
            val running = coroutineContext.job.parent!!.children.filter { it.isActive && it != coroutineContext.job }.toList()
            if (running.isEmpty()) return@withTimeout
            running.forEach { it.join() }
        }
    }

    @Test
    fun `the source in use is the target while connected, else this computer, and never a source`() = runBlocking {
        val import = state(this)
        assertEquals(ImportPlace.DEVICE, import.target)
        assertEquals(listOf(ImportPlace.TRAKT, ImportPlace.STREMIO), import.sources)
        available = setOf(WatchProgressSourceOption.FETCH_WEBSITE, WatchProgressSourceOption.TRAKT)
        assertEquals(ImportPlace.WEBSITE, import.target)
        assertEquals(listOf(ImportPlace.TRAKT, ImportPlace.DEVICE, ImportPlace.STREMIO), import.sources)
    }

    @Test
    fun `Trakt into this computer adds what it lacks, and again adds nothing`() = runBlocking {
        val import = state(this)
        import.start(ImportPlace.TRAKT)
        assertEquals(ImportStatus.Running(ImportPlace.TRAKT, ImportPlace.DEVICE), import.status)
        settle()
        assertEquals(ImportStatus.Done(ImportPlace.TRAKT, ImportPlace.DEVICE, HistoryImportResult(1, 0, 1, 0, 0)), import.status)
        assertTrue("tt0113277" in progress.watched)
        assertEquals(listOf("tt1049413"), progress.entries.map { it.videoId })
        assertEquals(1, synced)

        import.start(ImportPlace.TRAKT)
        settle()
        assertEquals(HistoryImportResult(0, 1, 0, 1, 0), (import.status as ImportStatus.Done).result)
        import.acknowledge()
        assertEquals(ImportStatus.Idle, import.status)
    }

    @Test
    fun `Trakt into the website counts what the website doesn't take`() = runBlocking {
        available = setOf(WatchProgressSourceOption.FETCH_WEBSITE, WatchProgressSourceOption.TRAKT)
        val import = state(this)
        import.start(ImportPlace.TRAKT)
        settle()
        assertEquals(HistoryImportResult(1, 0, 1, 0, 0), (import.status as ImportStatus.Done).result)
        val writes = website.sent.filter { it.request.method != "GET" }
        assertTrue(writes.any { it.body.contains("tt0113277") && it.body.contains("2026-10-01") })
        assertTrue(writes.any { it.request.method == "PUT" && it.request.url.encodedPath == "/playback" && it.body.contains("tt1049413") && it.body.contains("40.0") })

        websiteUp = false
        import.start(ImportPlace.TRAKT)
        settle()
        // The mark waits in the website's queue and goes up later; a refused resume point is lost.
        val refused = (import.status as ImportStatus.Done).result
        assertEquals(1, refused.watchedImported)
        assertEquals(1, refused.failed)
        assertEquals(ProgressFile(), progress)
    }

    @Test
    fun `this computer into Trakt goes as one history request`() = runBlocking {
        progress = ProgressFile(watched = listOf("tt1", "tt2:1:1", "tt2:1:2"))
        available = setOf(WatchProgressSourceOption.TRAKT)
        effective = WatchProgressSourceOption.TRAKT
        val import = state(this)
        import.start(ImportPlace.DEVICE)
        settle()
        assertEquals(3, (import.status as ImportStatus.Done).result.watchedImported)
        assertEquals(1, trakt.sent.count { it.request.method == "POST" })
    }

    @Test
    fun `an approved Stremio code imports the library and signs out`() = runBlocking {
        val import = state(this)
        import.start(ImportPlace.STREMIO)
        settle()
        assertNull(import.stremioLink)
        val done = import.status as ImportStatus.Done
        assertEquals(1, done.result.watchedImported)
        assertFalse(done.signOutUnconfirmed)
        assertEquals(1, stremio.sent.count { it.request.url.encodedPath.contains("logout") })
        assertTrue("tt1" in progress.watched)
    }

    @Test
    fun `cancelling the code stops waiting and imports nothing`() = runBlocking {
        approve = false
        val import = state(this)
        import.start(ImportPlace.STREMIO)
        withTimeout(5_000) { while ((import.stremioLink as? StremioLink.Waiting)?.code == null) delay(5) }
        import.cancelStremio()
        settle()
        assertNull(import.stremioLink)
        assertEquals(ImportStatus.Idle, import.status)
        assertEquals(ProgressFile(), progress)
        assertEquals(0, synced)
    }

    @Test
    fun `the website's resume points come over at their percentage`() = runBlocking {
        available = setOf(WatchProgressSourceOption.FETCH_WEBSITE)
        effective = WatchProgressSourceOption.TRAKT
        websitePlayback = """[{"id":"a","type":"movie","imdbId":"tt0113277","progress":42.0,"pausedAt":"2026-10-02T00:00:00Z"},""" +
            """{"id":"b","type":"movie","imdbId":"tt1049413","progress":30.0,"durationSeconds":6000,"pausedAt":"2026-10-02T00:00:00Z"}]"""
        val import = state(this)
        import.start(ImportPlace.WEBSITE)
        settle()
        assertEquals(HistoryImportResult(0, 0, 2, 0, 0), (import.status as ImportStatus.Done).result)
        assertEquals(mapOf("tt0113277" to 42, "tt1049413" to 30), progress.entries.associate { it.contentId to it.remotePercent?.roundToInt() })
    }

    @Test
    fun `a mark the website refuses for good counts as failed, and one that can't be read stops the import`() = runBlocking {
        available = setOf(WatchProgressSourceOption.FETCH_WEBSITE, WatchProgressSourceOption.TRAKT)
        refuseMarks = true
        val import = state(this)
        import.start(ImportPlace.TRAKT)
        settle()
        assertEquals(HistoryImportResult(0, 0, 1, 0, 1), (import.status as ImportStatus.Done).result)

        websiteReads = false
        import.start(ImportPlace.TRAKT)
        settle()
        assertTrue(import.status is ImportStatus.Failed)
    }

    @Test
    fun `a resume point the website leaves for a finish just recorded isn't counted as imported`() = runBlocking {
        available = setOf(WatchProgressSourceOption.FETCH_WEBSITE, WatchProgressSourceOption.TRAKT)
        keepsFinish = true
        val import = state(this)
        import.start(ImportPlace.TRAKT)
        settle()
        assertEquals(HistoryImportResult(1, 0, 0, 0, 1), (import.status as ImportStatus.Done).result)
    }

    @Test
    fun `an import never goes on into another account, not even signing a refused request in again`() = runBlocking {
        // More than one request's worth, into accounts whose names couldn't be read.
        progress = ProgressFile(watched = (1..60).map { "tt$it" })
        available = setOf(WatchProgressSourceOption.TRAKT)
        effective = WatchProgressSourceOption.TRAKT
        val import = state(this)
        tracking.setAccount(TrackingService.TRAKT, TrackingAccount(testTokens, null))
        onTraktWrite = {
            tracking.setAccount(TrackingService.TRAKT, TrackingAccount(testTokens.copy(accessToken = "other"), null))
            401 to "{}"
        }
        import.start(ImportPlace.DEVICE)
        settle()
        assertEquals(60, (import.status as ImportStatus.Done).result.failed)
        assertEquals(1, trakt.sent.count { it.request.method == "POST" })
        assertEquals("other", tracking.account(TrackingService.TRAKT)?.tokens?.accessToken)
    }
}
