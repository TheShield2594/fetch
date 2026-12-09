package com.fetch.tv.data.website

import android.content.Context
import com.fetch.tv.core.profile.ProfileManager
import com.fetch.tv.core.sync.AddonSyncService
import com.fetch.tv.core.sync.CollectionSyncService
import com.fetch.tv.core.sync.HomeCatalogSettingsSyncService
import com.fetch.tv.core.sync.ProfileSettingsSyncService
import com.fetch.tv.data.local.ProfileDataStore
import com.fetch.tv.data.local.ProfileRestrictionsDataStore
import com.fetch.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * The sync pass a TV paired with a Fetch website runs on start, on returning to the foreground
 * and after a profile switch (#580): what it does first, what it holds back when a step fails so
 * the pull can't undo this TV's changes, and what it reports to the website.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@Config(sdk = [35], application = android.app.Application::class)
class FetchWebsiteSyncPassTest {

    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("sync_pass_test", Context.MODE_PRIVATE)
    private lateinit var store: FetchWebsiteStore
    private val client = mockk<FetchWebsiteClient>(relaxed = true)
    private val profileManager = mockk<ProfileManager>(relaxed = true)
    private val profileDataStore = mockk<ProfileDataStore>(relaxed = true)
    private val restrictions = mockk<ProfileRestrictionsDataStore>(relaxed = true)
    private val addonSync = mockk<AddonSyncService>(relaxed = true)
    private val collectionSync = mockk<CollectionSyncService>(relaxed = true)
    private val homeCatalogSync = mockk<HomeCatalogSettingsSyncService>(relaxed = true)
    private val settingsSync = mockk<ProfileSettingsSyncService>(relaxed = true)
    private val providerKeySync = mockk<ProviderKeySyncService>(relaxed = true)

    private fun profile(id: Int) = UserProfile(id = id, name = "Profile $id", avatarColorHex = "#1E88E5")
    private fun remote(slot: Int) = WebsiteSlottedProfile(slot = slot, id = "website-$slot", name = "Profile $slot")

    private fun service() = FetchWebsiteSyncService(
        store, client, profileManager, profileDataStore, restrictions, mockk(relaxed = true),
        { addonSync }, { collectionSync }, { mockk(relaxed = true) }, { homeCatalogSync }, { settingsSync }, { providerKeySync }
    )

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        store = FetchWebsiteStore(prefs)
        // Just paired: the first pass adds this TV's profiles to the website.
        store.save(FetchWebsiteSession(serverUrl = "https://fetch.example", deviceToken = "token", deviceName = "TV"))
        every { profileManager.profiles } returns MutableStateFlow(listOf(profile(1), profile(2)))
        every { profileManager.activeProfileId } returns MutableStateFlow(1)
        coEvery { profileManager.retryPendingCleanups() } returns emptySet()
        every { restrictions.restrictions } returns flowOf(emptyMap())
        every { restrictions.titleLists } returns flowOf(emptyMap())
        every { restrictions.kidsRules } returns flowOf(emptyMap())
        every { restrictions.kidsRulesChangedAt } returns flowOf(emptyMap())

        coEvery { client.checkSession() } returns true
        coEvery { client.serverVersion() } returns WebsiteServerVersion(server = "2.0.0", apiVersion = 1)
        coEvery { client.profiles() } returns listOf(remote(1), remote(2))
        coEvery { collectionSync.pullFromRemote() } returns Result.success(true)
        every { addonSync.hasPendingPush() } returns false
        coEvery { addonSync.pullRemoteAddonUrls() } returns Result.success(emptyList())
        coEvery { homeCatalogSync.pullFromRemote() } returns Result.success(true)
        coEvery { settingsSync.pullCurrentProfileFromRemote() } returns Result.success(true)
    }

    private fun verifyReported(ok: Boolean, error: String?) =
        coVerify(exactly = 1) { client.reportSync(any(), "full", ok, error, any()) }

    @Test
    fun `a pass takes the website's profiles and then the active profile's state, and reports success`() = runBlocking {
        assertTrue(service().syncNow().isSuccess)

        coVerifyOrder {
            client.checkSession()
            client.serverVersion()
            profileDataStore.replaceAllProfiles(any(), keepSimple = true)
            collectionSync.pullFromRemote()
            addonSync.pullRemoteAddonUrls()
            homeCatalogSync.pullFromRemote()
            settingsSync.pullCurrentProfileFromRemote()
            providerKeySync.syncActiveProfile()
            // Naming the profile the pass was for, the active one (#1028).
            client.reportSync(any(), "full", true, null, "website-1")
        }
        assertFalse(store.needsInitialProfilePush)
    }

    @Test
    fun `with no profile switch, the report names the profile the pass pulled`() = runBlocking {
        assertTrue(service().syncNow().isSuccess)

        verifyReported(ok = true, error = null)
        coVerify(exactly = 1) { client.reportSync(any(), "full", true, null, "website-1") }
    }

    @Test
    fun `a switch before the settings pull sends no success report`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        // Switched just before the settings pull, which then reads profile 2.
        coEvery { homeCatalogSync.pullFromRemote() } coAnswers {
            active.value = 2
            Result.success(true)
        }

        assertTrue(service().syncNow().isSuccess)

        coVerify(exactly = 0) { client.reportSync(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a switch during the settings pull sends no success report`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        coEvery { settingsSync.pullCurrentProfileFromRemote() } coAnswers {
            active.value = 2
            Result.success(true)
        }

        assertTrue(service().syncNow().isSuccess)

        coVerify(exactly = 0) { client.reportSync(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a failed pass with a switch in it is still reported, naming no profile`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        coEvery { settingsSync.pullCurrentProfileFromRemote() } coAnswers {
            active.value = 2
            Result.failure(IllegalStateException("boom"))
        }

        assertTrue(service().syncNow().isFailure)

        coVerify(exactly = 1) { client.reportSync(any(), "full", false, "boom", null) }
    }

    @Test
    fun `until this TV's profiles are on the website, its list isn't pulled over them`() = runBlocking {
        // Profile 2 exists only here, and adding it to the website fails.
        coEvery { client.profiles() } returns listOf(remote(1))
        coEvery { client.putProfile(2, any(), any(), any(), any()) } throws IOException("offline")

        val result = service().syncNow()

        assertEquals("offline", result.exceptionOrNull()?.message)
        coVerify(exactly = 0) { profileDataStore.replaceAllProfiles(any(), any()) }
        coVerify(exactly = 0) { profileManager.deleteProfile(any()) }
        // The rest of the pass still runs; the report names the push, which is what keeps the
        // TV's profiles off the account.
        coVerify(exactly = 1) { collectionSync.pullFromRemote() }
        coVerify(exactly = 1) { settingsSync.pullCurrentProfileFromRemote() }
        verifyReported(ok = false, error = "offline")
        // Tried again on the next pass.
        assertTrue(store.needsInitialProfilePush)
    }

    @Test
    fun `a profile change not sent yet keeps this TV's profiles while the rest syncs`() = runBlocking {
        store.markInitialProfilePushDone()
        store.markProfilesChanged()
        coEvery { client.putProfile(any(), any(), any(), any(), any()) } throws IOException("offline")

        val result = service().syncNow()

        coVerify(exactly = 0) { profileDataStore.replaceAllProfiles(any(), any()) }
        coVerify(exactly = 1) { collectionSync.pullFromRemote() }
        coVerify(exactly = 1) { providerKeySync.syncActiveProfile() }
        assertTrue("the change is still pending", store.profilesRevision != 0L)
        // #1234: the pass doesn't call itself synced while this TV's edits stay local.
        assertEquals("offline", result.exceptionOrNull()?.message)
        verifyReported(ok = false, error = "offline")
    }

    @Test
    fun `one part the website refuses doesn't stop the others, and the first failure is reported`() = runBlocking {
        coEvery { addonSync.pullRemoteAddonUrls() } returns Result.failure(IOException("addon link unreadable"))
        coEvery { settingsSync.pullCurrentProfileFromRemote() } returns Result.failure(IOException("settings"))

        val result = service().syncNow()

        assertEquals("addon link unreadable", result.exceptionOrNull()?.message)
        coVerify(exactly = 1) { collectionSync.pullFromRemote() }
        coVerify(exactly = 1) { homeCatalogSync.pullFromRemote() }
        coVerify(exactly = 1) { settingsSync.pullCurrentProfileFromRemote() }
        coVerify(exactly = 1) { providerKeySync.syncActiveProfile() }
        verifyReported(ok = false, error = "addon link unreadable")
    }

    @Test
    fun `a server too old for this TV stops the pass and says which side to update`() = runBlocking {
        coEvery { client.serverVersion() } returns WebsiteServerVersion(server = "0.9.0", apiVersion = 0)

        val error = service().syncNow().exceptionOrNull()

        assertTrue(error is FetchWebsiteIncompatibleException)
        assertEquals(WebsiteVersionMismatch.ServerTooOld("0.9.0"), store.versionMismatch.value)
        coVerify(exactly = 0) { profileDataStore.replaceAllProfiles(any(), any()) }
        coVerify(exactly = 0) { collectionSync.pullFromRemote() }
        // Still reported, so the website's TV list can say this TV needs a newer server.
        verifyReported(ok = false, error = error!!.message)
    }

    @Test
    fun `a server that doesn't say its version is synced with`() = runBlocking {
        coEvery { client.serverVersion() } throws IOException("no /version")

        assertTrue(service().syncNow().isSuccess)
        coVerify(exactly = 1) { profileDataStore.replaceAllProfiles(any(), keepSimple = true) }
        verifyReported(ok = true, error = null)
    }

    // ─── Pulls outside the full pass (#1365) ───

    @Test
    fun `a pull after a profile switch reports the new profile as synced`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        val service = service()
        assertTrue(service.syncNow().isSuccess)

        active.value = 2
        service.pullAfterSwitch()

        coVerifyOrder {
            settingsSync.pullCurrentProfileFromRemote()
            client.reportSync(any(), "full", true, null, "website-2")
        }
    }

    @Test
    fun `a failed pull after a profile switch is reported for that profile`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        val service = service()
        assertTrue(service.syncNow().isSuccess)

        active.value = 2
        coEvery { settingsSync.pullCurrentProfileFromRemote() } returns Result.failure(IOException("settings"))
        service.pullAfterSwitch()

        coVerify(exactly = 1) { client.reportSync(any(), "full", false, "settings", "website-2") }
    }

    @Test
    fun `a pull after a switch that sees another switch sends no success report`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        val service = service()
        assertTrue(service.syncNow().isSuccess)

        active.value = 2
        coEvery { settingsSync.pullCurrentProfileFromRemote() } coAnswers {
            active.value = 1
            Result.success(true)
        }
        service.pullAfterSwitch()

        // Only the full pass's report, for profile 1, before the switch.
        coVerify(exactly = 1) { client.reportSync(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { client.reportSync(any(), any(), any(), any(), "website-2") }
    }

    @Test
    fun `the periodic settings check reports the profile it pulled`() = runBlocking {
        val service = service()
        assertTrue(service.syncNow().isSuccess)

        service.checkSettingsChanged()

        coVerify(exactly = 2) { settingsSync.pullCurrentProfileFromRemote() }
        // The Home rows too, as the website's "Applied" covers the layout as well.
        coVerify(exactly = 2) { homeCatalogSync.pullFromRemote() }
        coVerify(exactly = 2) { client.reportSync(any(), "full", true, null, "website-1") }
    }

    @Test
    fun `a periodic settings check whose Home rows pull fails reports nothing`() = runBlocking {
        val service = service()
        assertTrue(service.syncNow().isSuccess)
        coEvery { homeCatalogSync.pullFromRemote() } returns Result.failure(IOException("home rows"))

        assertTrue(runCatching { service.checkSettingsChanged() }.isFailure)

        coVerify(exactly = 1) { client.reportSync(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a periodic settings check that fails reports nothing`() = runBlocking {
        val service = service()
        assertTrue(service.syncNow().isSuccess)
        coEvery { settingsSync.pullCurrentProfileFromRemote() } returns Result.failure(IOException("settings"))

        assertTrue(runCatching { service.checkSettingsChanged() }.isFailure)

        // Only the full pass's report.
        coVerify(exactly = 1) { client.reportSync(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a periodic settings check during a profile switch sends no success report`() = runBlocking {
        val active = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns active
        val service = service()
        assertTrue(service.syncNow().isSuccess)
        coEvery { settingsSync.pullCurrentProfileFromRemote() } coAnswers {
            active.value = 2
            Result.success(true)
        }

        service.checkSettingsChanged()

        coVerify(exactly = 1) { client.reportSync(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a TV the website signed out syncs and reports nothing`() = runBlocking {
        coEvery { client.checkSession() } returns false

        assertTrue(service().syncNow().isSuccess)

        coVerify(exactly = 0) { client.profiles() }
        coVerify(exactly = 0) { collectionSync.pullFromRemote() }
        coVerify(exactly = 0) { client.reportSync(any(), any(), any(), any(), any()) }
    }
}
