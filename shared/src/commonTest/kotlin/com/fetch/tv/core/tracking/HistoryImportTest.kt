package com.fetch.tv.core.tracking

import com.fetch.tv.data.history.ProgressFile
import com.fetch.tv.data.remote.http.HttpRequest
import com.fetch.tv.data.remote.http.HttpResponse
import com.fetch.tv.data.remote.http.HttpTransport
import com.fetch.tv.data.stremio.StremioAccountClient
import com.fetch.tv.data.tracking.HistoryMark
import com.fetch.tv.data.tracking.SimklClient
import com.fetch.tv.data.tracking.SimklConfig
import com.fetch.tv.data.tracking.TrackedItem
import com.fetch.tv.data.tracking.TrackingException
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.tv.data.tracking.TraktConfig
import com.fetch.tv.domain.model.WatchProgress
import com.fetch.tv.domain.model.WatchedItem
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Import from another source on the desktop, and the parts the TVs share (#1704). */
class HistoryImportTest {
    private fun movie(n: Int, at: Long = 1_700_000_000_000L) = WatchedItem("tt$n", "movie", "Film $n", watchedAt = at)

    private fun point(id: String, percent: Float) = WatchProgress(
        contentId = id, contentType = "movie", name = id, poster = null, backdrop = null, logo = null,
        videoId = id, season = null, episode = null, episodeTitle = null,
        position = 0L, duration = 0L, lastWatched = 1_700_000_000_000L, progressPercent = percent
    )

    private val empty = TrackingImportSnapshot(emptyList(), emptyList())

    private class Target(val holds: TrackingImportSnapshot) : HistoryImportTarget {
        val watched = mutableListOf<WatchedItem>()
        val points = mutableListOf<WatchProgress>()
        var finished = 0
        override suspend fun read() = holds
        override suspend fun writeWatched(items: List<WatchedItem>): Int = items.size.also { watched += items }
        override suspend fun writeProgress(points: List<WatchProgress>): Int = (points.size - 1).also { this.points += points }
        override suspend fun finish() { finished++ }
    }

    @Test
    fun `what the target has is left alone and what it refuses is counted`() = runTest {
        val target = Target(TrackingImportSnapshot(listOf(movie(1)), emptyList()))
        val source = TrackingImportSnapshot(listOf(movie(1), movie(2)), listOf(point("tt8", 40f), point("tt9", 20f)), unreadable = 3)
        assertEquals(HistoryImportResult(1, 1, 1, 0, failed = 1, unreadable = 3), importHistory(source, target))
        assertEquals(listOf("tt2"), target.watched.map { it.contentId })
        assertEquals(1, target.finished)
    }

    @Test
    fun `nothing new writes nothing`() = runTest {
        val target = Target(TrackingImportSnapshot(listOf(movie(1)), emptyList()))
        assertEquals(HistoryImportResult(0, 1, 0, 0, 0), importHistory(TrackingImportSnapshot(listOf(movie(1)), emptyList()), target))
        assertEquals(0, target.finished)
        assertTrue(target.watched.isEmpty())
    }

    @Test
    fun `marks go to a tracker in batches with an unknown date left out`() = runTest {
        val sent = mutableListOf<List<HistoryMark>>()
        val target = TrackerImportTarget({ empty }, { sent += it; if (sent.size == 1) 2 else 0 }, { _, _ -> true })
        assertEquals(118, target.writeWatched((1..120).map { movie(it, at = if (it == 1) 0L else 5L) }))
        assertEquals(listOf(50, 50, 20), sent.map { it.size })
        assertNull(sent[0][0].watchedAtMs)
        assertEquals(5L, sent[0][1].watchedAtMs)
    }

    @Test
    fun `a write sent too soon waits and any other failure is counted without stopping`() = runTest {
        var calls = 0
        val busy = TrackerImportTarget({ empty }, { if (++calls < 3) throw TrackingException("busy", 429) else 0 }, { _, _ -> true })
        assertEquals(1, busy.writeWatched(listOf(movie(1))))
        assertEquals(3, calls)
        assertEquals(6_000L, currentTime)

        calls = 0
        val broken = TrackerImportTarget({ empty }, { if (++calls == 1) throw TrackingException("down", 500) else 0 }, { _, _ -> false })
        assertEquals(10, broken.writeWatched((1..60).map { movie(it) }))
        assertEquals(2, calls)
        // Signed out: neither kind is taken.
        assertEquals(0, broken.writeProgress(listOf(point("tt1", 40f))))
        assertEquals(0, TrackerImportTarget({ null }, { null }, { _, _ -> false }).writeWatched(listOf(movie(1))))
    }

    private class Fake(val answer: (HttpRequest) -> HttpResponse) : HttpTransport {
        val sent = mutableListOf<HttpRequest>()
        override suspend fun execute(request: HttpRequest): HttpResponse {
            sent += request
            return answer(request)
        }
    }

    private val tokens = TrackingTokens("a", "r", 2_000_000_000L)
    private val marks = listOf(
        HistoryMark(TrackedItem("tt1", TrackedItem.TYPE_MOVIE), 0L),
        HistoryMark(TrackedItem("tt2", TrackedItem.TYPE_SERIES, 1, 1)),
        HistoryMark(TrackedItem("tt2", TrackedItem.TYPE_SERIES, 1, 2)),
        HistoryMark(TrackedItem("tt3", TrackedItem.TYPE_SERIES, 2, 5)),
        // A whole show isn't something to mark watched.
        HistoryMark(TrackedItem("tt4", TrackedItem.TYPE_SERIES))
    )
    private val notFound = """{"added":{"movies":1},"not_found":{"movies":[],
        "shows":[{"ids":{"imdb":"tt2"},"seasons":[{"number":1,"episodes":[{"number":2}]}]},{"ids":{"imdb":"tt3"}}]}}"""

    @Test
    fun `Trakt takes many marks in one request and says which it doesn't know`() = runTest {
        val fake = Fake { HttpResponse(201, notFound) }
        val unknown = TraktClient(fake, TraktConfig(clientId = "id"), appVersion = "test").addAllToHistory(tokens, marks)
        assertEquals(3, unknown)
        assertEquals(
            Json.parseToJsonElement(
                """{"movies":[{"ids":{"imdb":"tt1"},"watched_at":"1970-01-01T00:00:00Z"}],
                "shows":[{"ids":{"imdb":"tt2"},"seasons":[{"number":1,"episodes":[{"number":1},{"number":2}]}]},
                {"ids":{"imdb":"tt3"},"seasons":[{"number":2,"episodes":[{"number":5}]}]}]}"""
            ),
            Json.parseToJsonElement(fake.sent.single().body!!)
        )
        assertTrue(fake.sent.single().url.endsWith("sync/history"))
    }

    @Test
    fun `Simkl takes the same and a refusal is an error`() = runTest {
        val fake = Fake { HttpResponse(201, notFound) }
        assertEquals(3, SimklClient(fake, SimklConfig(clientId = "id"), appVersion = "test").addAllToHistory(tokens, marks))
        assertEquals(1, fake.sent.size)
        val busy = SimklClient(Fake { HttpResponse(429, "") }, SimklConfig(clientId = "id"), appVersion = "test")
        assertEquals(429, assertFailsWith<TrackingException> { busy.addAllToHistory(tokens, marks) }.status)
    }

    private fun stremio(answer: (HttpRequest) -> HttpResponse) = StremioImporter(StremioAccountClient(Fake(answer))) { 0L }
    private val waiting = HttpResponse(200, """{"error":{"code":1,"message":"invalid or expired"}}""")

    @Test
    fun `a Stremio code is waited for until approved or out of time`() = runTest {
        var polls = 0
        val approved = stremio { if (++polls < 3) waiting else HttpResponse(200, """{"result":{"authKey":"key"}}""") }
        assertEquals("key", approved.awaitApproval("ABCD"))

        val expired = assertFailsWith<StremioLinkException> { stremio { waiting }.awaitApproval("ABCD") }
        assertEquals(StremioLinkException.Reason.EXPIRED, expired.reason)
        val offline = assertFailsWith<StremioLinkException> { stremio { throw IllegalStateException("offline") }.awaitApproval("ABCD") }
        assertEquals(StremioLinkException.Reason.NETWORK, offline.reason)
    }

    @Test
    fun `signing out of Stremio says whether it was confirmed`() = runTest {
        assertTrue(stremio { HttpResponse(200, """{"result":{"success":true}}""") }.signOut("key"))
        assertFalse(stremio { throw IllegalStateException("offline") }.signOut("key"))
    }

    @Test
    fun `the website is written by IMDb id and only movies and episodes`() {
        assertEquals("tt1", importPlaybackTarget("tt1", "movie", "", null, null, null)?.name)
        assertEquals("tt2:1:3", importPlaybackTarget("tt2", "series", "Lost", null, 1, 3)?.videoId)
        assertNull(importPlaybackTarget("tt2", "series", "Lost", null, null, null))
        assertNull(importPlaybackTarget("tmdb:5", "movie", "Heat", null, null, null))
    }

    @Test
    fun `a resume point imported as a percentage is found again the next time`() {
        val (progress, _, resumed) = TrackingImportSnapshots.intoProgress(ProgressFile(), emptyList(), listOf(point("tt9", 40f)))
        assertEquals(1, resumed)
        assertEquals(listOf(40f), TrackingImportSnapshots.fromProgress(progress).inProgress.map { it.progressPercent })
        val again = planTrackingImport(TrackingImportSnapshot(emptyList(), listOf(point("tt9", 40f))), TrackingImportSnapshots.fromProgress(progress))
        assertEquals(1, again.progressSkipped)
        assertTrue(again.progress.isEmpty())
    }

    @Test
    fun `an import stops writing once another account is connected`() = runTest {
        var account = "me"
        var batches = 0
        val target = TrackerImportTarget(
            snapshot = { TrackingImportSnapshot(emptyList(), emptyList()) },
            addToHistory = { batches++; account = "someone else"; 0 },
            pause = { _, _ -> true },
            sameAccount = { account == "me" }
        )
        val marks = (1..60).map { WatchedItem("tt$it", "movie", "", watchedAt = 1L) }
        assertEquals(50, target.writeWatched(marks))
        assertEquals(0, target.writeProgress(listOf(point("tt99", 40f))))
        assertEquals(1, batches)
    }
}
