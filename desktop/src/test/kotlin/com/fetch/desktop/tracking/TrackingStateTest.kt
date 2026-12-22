package com.fetch.desktop.tracking

import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.tv.data.tracking.TraktClient
import com.fetch.desktop.TrackingService
import com.fetch.desktop.TrackingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class TrackingStateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun tracking(fake: FakeHttp, signedOut: MutableList<TrackingService> = mutableListOf(), messages: MutableList<String> = mutableListOf()): TrackingState {
        val store = TrackingStore(tmp.root.resolve("tracking.json")).apply {
            save(TrackingAccounts(trakt = TrackingAccount(testTokens, "me")))
        }
        return TrackingState(
            scope, store, testCredentials,
            trakt = TraktClient(OkHttpTransport(fake.client), testCredentials.trakt, appVersion = "test"),
            simkl = SimklClient(com.fetch.tv.data.remote.http.OkHttpTransport(fake.client), testCredentials.simkl, appVersion = "test"),
            onMessage = { messages += it },
            onSignedOut = { signedOut += it }
        )
    }

    private val newTokens = """{"access_token":"access-2","refresh_token":"refresh-2","expires_in":7776000,"created_at":2000000000}"""

    /** users/settings refuses the first token and takes the refreshed one. */
    private fun routes(refresh: () -> Pair<Int, String>) = FakeHttp { request ->
        when (request.url.encodedPath) {
            "/oauth/token" -> refresh()
            else -> if (request.header("Authorization") == "Bearer access-2") 200 to """{"user":{"username":"me"}}""" else 401 to "{}"
        }
    }

    @Test
    fun `a network error while refreshing keeps the account`() = runBlocking {
        val signedOut = mutableListOf<TrackingService>()
        val tracking = tracking(routes { throw IOException("offline") }, signedOut)
        val error = runCatching { tracking.withTrakt { userName(it) } }.exceptionOrNull()
        assertTrue(error is IOException)
        assertNotNull(tracking.account(TrackingService.TRAKT))
        assertTrue(signedOut.isEmpty())
    }

    @Test
    fun `a server error while refreshing keeps the account`() = runBlocking {
        val tracking = tracking(routes { 503 to "{}" })
        assertTrue(runCatching { tracking.withTrakt { userName(it) } }.isFailure)
        assertNotNull(tracking.account(TrackingService.TRAKT))
    }

    @Test
    fun `a rejected refresh token signs out`() = runBlocking {
        val signedOut = mutableListOf<TrackingService>()
        val tracking = tracking(routes { 400 to """{"error":"invalid_grant"}""" }, signedOut)
        assertNull(tracking.withTrakt { userName(it) })
        assertNull(tracking.account(TrackingService.TRAKT))
        assertEquals(listOf(TrackingService.TRAKT), signedOut)
    }

    @Test
    fun `callers refused at once share one refresh`() = runBlocking {
        val fake = routes { 200 to newTokens }
        val tracking = tracking(fake)
        val names = (1..3).map { async { tracking.withTrakt { userName(it) } } }.awaitAll()
        assertEquals(listOf("me", "me", "me"), names)
        assertEquals(1, fake.sent.count { it.request.url.encodedPath == "/oauth/token" })
        assertEquals("access-2", tracking.account(TrackingService.TRAKT)?.tokens?.accessToken)
    }

    @Test
    fun `a refresh with tokens someone else already replaced reuses theirs`() = runBlocking {
        val fake = routes { 200 to newTokens }
        val tracking = tracking(fake)
        val first = tracking.refreshTrakt(testTokens)
        assertEquals(first, tracking.refreshTrakt(testTokens))
        assertEquals(1, fake.sent.size)
    }

    @Test
    fun `a rejected refresh for a disconnected account keeps the one connected since`() = runBlocking {
        val signedOut = mutableListOf<TrackingService>()
        val other = TrackingAccount(TrackingTokens("access-b", "refresh-b", 2_000_000_000L), "someone else")
        lateinit var tracking: TrackingState
        // While the first account's refresh is out, it is disconnected and another one connected.
        tracking = tracking(routes {
            tracking.signOut(TrackingService.TRAKT)
            tracking.setAccount(TrackingService.TRAKT, other)
            400 to """{"error":"invalid_grant"}"""
        }, signedOut)
        assertNull(tracking.withTrakt { userName(it) })
        assertEquals(other, tracking.account(TrackingService.TRAKT))
        assertEquals(listOf(TrackingService.TRAKT), signedOut)
    }

    /** Leaves tracking.json where it is, but makes every later save of it fail. */
    private fun breakSaves() {
        val file = tmp.root.resolve("tracking.json")
        file.delete()
        file.mkdirs()
        file.resolve("in-the-way").writeText("x")
    }

    @Test
    fun `a refreshed sign-in that can't be saved is said`() = runBlocking {
        val messages = mutableListOf<String>()
        val tracking = tracking(routes { 200 to newTokens }, messages = messages)
        breakSaves()

        assertEquals("me", tracking.withTrakt { userName(it) })

        assertTrue(messages.toString(), messages.single().startsWith("Couldn't save your Trakt sign-in"))
    }

    @Test
    fun `disconnecting says when it couldn't be saved`() {
        val messages = mutableListOf<String>()
        val tracking = tracking(FakeHttp { 200 to "{}" }, messages = messages)
        breakSaves()

        tracking.signOut(TrackingService.TRAKT)

        assertTrue(messages.toString(), messages.single().startsWith("Disconnected Trakt, but couldn't save that"))
    }
}
