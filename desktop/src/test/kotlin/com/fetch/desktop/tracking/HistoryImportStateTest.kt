package com.fetch.desktop.tracking

import com.fetch.desktop.TrackingState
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

/** Settings › Tracking › Import from another source (#1704). */
class HistoryImportStateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var progress = ProgressFile()
    private var synced = 0
    private var available = setOf(WatchProgressSourceOption.TRAKT)
    private var effective = WatchProgressSourceOption.FETCH_WEBSITE

    private val trakt = FakeHttp { request ->
        val path = request.url.encodedPath
        when {
            path.contains("sync/watched/movies") -> 200 to """[{"last_watched_at":"2026-10-01T00:00:00Z","movie":{"title":"Heat","ids":{"imdb":"tt0113277"}}}]"""
            path.contains("sync/playback") && request.url.queryParameter("page").let { it == null || it == "1" } ->
                200 to """[{"progress":40.0,"paused_at":"2026-10-02T00:00:00Z","id":1,"type":"movie","movie":{"title":"Up","ids":{"imdb":"tt1049413"}}}]"""
            request.method == "POST" -> 201 to """{"not_found":{"movies":[],"shows":[]}}"""
            else -> 200 to "[]"
        }
    }

    private var websiteUp = true
    private val website = FakeHttp { request ->
        when {
            request.method != "GET" && !websiteUp -> 500 to "{}"
            request.url.encodedPath == "/devices/me/profiles" -> 200 to """{"profiles":[{"slot":1,"id":"p-main","name":"Me"}]}"""
            request.url.encodedPath == "/playback" && request.method == "GET" -> 200 to """{"playback":[]}"""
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
        val tracking = TrackingState(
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
        val writes = website.sent.filter { it.request.method == "POST" }
        assertTrue(writes.any { it.body.contains("tt0113277") && it.body.contains("2026-10-01") })
        assertTrue(writes.any { it.request.url.encodedPath.contains("scrobble") && it.body.contains("tt1049413") })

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
}
