package com.fetch.desktop.servers

import com.fetch.desktop.ServersState
import com.fetch.desktop.tracking.FakeHttp
import com.fetch.tv.data.mediaserver.client.ServerAccount
import com.fetch.tv.data.mediaserver.client.ServerKind
import com.fetch.tv.data.mediaserver.client.ServerLib
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A show only a media server knows, opened by the IMDb id the server gave it. */
class ServersStateDetailsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun stop() = scope.cancel()

    private val show = """{"Id":"s1","Name":"Home Show","Type":"Series","ProviderIds":{"Imdb":"tt77"}}"""
    @Volatile private var slowMs = 0L
    private val http = FakeHttp { request ->
        val path = request.url.encodedPath
        Thread.sleep(slowMs)
        when {
            path.endsWith("/Items/s1") -> 200 to show
            path.endsWith("/Episodes") -> 200 to """{"Items":[
                {"Id":"e1","Name":"Pilot","Type":"Episode","ParentIndexNumber":1,"IndexNumber":1},
                {"Id":"e5","Name":"Fifth","Type":"Episode","ParentIndexNumber":1,"IndexNumber":5}]}"""
            path.endsWith("/Items") -> 200 to """{"Items":[$show],"TotalRecordCount":1}"""
            else -> 404 to "{}"
        }
    }
    private var changes = 0
    private val library = ServerLib("1", "Shows", "series")
    private val account = ServerAccount("a", ServerKind.JELLYFIN, "Den", "http://den.test", "s", "u", "bob", "tok", listOf(library))
    private val servers by lazy {
        ServersState(scope, ServersStore(tmp.root.resolve("servers.json")).apply { save(listOf(account)) }, http = http.client, onChanged = { changes++ })
    }

    @Test
    fun `its episodes keep the show's IMDb id, so sources and history work as for an addon's`() = runBlocking {
        val meta = servers.detailsByImdb("tt77", "series", "Home Show")!!
        assertEquals("tt77", meta.id)
        assertEquals("Home Show", meta.name)
        assertEquals(listOf("tt77:1:1", "tt77:1:5"), meta.videos.map { it.id })
        assertTrue("its list may be short, so it numbers nothing", servers.describesPartly("tt77"))
        assertNull(servers.detailsByImdb("tt78", "series", "Other"))
        assertFalse(servers.describesPartly("tt78"))
    }

    @Test
    fun `a slow server is given up on, so the page doesn't wait for it`() = runBlocking {
        slowMs = 3_000
        val started = System.nanoTime()
        assertNull(servers.detailsByImdb("tt77", "series", "Home Show", timeoutMs = 200))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_500)
    }

    @Test
    fun `a server switched off isn't asked, and each change is told`() = runBlocking {
        servers.setEnabled(account, false)
        assertEquals(1, changes)
        assertNull(servers.detailsByImdb("tt77", "series", "Home Show"))
        servers.remove(servers.accounts.single())
        assertEquals(2, changes)
    }
}
