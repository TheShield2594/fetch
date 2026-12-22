package com.fetch.tv.data.mediaserver.client

import com.fetch.tv.data.website.device.DeviceFiles
import com.fetch.tv.data.website.device.DeviceSecrets
import com.fetch.tv.domain.model.Stream
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeviceMediaServersTest {

    private class Secrets : DeviceSecrets {
        val values = HashMap<String, String>()
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class Files : DeviceFiles {
        val values = HashMap<String, String>()
        override fun read(path: String) = values[path]
        override fun write(path: String, text: String?) {
            if (text == null) values.remove(path) else values[path] = text
        }
    }

    private val publicInfo = """{"ServerName":"Den","Version":"10.9.11","ProductName":"Jellyfin Server","Id":"srv-1"}"""
    private val auth = """{"User":{"Id":"u1","Name":"bob"},"AccessToken":"tok-1","ServerId":"srv-1"}"""
    private val views = """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"},{"Id":"lib-t","Name":"Shows","CollectionType":"tvshows"}]}"""
    private val movieItem = """{"Id":"m1","Name":"The Matrix","Type":"Movie","RunTimeTicks":81600000000,"ProviderIds":{"Imdb":"tt0133093"},
        "MediaSources":[{"Id":"src-hd","Path":"/media/The.Matrix.1080p.mkv","Size":10000000000,
          "MediaStreams":[{"Type":"Video","Codec":"h264","Width":1920,"Height":1080},{"Type":"Audio","Codec":"ac3","Channels":6}]}]}"""

    private fun jellyfin(views: String = this.views): (Request) -> Pair<Int, String>? = { req ->
        when (req.url.encodedPath) {
            "/System/Info/Public" -> 200 to publicInfo
            "/Users/AuthenticateByName" -> 200 to auth
            "/UserViews" -> 200 to views
            "/Items" -> 200 to """{"Items":[{"Id":"m1","Name":"The Matrix","ProviderIds":{"Imdb":"tt0133093"}}]}"""
            "/Items/m1" -> 200 to movieItem
            else -> 204 to ""
        }
    }

    private class Setup(respond: (Request) -> Pair<Int, String>?) {
        val fake = FakeServerHttp(respond)
        val secrets = Secrets()
        /** The website profile in each slot. */
        val profiles = HashMap<Int, String?>().apply { put(0, "p-ann") }
        val store = ServerAccountStore(secrets) { profiles[it] }
        val servers = DeviceMediaServers(fake.transport, testClient("dev-1"), store, now = { 0L })
    }

    @Test
    fun `a sign-in is kept for its profile's slot and signing in again replaces it`() = runBlocking {
        val setup = Setup(jellyfin())
        val first = setup.servers.signIn(0, ServerKind.JELLYFIN, " den:8096 ", "bob", "pw")
        assertEquals("http://den:8096", first.address)
        assertEquals(listOf(first.id), setup.servers.accounts(0).map { it.id })
        assertTrue(setup.secrets.values.keys.single() == "mediaservers.0")
        assertTrue(setup.servers.accounts(1).isEmpty())

        val again = setup.servers.signIn(0, ServerKind.JELLYFIN, "den:8096", "bob", "pw")
        assertEquals(first.id, again.id)
        assertEquals(1, setup.servers.accounts(0).size)

        // The website gave the slot to another profile: its servers aren't theirs.
        setup.profiles[0] = "p-bob"
        assertTrue(setup.servers.accounts(0).isEmpty())
        // Unpaired, the device's own sign-ins stand.
        setup.profiles[0] = null
        assertEquals(1, setup.servers.accounts(0).size)
    }

    @Test
    fun `an edit made while unpaired keeps the servers their profile's`() = runBlocking {
        val setup = Setup(jellyfin())
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        // Signed out of the website: the slot has no profile, and the servers still show.
        setup.profiles[0] = null
        setup.servers.update(0, account.id) { it.copy(enabled = false) }
        // Another profile takes the slot: Ann's servers aren't theirs.
        setup.profiles[0] = "p-bob"
        assertTrue(setup.servers.accounts(0).isEmpty())
        setup.profiles[0] = "p-ann"
        assertEquals(listOf(false), setup.servers.accounts(0).map { it.enabled })
    }

    @Test
    fun `a change the secrets store doesn't take throws - nothing is reported done`() = runBlocking {
        var frozen = false
        val setup = Setup(jellyfin())
        val secrets = object : DeviceSecrets {
            override fun read(key: String) = setup.secrets.read(key)
            override fun write(key: String, value: String?) {
                if (!frozen) setup.secrets.write(key, value)
            }
        }
        val servers = DeviceMediaServers(setup.fake.transport, testClient("dev-1"), ServerAccountStore(secrets) { "p-ann" }, now = { 0L })
        val account = servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        frozen = true
        try {
            servers.remove(0, account.id)
            fail("expected the removal to fail")
        } catch (e: IllegalStateException) {
            assertEquals("Couldn't forget the media server sign-in on this device.", e.message)
        }
        assertEquals(1, servers.accounts(0).size)
    }

    @Test
    fun `a sign-in finished after the slot changed profile is not kept`() = runBlocking {
        lateinit var setup: Setup
        setup = Setup { req ->
            // The website swaps the profile while the password is checked.
            if (req.url.encodedPath == "/Users/AuthenticateByName") setup.profiles[0] = "p-bob"
            jellyfin()(req)
        }
        try {
            setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
            fail("expected the sign-in to be refused")
        } catch (e: IllegalStateException) {
            assertEquals("The profile changed while signing in. Try again.", e.message)
        }
        assertTrue(setup.secrets.values.isEmpty())
    }

    @Test
    fun `sources come from enabled servers, labelled, and a stop is reported and marked played at the end`() = runBlocking {
        val setup = Setup(jellyfin())
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        val answers = mutableListOf<Triple<String, List<Stream>, String?>>()
        setup.servers.streams(0, "movie", "tt0133093", "The Matrix", 1999) { a, streams, error -> answers += Triple(setup.servers.label(a), streams, error) }
        val (label, streams, error) = answers.single()
        assertEquals("Jellyfin · Den", label)
        assertNull(error)
        val stream = streams.single()
        assertEquals("Jellyfin · Den", stream.addonName)
        assertEquals("m1", stream.serverTarget!!.item.itemId)

        // Stopped halfway: the position, not a watch.
        assertTrue(setup.servers.reportStopped(0, stream.url!!, 1_000_000L, 8_160_000L))
        assertTrue(setup.fake.sentTo("/Sessions/Playing/Stopped").single().body.contains("\"PositionTicks\":10000000000"))
        assertTrue(setup.fake.sentTo("/UserPlayedItems/m1").isEmpty())
        // Stopped in the last minutes: played as well.
        assertTrue(setup.servers.reportStopped(0, stream.url!!, 8_100_000L, 8_160_000L))
        assertEquals(1, setup.fake.sentTo("/UserPlayedItems/m1").size)
        // Not one of the servers' links.
        assertFalse(setup.servers.reportStopped(0, "https://cdn.example/1.mkv", 8_100_000L, 8_160_000L))

        // A server turned off isn't asked.
        setup.servers.update(0, account.id) { it.copy(enabled = false) }
        answers.clear()
        setup.servers.streams(0, "movie", "tt0133093", "The Matrix", 1999) { a, s, e -> answers += Triple(a.name, s, e) }
        assertTrue(answers.isEmpty())
        // Nor for a title without an IMDb id.
        setup.servers.update(0, account.id) { it.copy(enabled = true) }
        setup.servers.streams(0, "movie", "kitsu:1", null, null) { a, s, e -> answers += Triple(a.name, s, e) }
        assertTrue(answers.isEmpty())
    }

    @Test
    fun `a playing stream is reported started, paused, resumed and every ten seconds`() = runBlocking {
        var clock = 0L
        val fake = FakeServerHttp(jellyfin())
        val profiles = mapOf(0 to "p-ann")
        val servers = DeviceMediaServers(fake.transport, testClient("dev-1"), ServerAccountStore(Secrets()) { profiles[it] }, now = { clock })
        servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        val streams = mutableListOf<Stream>()
        servers.streams(0, "movie", "tt0133093", "The Matrix", 1999) { _, s, _ -> streams += s }
        val url = streams.single().url!!

        // The first report opens the server's session ("now playing").
        assertTrue(servers.reportPlaying(0, url, 0L))
        assertEquals(1, fake.sentTo("/Sessions/Playing").size)
        // Progress at most every ten seconds.
        clock += 5_000
        assertFalse(servers.reportPlaying(0, url, 5_000L))
        clock += 5_000
        assertTrue(servers.reportPlaying(0, url, 10_000L))
        // A pause and a resume go at once.
        assertTrue(servers.reportPlaying(0, url, 11_000L, paused = true))
        assertTrue(servers.reportPlaying(0, url, 11_000L, paused = false))
        val progress = fake.sentTo("/Sessions/Playing/Progress").map { it.body }
        assertEquals(3, progress.size)
        assertTrue(progress[0].contains("\"EventName\":\"TimeUpdate\""))
        assertTrue(progress[1].contains("\"IsPaused\":true") && progress[1].contains("\"EventName\":\"Pause\""))
        assertTrue(progress[2].contains("\"EventName\":\"Unpause\""))
        // After the stop, playing it again opens a new session.
        servers.reportStopped(0, url, 11_000L, 8_160_000L)
        assertTrue(servers.reportPlaying(0, url, 0L))
        assertEquals(2, fake.sentTo("/Sessions/Playing").size)
        // Not one of the servers' links.
        assertFalse(servers.reportPlaying(0, "https://cdn.example/1.mkv", 0L))
    }

    @Test
    fun `marks made by hand reach the server and its played state is read back`() = runBlocking {
        val setup = Setup { req ->
            when (req.url.encodedPath) {
                "/Items/show1" -> 200 to """{"Id":"show1","Name":"A Show","Type":"Series"}"""
                "/Shows/show1/Episodes" -> 200 to """{"Items":[{"Id":"e1","Type":"Episode","ParentIndexNumber":1,"IndexNumber":1,"UserData":{"Played":true}},{"Id":"e2","Type":"Episode","ParentIndexNumber":1,"IndexNumber":2,"UserData":{"Played":false}}]}"""
                else -> jellyfin()(req)
            }
        }
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        assertTrue(setup.servers.setPlayed(0, "srv1:${account.id}:e2", played = true))
        assertTrue(setup.servers.setPlayed(0, "srv1:${account.id}:e1", played = false))
        assertEquals("POST", setup.fake.sentTo("/UserPlayedItems/e2").single().request.method)
        assertEquals("DELETE", setup.fake.sentTo("/UserPlayedItems/e1").single().request.method)
        // Not a server's title.
        assertFalse(setup.servers.setPlayed(0, "tt0133093", played = true))

        assertEquals(
            mapOf("srv1:${account.id}:e1" to true, "srv1:${account.id}:e2" to false),
            setup.servers.playedStates(0, "srv1:${account.id}:show1")
        )
    }

    @Test
    fun `a catalog title's mark reaches each server's copy of it by IMDb id`() = runBlocking {
        val setup = Setup(jellyfin())
        setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        assertTrue(setup.servers.mirrorPlayed(0, "movie", "tt0133093", played = true))
        assertEquals("POST", setup.fake.sentTo("/UserPlayedItems/m1").single().request.method)
        assertTrue(setup.servers.mirrorPlayed(0, "movie", "tt0133093", played = false))
        assertEquals("DELETE", setup.fake.sentTo("/UserPlayedItems/m1").last().request.method)
        // Nothing to look up: no IMDb id, or a whole show.
        assertTrue(setup.servers.mirrorPlayed(0, "movie", "kitsu:1", played = true))
        assertTrue(setup.servers.mirrorPlayed(0, "series", "tt0903747", played = true))
        assertEquals(2, setup.fake.sentTo("/UserPlayedItems/m1").size)
    }

    @Test
    fun `a server that refuses the token answers with how to fix it`() = runBlocking {
        var refuse = false
        val setup = Setup { req -> if (refuse) 401 to "" else jellyfin()(req) }
        setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        refuse = true
        val errors = mutableListOf<String?>()
        setup.servers.streams(0, "movie", "tt0133093", null, null) { _, streams, error -> assertTrue(streams.isEmpty()); errors += error }
        assertEquals(listOf(DeviceMediaServers.SIGN_IN_AGAIN), errors)
    }

    @Test
    fun `server-only titles open and play from their server - not once it is removed`() = runBlocking {
        val setup = Setup { req ->
            when (req.url.encodedPath) {
                "/Items/m9" -> 200 to """{"Id":"m9","Name":"Home Video","Type":"Movie","MediaSources":[{"Id":"src9","Path":"/media/home.mkv","MediaStreams":[]}]}"""
                else -> jellyfin()(req)
            }
        }
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        val id = "srv1:${account.id}:m9"
        assertEquals("Home Video", setup.servers.details(0, id)!!.name)
        val (label, streams) = setup.servers.streamsForItem(0, id)!!
        assertEquals("Jellyfin · Den", label)
        assertTrue(streams.single().url!!.contains("/Videos/m9/stream"))

        // A server turned off opens and plays nothing.
        setup.servers.update(0, account.id) { it.copy(enabled = false) }
        assertNull(setup.servers.details(0, id))
        assertNull(setup.servers.streamsForItem(0, id))
        setup.servers.update(0, account.id) { it.copy(enabled = true) }

        assertEquals(account.id, setup.servers.remove(0, account.id)!!.id)
        assertTrue(setup.secrets.values.isEmpty())
        assertNull(setup.servers.details(0, id))
        assertNull(setup.servers.streamsForItem(0, id))
    }

    @Test
    fun `libraries read again keep what was picked - rows only for picked ones`() = runBlocking {
        var current = views
        val setup = Setup { req -> jellyfin(current)(req) }
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        setup.servers.update(0, account.id) { a -> a.copy(libraries = a.libraries.map { if (it.id == "lib-t") it.copy(selected = false) else it }) }
        current = """{"Items":[{"Id":"lib-m","Name":"Movies","CollectionType":"movies"},{"Id":"lib-t","Name":"Shows","CollectionType":"tvshows"},
            {"Id":"lib-k","Name":"Kids","CollectionType":"movies"}]}"""
        val fresh = setup.servers.refreshLibraries(0, account.id)!!
        assertEquals(listOf("lib-m" to true, "lib-t" to false, "lib-k" to true), fresh.libraries.map { it.id to it.selected })
        assertEquals(fresh.libraries, setup.servers.accounts(0).single().libraries)
        assertNull(setup.servers.latest(0, "gone", "lib-m"))
    }

    @Test
    fun `a pick changed while the libraries are read again stands`() = runBlocking {
        lateinit var setup: Setup
        var signedIn = false
        setup = Setup { req ->
            if (signedIn && req.url.encodedPath == "/UserViews") {
                // Shows is unpicked while the server is still answering.
                setup.servers.update(0, setup.servers.accounts(0).single().id) { a ->
                    a.copy(libraries = a.libraries.map { if (it.id == "lib-t") it.copy(selected = false) else it })
                }
            }
            jellyfin()(req)
        }
        val account = setup.servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        signedIn = true
        val fresh = setup.servers.refreshLibraries(0, account.id)!!
        assertEquals(listOf("lib-m" to true, "lib-t" to false), fresh.libraries.map { it.id to it.selected })
    }

    @Test
    fun `the device id is made once and kept`() {
        val files = Files()
        val id = DeviceMediaServers.deviceId(files)
        assertEquals(id, DeviceMediaServers.deviceId(files))
        assertNotEquals(id, DeviceMediaServers.deviceId(Files()))
    }

    @Test
    fun `a file over Media server quality is played as the server's transcode and still reported`() = runBlocking {
        val setup = Setup(jellyfin())
        var limit: Int? = null
        val servers = DeviceMediaServers(setup.fake.transport, testClient("dev-1"), setup.store, now = { 0L }, maxBitrateKbps = { limit })
        servers.signIn(0, ServerKind.JELLYFIN, "den", "bob", "pw")
        suspend fun url(): String {
            val found = mutableListOf<Stream>()
            servers.streams(0, "movie", "tt0133093", "The Matrix", 1999) { _, streams, _ -> found += streams }
            return found.single().url!!
        }
        val original = url()
        assertFalse(original.contains("master.m3u8"))
        // The server doesn't say this file's bitrate, so any limit has it transcoded.
        limit = 4_000
        val transcoded = url()
        assertNotEquals(original, transcoded)
        assertTrue(transcoded, transcoded.contains("/master.m3u8") && transcoded.contains("MaxStreamingBitrate=4000000"))
        // Asked again, the same address: playback started from the first list still matches.
        assertEquals(transcoded, url())
        limit = null
        assertEquals(original, url())
    }
}
