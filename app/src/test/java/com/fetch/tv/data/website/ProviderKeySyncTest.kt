package com.fetch.tv.data.website

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** The TV's API keys follow the profile through the website, as the desktop app's do. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class ProviderKeySyncTest {

    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("provider_keys_test", Context.MODE_PRIVATE)
    private lateinit var store: FetchWebsiteStore
    private val client = mockk<FetchWebsiteClient>(relaxed = true)
    private val profile = WebsiteSlottedProfile(slot = 1, id = "website-1", name = "Main")

    private fun service() = FetchWebsiteSyncService(
        store, client, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true)
    )

    /** Runs a sync of [local] and returns what it applied on the TV, or null when it applied nothing. */
    private fun sync(local: Map<String, String>): Map<String, String>? = runBlocking {
        var applied: Map<String, String>? = null
        service().syncProviderKeys(1, TV_PROVIDER_KEY_NAMES, local = { local }, apply = { read, merged ->
            assertEquals("apply is told what was merged", local, read)
            applied = merged
        })
        applied
    }

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        store = FetchWebsiteStore(prefs)
        store.save(FetchWebsiteSession(serverUrl = "https://fetch.example", deviceToken = "token", deviceName = "TV"))
        coEvery { client.profiles() } returns listOf(profile)
    }

    @Test
    fun `a newly paired TV takes the website's keys, leaves the TMDB key there, and sends nothing`() {
        coEvery { client.providerKeys("website-1", any()) } returns
            WebsiteProviderKeys(mapOf("tmdb_api_key" to "t", "mdblist_api_key" to "m", "introdb_api_key" to "i"), version = 4)

        assertEquals(mapOf("mdblist_api_key" to "m", "introdb_api_key" to "i"), sync(emptyMap()))
        coVerify(exactly = 0) { client.putProviderKeys(any(), any(), any(), any()) }
    }

    @Test
    fun `a key typed on the TV is saved beside the keys only a computer has, then cleared here when removed there`() {
        coEvery { client.providerKeys("website-1", any()) } returns WebsiteProviderKeys(mapOf("tmdb_api_key" to "t"), version = 4)
        assertEquals(mapOf("mdblist_api_key" to "mine"), sync(mapOf("mdblist_api_key" to "mine")))
        coVerify(exactly = 1) {
            client.putProviderKeys("website-1", any(), mapOf("tmdb_api_key" to "t", "mdblist_api_key" to "mine"), 4)
        }

        // Another device removed it: the TV, which hasn't changed it since, clears its own.
        coEvery { client.providerKeys("website-1", any()) } returns WebsiteProviderKeys(mapOf("tmdb_api_key" to "t"), version = 6)
        assertEquals(emptyMap<String, String>(), sync(mapOf("mdblist_api_key" to "mine")))
        coVerify(exactly = 1) { client.putProviderKeys(any(), any(), any(), any()) }
    }

    @Test
    fun `a save that races another device merges again on the newer keys`() {
        coEvery { client.providerKeys("website-1", any()) } returnsMany listOf(
            WebsiteProviderKeys(emptyMap(), version = 3),
            WebsiteProviderKeys(mapOf("animeskip_client_id" to "theirs"), version = 4)
        )
        coEvery { client.putProviderKeys("website-1", any(), any(), 3) } throws FetchWebsiteException("changed", 412, "version_conflict")

        assertEquals(mapOf("mdblist_api_key" to "mine", "animeskip_client_id" to "theirs"), sync(mapOf("mdblist_api_key" to "mine")))
        coVerify(exactly = 1) {
            client.putProviderKeys("website-1", any(), mapOf("animeskip_client_id" to "theirs", "mdblist_api_key" to "mine"), 4)
        }
    }

    @Test
    fun `a website from before it kept keys, or a locked profile, changes nothing`() {
        coEvery { client.providerKeys("website-1", any()) } throws FetchWebsiteException("Not found", 404)
        assertNull(sync(mapOf("mdblist_api_key" to "mine")))

        coEvery { client.providerKeys("website-1", any()) } throws FetchWebsiteException("PIN", 403, "profile_verification_required")
        assertNull(sync(mapOf("mdblist_api_key" to "mine")))
        coVerify(exactly = 0) { client.putProviderKeys(any(), any(), any(), any()) }
        assertNull(store.providerKeysBase("website-1"))
    }

    @Test
    fun `the TV-wide IntroDB key syncs with the primary profile only`() {
        assertEquals(TV_PROVIDER_KEY_NAMES, providerKeyNamesFor(1))
        assertEquals(listOf("mdblist_api_key", "animeskip_client_id"), providerKeyNamesFor(2))

        // A pass for another profile neither takes that profile's IntroDB key nor removes it.
        val kid = WebsiteSlottedProfile(slot = 2, id = "website-2", name = "Kid")
        coEvery { client.profiles() } returns listOf(profile, kid)
        coEvery { client.providerKeys("website-2", any()) } returns
            WebsiteProviderKeys(mapOf("introdb_api_key" to "kids-own", "mdblist_api_key" to "old"), version = 2)
        var applied: Map<String, String>? = null
        runBlocking {
            service().syncProviderKeys(2, providerKeyNamesFor(2), local = { mapOf("mdblist_api_key" to "new") }, apply = { _, merged -> applied = merged })
        }
        assertEquals(mapOf("mdblist_api_key" to "old"), applied)
        coVerify(exactly = 0) { client.putProviderKeys(any(), any(), any(), any()) }
    }

    @Test
    fun `the TV's keys are read by name, blank ones left out`() {
        assertEquals(
            mapOf("mdblist_api_key" to "m", "introdb_api_key" to "idb_1"),
            providerKeysOf(mdbListApiKey = " m ", animeSkipClientId = "", introDbApiKey = "idb_1")
        )
    }
}
