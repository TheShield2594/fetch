package com.fetch.desktop.tracking

import com.fetch.tv.data.history.PlaybackTarget
import com.fetch.tv.data.remote.http.OkHttpTransport
import com.fetch.tv.data.tracking.OutboxEntry
import com.fetch.tv.data.tracking.OutboxKind
import com.fetch.tv.data.tracking.ScrobbleAction
import com.fetch.tv.data.tracking.TrackingTokens
import com.fetch.desktop.TrackingState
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class AnimeTrackingStateTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private var offline = false
    private var progress = 3
    private var simklDown: Pair<Int, String>? = null
    private var nameless = false
    /** Runs as a list is being read. */
    private var whileReading: () -> Unit = {}
    private var refresh = 200 to """{"access_token":"mal-2","refresh_token":"mal-r2","expires_in":2678400}"""
    private val messages = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var marked: Set<String> = emptySet()

    private val http = FakeHttp { request ->
        if (offline) throw IOException("offline")
        val body = request.body?.let { okio.Buffer().also(it::writeTo).readUtf8() }.orEmpty()
        val token = request.header("Authorization")?.removePrefix("Bearer ")
        when {
            request.url.host == "graphql.anilist.co" -> when {
                token == "bad" -> 400 to """{"errors":[{"message":"Invalid token","status":400}]}"""
                "Viewer" in body -> 200 to """{"data":{"Viewer":{"id":9,"name":"ann"}}}"""
                "MediaListCollection" in body -> 200.also { whileReading() } to """{"data":{"MediaListCollection":{"lists":[{"entries":[
                    {"status":"CURRENT","progress":2,"media":{"id":21,"idMal":20,"format":"TV"}}]}]}}}"""
                "SaveMediaListEntry" in body -> 200 to """{"data":{"SaveMediaListEntry":{"id":1}}}"""
                else -> 200.also { whileReading() } to """{"data":{"Media":{"id":21,"episodes":12,"mediaListEntry":{"status":"CURRENT","progress":$progress}}}}"""
            }
            request.url.encodedPath == "/v1/oauth2/token" -> if ("refresh_token=" in body) refresh else if ("code=good" in body) {
                200 to """{"access_token":"mal-1","refresh_token":"mal-r1","expires_in":2678400}"""
            } else 400 to """{"message":"invalid code"}"""
            request.url.host == "api.simkl.com" -> when {
                simklDown != null -> simklDown!!
                request.url.encodedPath == "/search/id" -> 200 to if (request.url.queryParameter("imdb") == "tt9") "[]" else """[{"type":"anime","ids":{"simkl":1}}]"""
                request.url.encodedPath == "/anime/1" -> 200 to """{"ids":{"mal":"20","anilist":"21"},"season":1}"""
                request.url.encodedPath == "/anime/episodes/1" -> 200 to """[{"episode":4,"tvdb":{"season":1,"episode":4}}]"""
                else -> 404 to "{}"
            }
            nameless && request.url.encodedPath == "/v2/users/@me" -> 503 to "{}"
            request.url.encodedPath == "/v2/users/@me" -> 200 to """{"id":1,"name":"mal-ann"}"""
            token == "expired" -> 401 to "{}"
            request.url.encodedPath.startsWith("/v2/anime/") -> 200.also { whileReading() } to """{"num_episodes":12,"my_list_status":{"status":"watching","num_episodes_watched":$progress}}"""
            else -> 404 to "{}"
        }
    }

    private val credentials = testCredentials.copy(aniListClientId = "ani-id", malClientId = "mal-id")

    private fun state(accounts: AnimeAccounts = AnimeAccounts()): AnimeTrackingState {
        val store = AnimeTrackingStore(tmp.root.resolve("anime-tracking.json")).apply { save(accounts) }
        return AnimeTrackingState(scope, store, OkHttpTransport(http.client), credentials, onMessage = { messages += it }, addWatched = { ids ->
            val new = ids - marked
            marked = marked + ids
            new.size
        })
    }

    private val aniList = TrackingAccount(TrackingTokens("ani-1", null, 4_000_000_000L), "ann")
    private fun mal(access: String = "mal-1", expires: Long = 4_000_000_000L) = TrackingAccount(TrackingTokens(access, "mal-r1", expires), "mal-ann")

    private val episode = Video(id = "mal:20:4", title = "Four", released = null, thumbnail = null, season = 1, episode = 4, overview = null)
    private val target = PlaybackTarget("mal:20", "series", "Show", null, null, null, episode, listOf(episode))

    private fun until(what: () -> Boolean) = runBlocking { withTimeout(5_000) { while (!what()) delay(10) } }
    private fun sent(text: String) = synchronized(http.sent) { http.sent.filter { text in it.body } }

    @Test
    fun `AniList takes a token pasted with line breaks and keeps it`() {
        val state = state()
        state.startSignIn(AnimeService.ANILIST)
        assertTrue(state.signIn!!.url, "client_id=ani-id" in state.signIn!!.url)
        state.finishSignIn(" good\ntoken ")
        until { state.signIn == null }
        assertEquals("goodtoken", state.account(AnimeService.ANILIST)?.tokens?.accessToken)
        assertEquals("ann", AnimeTrackingStore(tmp.root.resolve("anime-tracking.json")).load().aniList?.userName)
    }

    @Test
    fun `a token AniList refuses says so and keeps the dialog`() {
        val state = state()
        state.startSignIn(AnimeService.ANILIST)
        state.finishSignIn("bad")
        until { state.signIn?.error != null }
        assertTrue(state.signIn!!.error!!, "didn't accept that token" in state.signIn!!.error!!)
        assertNull(state.account(AnimeService.ANILIST))
    }

    @Test
    fun `MyAnimeList takes a code or the whole address, but not one from another sign-in`() {
        val state = state()
        state.startSignIn(AnimeService.MAL)
        val oauth = Regex("state=([^&]+)").find(state.signIn!!.url)!!.groupValues[1]
        state.finishSignIn("https://example.test/cb?code=good&state=other")
        until { state.signIn?.error != null }
        assertNull(state.account(AnimeService.MAL))
        state.finishSignIn("https://example.test/cb?code=good&state=$oauth")
        until { state.signIn == null }
        assertEquals("mal-ann", state.account(AnimeService.MAL)?.userName)
        assertEquals(1, sent("code=good").size)
    }

    @Test
    fun `a finished episode moves both lists forward, never back`() = runBlocking {
        val state = state(AnimeAccounts(aniList, mal()))
        assertNotNull(state.finished(AnimeService.MAL, target, 0))
        assertTrue(sent("num_watched_episodes=4").size == 1)
        progress = 8
        assertNotNull(state.finished(AnimeService.MAL, target, 0))
        assertTrue(sent("num_watched_episodes=4").size == 1)
    }

    @Test
    fun `nothing is written once the sign-in it was heard under has changed`() = runBlocking {
        val state = state(AnimeAccounts(mal = mal()))
        assertNull(state.finished(AnimeService.MAL, target, connection = 5))
        assertTrue(sent("num_watched_episodes").isEmpty())
    }

    @Test
    fun `an expiring MyAnimeList sign-in is renewed, and one it won't renew is signed out`() = runBlocking {
        val state = state(AnimeAccounts(mal = mal("expired", expires = 1L)))
        assertNotNull(state.finished(AnimeService.MAL, target, 0))
        assertEquals("mal-2", state.account(AnimeService.MAL)?.tokens?.accessToken)
        refresh = 400 to "{}"
        val lapsed = state(AnimeAccounts(mal = mal("expired", expires = 1L)))
        assertNull(lapsed.finished(AnimeService.MAL, target, 0))
        assertNull(lapsed.account(AnimeService.MAL))
        assertTrue(messages.any { "signed you out" in it })
    }

    @Test
    fun `an import only adds watched marks`() {
        val state = state(AnimeAccounts(aniList = aniList))
        marked = setOf("mal:20:1")
        state.import(AnimeService.ANILIST)
        until { messages.isNotEmpty() && state.importing == null }
        assertEquals(setOf("mal:20:1", "mal:20:2"), marked)
        assertTrue(messages.single(), "1" in messages.single())
    }

    // --- With TrackingState: what is heard, and the outbox ---

    private fun tracking(anime: AnimeTrackingState) = TrackingState(
        scope, TrackingStore(tmp.root.resolve("tracking.json")), credentials, http.client,
        outboxFile = trackerOutboxFile(tmp.root), anime = anime
    )

    @Test
    fun `only a finish is heard, and one that didn't get through waits and is sent later`() = runBlocking {
        val anime = state(AnimeAccounts(mal = mal()))
        val tracking = tracking(anime)
        tracking.scrobble(target, ScrobbleAction.START, 1f).forEach { it.join() }
        tracking.scrobble(target, ScrobbleAction.STOP, 79f).forEach { it.join() }
        assertTrue(http.sent.isEmpty())
        offline = true
        tracking.scrobble(target, ScrobbleAction.STOP, 80f).forEach { it.join() }
        val kept = tracking.outbox!!.entries.single()
        assertEquals("mal" to OutboxKind.PLAY, kept.provider to kept.kind)
        offline = false
        tracking.outbox.drain()!!.join()
        assertTrue(tracking.outbox.entries.isEmpty())
        assertEquals(1, sent("num_watched_episodes=4").size)
    }

    @Test
    fun `a waiting finish never reaches another account, and waits while signed out`() = runBlocking {
        val anime = state(AnimeAccounts(mal = mal()))
        val tracking = tracking(anime)
        fun entry(account: String) = OutboxEntry(
            id = account, provider = "mal", kind = OutboxKind.PLAY, contentId = "mal:20", contentType = "series",
            videoId = "mal:20:4", season = 1, episode = 4, title = "Show", atMs = System.currentTimeMillis(), account = account,
            keptAtMs = System.currentTimeMillis()
        )
        tracking.outbox!!.keep(entry("someone-else"))
        tracking.outbox.drain()!!.join()
        assertTrue(tracking.outbox.entries.isEmpty())
        assertTrue(sent("num_watched_episodes").isEmpty())
        anime.signOut(AnimeService.MAL)
        tracking.outbox.keep(entry("mal-ann"))
        tracking.outbox.drain()!!.join()
        assertEquals(1, tracking.outbox.entries.size)
    }

    @Test
    fun `a waiting finish waits on when its account is disconnected as it is being sent`() = runBlocking {
        AnimeService.entries.forEach { service ->
            val anime = state(AnimeAccounts(aniList, mal()))
            val tracking = tracking(anime)
            tracking.outbox!!.drop { true }
            offline = true
            tracking.scrobble(target, ScrobbleAction.STOP, 100f).forEach { it.join() }
            offline = false
            tracking.outbox.drop { it.provider != service.key }
            whileReading = { anime.signOut(service) }
            tracking.outbox.drain()!!.join()
            whileReading = {}
            assertEquals(listOf(service.key), tracking.outbox.entries.map { it.provider })
        }
        assertTrue(sent("num_watched_episodes").isEmpty() && sent("SaveMediaListEntry").isEmpty())
    }

    @Test
    fun `an import adds nothing once its account is disconnected`() {
        val state = state(AnimeAccounts(aniList = aniList))
        whileReading = { state.signOut(AnimeService.ANILIST) }
        state.import(AnimeService.ANILIST)
        until { messages.isNotEmpty() && state.importing == null }
        assertTrue(marked.isEmpty())
    }

    private fun imdbTarget(id: String) = episode.copy(id = "$id:1:4").let { PlaybackTarget(id, "series", "Show", null, null, null, it, listOf(it)) }

    @Test
    fun `a finish waits when Simkl couldn't be asked, but not when it isn't anime`() = runBlocking {
        val tracking = tracking(state(AnimeAccounts(aniList, mal())))
        // A server error, a timeout, a hotel's sign-in page, half an answer.
        listOf(503 to "{}", 408 to "", 200 to "<html>Welcome</html>", 200 to "[{\"type\":").forEach { answer ->
            simklDown = answer
            tracking.outbox!!.drop { true }
            tracking.scrobble(imdbTarget("tt1"), ScrobbleAction.STOP, 100f).forEach { it.join() }
            assertEquals("$answer", setOf("anilist", "mal"), tracking.outbox.entries.map { it.provider }.toSet())
        }
        tracking.outbox!!.drain()!!.join()
        assertEquals(2, tracking.outbox.entries.size)
        simklDown = null
        tracking.outbox.drain()!!.join()
        assertTrue(tracking.outbox.entries.isEmpty())
        assertEquals(1, sent("num_watched_episodes=4").size)
        tracking.scrobble(imdbTarget("tt9"), ScrobbleAction.STOP, 100f).forEach { it.join() }
        assertTrue(tracking.outbox.entries.isEmpty())
    }

    private fun signIn(state: AnimeTrackingState) {
        state.startSignIn(AnimeService.MAL)
        state.finishSignIn("good")
        until { state.signIn == null }
    }

    @Test
    fun `a finish of an account whose name couldn't be read never reaches the next one`() = runBlocking {
        val anime = state()
        val tracking = tracking(anime)
        nameless = true
        signIn(anime)
        assertNull(anime.account(AnimeService.MAL)!!.userName)
        offline = true
        tracking.scrobble(target, ScrobbleAction.STOP, 100f).forEach { it.join() }
        val kept = tracking.outbox!!.entries.single()
        offline = false
        // Another sign-in without a name: whose finish this is can't be told, so it waits.
        anime.signOut(AnimeService.MAL)
        signIn(anime)
        tracking.outbox.drain()!!.join()
        assertEquals(listOf(kept.id), tracking.outbox.entries.map { it.id })
        // One with a name is another account.
        nameless = false
        anime.signOut(AnimeService.MAL)
        signIn(anime)
        tracking.outbox.drain()!!.join()
        assertTrue(tracking.outbox.entries.isEmpty())
        assertTrue(sent("num_watched_episodes").isEmpty())
    }

    @Test
    fun `a finish of an account without a name is sent once it can be`() = runBlocking {
        val anime = state()
        val tracking = tracking(anime)
        nameless = true
        signIn(anime)
        offline = true
        tracking.scrobble(target, ScrobbleAction.STOP, 100f).forEach { it.join() }
        offline = false
        tracking.outbox!!.drain()!!.join()
        assertTrue(tracking.outbox.entries.isEmpty())
        assertEquals(1, sent("num_watched_episodes=4").size)
    }

    @Test
    fun `a build without a client id offers no sign-in`() {
        val state = AnimeTrackingState(scope, AnimeTrackingStore(tmp.root.resolve("a.json")), OkHttpTransport(http.client), testCredentials)
        assertFalse(state.available(AnimeService.ANILIST) || state.available(AnimeService.MAL))
        state.startSignIn(AnimeService.MAL)
        assertNull(state.signIn)
    }
}
