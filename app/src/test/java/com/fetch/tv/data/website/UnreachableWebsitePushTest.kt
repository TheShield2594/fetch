package com.fetch.tv.data.website

import android.content.Context
import com.fetch.tv.core.sync.SyncHomeCatalogPayload
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A push the website couldn't take fails, so the change stays pending and goes up on the next
 * sync, instead of returning as if it had been sent (#1523).
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class UnreachableWebsitePushTest {

    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("unreachable_push_test", Context.MODE_PRIVATE)
    private lateinit var store: FetchWebsiteStore
    private val client = mockk<FetchWebsiteClient>(relaxed = true)

    private fun service() = FetchWebsiteSyncService(
        store, client, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true)
    )

    private fun fails(block: suspend FetchWebsiteSyncService.() -> Unit): Boolean =
        runBlocking { runCatching { service().block() }.isFailure }

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        store = FetchWebsiteStore(prefs)
        store.save(FetchWebsiteSession(serverUrl = "https://fetch.example", deviceToken = "token", deviceName = "TV"))
    }

    @Test
    fun `addon, collection and Home row pushes fail while the website can't be reached`() {
        coEvery { client.profiles() } throws IOException("server is rebooting")

        assertTrue(fails { putAddons(1, emptyList()) })
        assertTrue(fails { putCollections(1, JsonArray(emptyList())) })
        assertTrue(fails { pushHomeLayout(1, SyncHomeCatalogPayload()) })
        coVerify(exactly = 0) { client.putAddons(any(), any(), any()) }
    }

    @Test
    fun `a push for a slot the website doesn't have yet fails too`() {
        coEvery { client.profiles() } returns listOf(WebsiteSlottedProfile(slot = 1, id = "website-1", name = "Main"))

        assertTrue(fails { putAddons(2, emptyList()) })
        coVerify(exactly = 0) { client.putAddons(any(), any(), any()) }
    }

    @Test
    fun `a TV that isn't paired has nothing to push`() {
        store.clear()

        assertTrue(!fails { putAddons(1, emptyList()) })
        coVerify(exactly = 0) { client.profiles() }
    }
}
