package com.fetch.desktop.tracking

import com.fetch.desktop.TrackingState
import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.tracking.OutboxKind
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TraktClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.cancel

class TrackerOutboxTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private var online = false
    private var playback = "[]"
    private val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    private val http = FakeHttp { request ->
        if (!online) 503 to "{}"
        else {
            sent += "${request.method} ${request.url.encodedPath}" to (request.body?.let { okio.Buffer().also(it::writeTo).readUtf8() } ?: "")
            200 to if (request.url.encodedPath == "/sync/playback") playback else "{}"
        }
    }

    private fun tracking(userName: String = "me", messages: MutableList<String> = mutableListOf()): TrackingState {
        val store = TrackingStore(tmp.root.resolve("tracking.json")).apply { save(TrackingAccounts(trakt = TrackingAccount(testTokens, userName))) }
        return TrackingState(
            scope, store, testCredentials,
            trakt = TraktClient(OkHttpTransport(http.client), testCredentials.trakt, appVersion = "test"),
            simkl = SimklClient(OkHttpTransport(http.client), testCredentials.simkl, appVersion = "test"),
            onMessage = { messages += it },
            outboxFile = trackerOutboxFile(tmp.root)
        )
    }

    private val movie = PlaybackTarget("tt1", "movie", "One", null, null, null, null, emptyList())

    private fun until(what: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!what()) delay(10) } }

    private fun posts(path: String) = synchronized(sent) { sent.filter { it.first == path } }

    @Test
    fun `a finish Trakt didn't take survives a restart and is sent once it can be`() = runBlocking {
        val first = tracking()
        first.scrobble(movie, ScrobbleAction.STOP, 100f).forEach { it.join() }
        until { first.outbox!!.entries.size == 1 }
        val kept = first.outbox!!.entries.single()
        assertEquals(OutboxKind.PLAY, kept.kind)

        val next = tracking()
        assertEquals(listOf(kept), next.outbox!!.entries)
        online = true
        next.outbox!!.drain()!!.join()
        assertTrue(next.outbox!!.entries.isEmpty())
        val body = posts("POST /sync/history").single().second
        assertTrue(body, "tt1" in body && "watched_at" in body)
        assertTrue(tracking().outbox!!.entries.isEmpty())
    }

    @Test
    fun `only finishes wait, not starts or stops part way`() = runBlocking {
        val tracking = tracking()
        tracking.scrobble(movie, ScrobbleAction.START, 1f).forEach { it.join() }
        tracking.scrobble(movie, ScrobbleAction.STOP, 40f).forEach { it.join() }
        assertTrue(tracking.outbox!!.entries.isEmpty())
    }

    @Test
    fun `a mark waits and unmarking it takes it back`() {
        val tracking = tracking()
        tracking.setWatched(movie, true)
        until { tracking.outbox!!.entries.size == 1 }
        tracking.setWatched(movie, false)
        assertTrue(tracking.outbox!!.entries.isEmpty())
    }

    @Test
    fun `a write kept for one account never reaches another`() = runBlocking {
        val first = tracking()
        first.scrobble(movie, ScrobbleAction.STOP, 100f).forEach { it.join() }
        online = true
        val other = tracking("someone-else")
        other.outbox!!.drain()!!.join()
        assertTrue(other.outbox!!.entries.isEmpty())
        assertTrue(posts("POST /sync/history").isEmpty())
    }

    @Test
    fun `a removal clears the title's resume points on Trakt, sparing one saved since`() = runBlocking {
        online = true
        val old = java.time.Instant.now().minusSeconds(3600)
        val later = java.time.Instant.now().plusSeconds(3600)
        fun point(id: Int, imdb: String, at: java.time.Instant) =
            """{"id":$id,"progress":20,"paused_at":"$at","type":"movie","movie":{"title":"T","year":2000,"ids":{"imdb":"$imdb"}}}"""
        playback = "[${point(1, "tt1", old)},${point(2, "tt2", old)},${point(3, "tt1", later)}]"
        val tracking = tracking()
        tracking.forgetPositions("tt1", "movie", undoMs = 0)
        until { tracking.outbox!!.entries.isEmpty() }
        assertEquals(listOf("DELETE /sync/playback/1"), synchronized(sent) { sent.map { it.first }.filter { it.startsWith("DELETE") } })
    }

    @Test
    fun `undo stops a removal, even when something else is sent meanwhile`() = runBlocking {
        online = true
        val tracking = tracking()
        val removals = tracking.forgetPositions("tt1", "movie", undoMs = 60_000)
        assertEquals(1, tracking.outbox!!.entries.size)
        tracking.outbox!!.drain()!!.join()
        assertEquals("still held for the undo", 1, tracking.outbox!!.entries.size)
        tracking.keepPositions(removals)
        assertTrue(tracking.outbox!!.entries.isEmpty())
        assertTrue(posts("GET /sync/playback").isEmpty())
    }

    @Test
    fun `a queue that can't be saved is said once, still sent, and said again after a save that worked`() = runBlocking {
        val messages = java.util.Collections.synchronizedList(mutableListOf<String>())
        val tracking = tracking(messages = messages)
        val outbox = tracking.outbox!!
        val file = tmp.root.resolve("outbox.json")
        fun breakSaves() {
            file.delete()
            file.mkdirs()
            file.resolve("in-the-way").writeText("x")
        }

        breakSaves()
        tracking.setWatched(movie, true)
        until { outbox.entries.size == 1 && messages.isNotEmpty() }
        outbox.drain()!!.join()
        assertTrue(messages.toString(), messages.single().startsWith("Couldn't save the updates waiting for your trackers"))

        file.deleteRecursively()
        online = true
        outbox.drain()!!.join()
        assertTrue(outbox.entries.isEmpty())
        assertEquals(1, posts("POST /sync/history").size)
        assertEquals(1, messages.size)

        online = false
        breakSaves()
        tracking.setWatched(movie, true)
        until { messages.size == 2 }
    }
}
